package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService.ComputedSolve;
import com.jigsaw.solver.image.JigsawImageService.ProcessingStage;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveInputs;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.JigsawImageService.SolveResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.function.Consumer;

final class SolveRunStore {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final JigsawImageService service;
    private final Consumer<String> progress;
    private final Consumer<ProcessingStage> stages;
    private final SolveRenderer renderer;

    SolveRunStore(JigsawImageService service, Consumer<String> progress,
            Consumer<ProcessingStage> stages, SolveRenderer renderer) {
        this.service = service;
        this.progress = progress;
        this.stages = stages;
        this.renderer = renderer;
    }

    SolveResult solve(Path annotationDirectory, SolveOptions options, boolean force) throws IOException {
        SolveInputs inputs = service.loadSolveInputs(annotationDirectory, options);
        SolveRenderer activeRenderer = renderer != null ? renderer : ServiceLoader.load(SolveRenderer.class)
                .findFirst().orElseThrow(() -> new IOException(
                        "No solve renderer is available. Supply a SolveRenderer or use solveWithoutPublishing."));
        String input = fingerprint(inputs, options, activeRenderer);
        JigsawImageService.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
        if (!force) {
            var cached = RunCache.find(inputs.annotationDirectory(), "matches.json", input, false);
            if (cached.isPresent() && cached.get().path("boardSlotSuggestions").isArray()) {
                if (!input.equals(fingerprint(inputs, options, activeRenderer))) {
                    throw new IOException("Solve inputs changed while checking cached results.");
                }
                progress.accept("Reusing cached solve results; inputs and outputs are unchanged.");
                return new SolveResult(cached.get().path("boardSlotSuggestions").size(),
                        inputs.annotationDirectory().resolve("matches.json"),
                        inputs.annotationDirectory().resolve(cached.get().path("animation").asText()).normalize());
            }
        }

        try (RunPublication run = RunPublication.forSolve(
                inputs.annotationDirectory(), inputs.artifactDirectory(), progress)) {
            String animationFile = options.gif() ? "solve-suggestions.gif" : "solve-suggestions.mp4";
            ComputedSolve computed = service.computeSolve(inputs, options, activeRenderer,
                    run.temporaryDirectory().resolve(animationFile));
            SolveData data = computed.data();
            SolveReport report = new SolveReport(
                    1, data.workspaceImage().toString(),
                    data.referenceImage() == null ? null : data.referenceImage().toString(),
                    data.workspaceWidth(), data.workspaceHeight(), data.referenceWidth(), data.referenceHeight(),
                    data.detectedPieces(), computed.suggestions(), computed.boardSlotReport(),
                    inputs.annotations().artifactDirectory(), run.relativeDirectory() + "/" + animationFile,
                    options.algorithm().cliName(),
                    false, false, null,
                    options.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER ? data.note()
                    : "Board-slot suggestions use traced gap shape, available reference color, "
                            + "and a global one-piece-per-slot assignment; they are heuristic hypotheses, not "
                            + "confirmed placements or neighbor-edge-validated placements."
                            + (options.allowFlipped()
                                    ? " Flipped candidates use shape only; their hidden artwork is unknown."
                                    : " Flipped-piece matching is disabled.")
                            + " " + new BoardSlotMatcher.AcceptanceThresholds(
                                    options.minimumScore(), options.minimumMargin()).note());
            stages.accept(ProcessingStage.PUBLISH_SOLVE);
            if (!input.equals(fingerprint(inputs, options, activeRenderer))) {
                throw new IOException("Solve inputs changed during processing.");
            }
            ObjectNode document = run.withHistory("matches.json", report, JSON);
            RunCache.attach(document, input, run.temporaryDirectory());
            run.publish("matches.json", document, JSON);
            return new SolveResult(data.suggestions().size(),
                    inputs.annotationDirectory().resolve("matches.json"), run.completedDirectory().resolve(animationFile));
        }
    }

    private static String fingerprint(SolveInputs inputs, SolveOptions options, SolveRenderer renderer)
            throws IOException {
        return JigsawImageService.solveInput(inputs, options, renderer);
    }

    private record SolveReport(
            int formatVersion, String photo, String referenceImage,
            int photoWidth, int photoHeight, int referenceWidth, int referenceHeight,
            List<PuzzlePiece> detectedPieces, List<BoardSlotMatcher.BoardSlotMatch> boardSlotSuggestions,
            JigsawImageService.BoardSlotReport boardSlotReport, String annotationArtifacts, String animation,
            String algorithm,
            boolean automaticReference, boolean manualRegions, List<RegionPoint> excludedBoardRegion, String note) {
    }

    private record RegionPoint(int x, int y) {
    }
}
