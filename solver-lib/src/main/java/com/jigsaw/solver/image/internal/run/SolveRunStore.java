package com.jigsaw.solver.image.internal.run;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.ProcessingStage;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.JigsawImageService.SolveResult;
import com.jigsaw.solver.image.SolveRenderer;
import com.jigsaw.solver.image.internal.solve.AcceptanceThresholds;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.ComputedSolve;
import com.jigsaw.solver.image.internal.solve.SolveInputs;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;
import java.util.function.Consumer;

public final class SolveRunStore {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final InputLoader inputLoader;
    private final SolveComputer solveComputer;
    private final Consumer<String> progress;
    private final Consumer<ProcessingStage> stages;
    private final SolveRenderer renderer;

    public SolveRunStore(InputLoader inputLoader, SolveComputer solveComputer, Consumer<String> progress,
            Consumer<ProcessingStage> stages, SolveRenderer renderer) {
        this.inputLoader = inputLoader;
        this.solveComputer = solveComputer;
        this.progress = progress;
        this.stages = stages;
        this.renderer = renderer;
    }

    public SolveResult solve(Path annotationDirectory, SolveOptions options, boolean force) throws IOException {
        SolveInputs inputs = inputLoader.load(annotationDirectory, options);
        SolveRenderer activeRenderer = renderer != null ? renderer : ServiceLoader.load(SolveRenderer.class)
                .findFirst().orElseThrow(() -> new IOException(
                        "No solve renderer is available. Supply a SolveRenderer or use solveWithoutPublishing."));
        String input = fingerprint(inputs, options, activeRenderer);
        RunCache.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
        if (!force) {
            var cached = RunCache.find(inputs.annotationDirectory(), "matches.json", input, false);
            if (cached.isPresent() && cached.get().path("boardSlotSuggestions").isArray()) {
                if (!input.equals(fingerprint(inputs, options, activeRenderer))) {
                    throw new IOException("Solve inputs changed while checking cached results.");
                }
                progress.accept("Reusing cached solve results; inputs and outputs are unchanged.");
                if (cached.get().path("boardSlotReport").path("assembly").path("complete").isBoolean()
                        && !cached.get().path("boardSlotReport").path("assembly").path("complete").asBoolean()) {
                    progress.accept(cached.get().path("note").asText());
                }
                return new SolveResult(cached.get().path("boardSlotSuggestions").size(),
                        inputs.annotationDirectory().resolve("matches.json"),
                        inputs.annotationDirectory().resolve(cached.get().path("animation").asText()).normalize());
            }
        }

        try (RunPublication run = RunPublication.forSolve(
                inputs.annotationDirectory(), inputs.artifactDirectory(), progress)) {
            String animationFile = options.gif() ? "solve-suggestions.gif" : "solve-suggestions.mp4";
            ComputedSolve computed = solveComputer.compute(inputs, options, activeRenderer,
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
                    options.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER
                            || options.algorithm() == JigsawImageService.SolveAlgorithm.PUZZLESOLVER ? data.note()
                    : "Board-slot suggestions use traced gap shape, available reference color, "
                            + "and a global one-piece-per-slot assignment; they are heuristic hypotheses, not "
                            + "confirmed placements or neighbor-edge-validated placements."
                            + (options.allowFlipped()
                                    ? " Flipped candidates use shape only; their hidden artwork is unknown."
                                    : " Flipped-piece matching is disabled.")
                            + " " + new AcceptanceThresholds(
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

    public static String fingerprint(SolveInputs inputs, SolveOptions options, SolveRenderer renderer) throws IOException {
        RunCache.Fingerprint input = RunCache.inputs("solve");
        input.add(renderer.getClass().getName());
        RunCache.addCodeLocation(input, RunCache.codeLocation(renderer.getClass()));
        input.add(inputs.annotationDirectory().toAbsolutePath().normalize().toString());
        input.addFile(inputs.annotationsPath());
        input.addDirectory(inputs.artifactDirectory());
        input.add(Boolean.toString(inputs.referencePath() != null));
        if (inputs.referencePath() != null) {
            input.add(inputs.referencePath().toAbsolutePath().normalize().toString());
            input.addFile(inputs.referencePath());
        }
        inputs.artwork().addTo(input);
        input.add(Boolean.toString(options.gif()));
        input.add(Boolean.toString(options.allowFlipped()));
        input.add(Double.toString(options.minimumScore()));
        input.add(Double.toString(options.minimumMargin()));
        input.add(options.algorithm().name());
        return input.finish();
    }

    private record SolveReport(
            int formatVersion, String photo, String referenceImage,
            int photoWidth, int photoHeight, int referenceWidth, int referenceHeight,
            List<PuzzlePiece> detectedPieces, List<BoardSlotMatch> boardSlotSuggestions,
            BoardSlotReport boardSlotReport, String annotationArtifacts, String animation,
            String algorithm,
            boolean automaticReference, boolean manualRegions, List<RegionPoint> excludedBoardRegion, String note) {
    }

    private record RegionPoint(int x, int y) {
    }

    @FunctionalInterface
    public interface InputLoader {
        SolveInputs load(Path directory, SolveOptions options) throws IOException;
    }

    @FunctionalInterface
    public interface SolveComputer {
        ComputedSolve compute(SolveInputs inputs, SolveOptions options,
                SolveRenderer renderer, Path animation) throws IOException;
    }
}
