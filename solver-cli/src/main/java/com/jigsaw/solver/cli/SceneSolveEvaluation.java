package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AlgorithmMeasurement;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.synthetic.SceneAnnotationEvaluation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** End-to-end measurement of photographed synthetic scenes through ordinary annotation and solve inputs. */
final class SceneSolveEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();

    record GridInference(int expectedRows, int expectedColumns, Integer inferredRows, Integer inferredColumns,
            Boolean correct) {
    }

    record Segmentation(int expectedPieces, int detectedPieces, int matchedPieces, int missedPieces, int extraPieces,
            Double precision, Double recall, Double meanMatchedIntersectionOverUnion,
            int boundaryTolerancePixels, Double boundaryPrecision, Double boundaryRecall, Double boundaryF1,
            double meanBoardCornerErrorPixels, Map<String, String> detectedToExpected,
            List<String> missedPieceIds, List<String> extraDetectionIds) {
    }

    record Readiness(boolean inventoryReady, boolean gridReady, List<String> failures) {
    }

    record StageError(String stage, String error) {
    }

    record SolverResult(String algorithm, String status, GeneratedSolveEvaluation.Metrics metrics,
            int solverSuggestions, int mappedSuggestions, int unmappedSuggestions,
            boolean assemblyComplete, Boolean assemblyCorrect, List<Double> seconds,
            Double medianSeconds, Boolean stable, String error) {
    }

    record Report(long seed, String mode, int expectedRows, int expectedColumns,
            int expectedLoosePieces, String sceneImage, String annotationDirectory,
            String regionSelection, boolean groundTruthUsedForSolving,
            Integer detectedPieceCount, GridInference gridInference, Segmentation segmentation,
            Readiness readiness, double annotationSeconds, List<SolverResult> solvers,
            List<StageError> errors, List<String> generatorCoverageLimitations, double totalSeconds) {
    }

    record AssemblyScore(GeneratedSolveEvaluation.Metrics metrics, int mappedSuggestions,
            int unmappedSuggestions, boolean assemblyComplete, boolean assemblyCorrect) {
    }

    private SceneSolveEvaluation() {
    }

    static int run(String[] args) throws IOException {
        if (args.length < 3) {
            throw new IllegalArgumentException(
                    "evaluate scene-solve expects scene-ground-truth.json and an annotation output folder");
        }
        Path groundTruth = Path.of(args[1]).toAbsolutePath().normalize();
        Path suppliedAnnotations = Path.of(args[2]).toAbsolutePath().normalize();
        int repetitions = 1;
        boolean repeatSpecified = false;
        boolean json = false;
        SolveAlgorithm only = null;
        for (int index = 3; index < args.length; index++) {
            switch (args[index]) {
                case "-repeat" -> {
                    if (repeatSpecified || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate scene-solve accepts one -repeat value from 1 to 10");
                    }
                    repeatSpecified = true;
                    try {
                        repetitions = Integer.parseInt(args[index]);
                    } catch (NumberFormatException exception) {
                        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10", exception);
                    }
                    if (repetitions < 1 || repetitions > 10) {
                        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10");
                    }
                }
                case "-json" -> {
                    if (json) {
                        throw new IllegalArgumentException("evaluate scene-solve accepts -json only once");
                    }
                    json = true;
                }
                case "-algorithm" -> {
                    if (only != null || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate scene-solve accepts one -algorithm name");
                    }
                    only = SolveAlgorithm.fromCliName(args[index]);
                }
                default -> throw new IllegalArgumentException(
                        "Unknown scene solve evaluation option: " + args[index]);
            }
        }

        SceneContext context = sceneContext(groundTruth);
        Path annotationsPath = Files.isDirectory(suppliedAnnotations)
                ? suppliedAnnotations.resolve("annotations.json") : suppliedAnnotations;
        Path annotationDirectory = annotationsPath.getFileName() != null
                && annotationsPath.getFileName().toString().equals("annotations.json")
                        ? annotationsPath.getParent() : suppliedAnnotations;
        if (annotationDirectory == null) {
            throw new IOException("Annotation directory is not available.");
        }
        List<StageError> errors = new ArrayList<>();
        List<SolverResult> solverResults = new ArrayList<>();
        long totalStart = System.nanoTime();
        long annotationStart = System.nanoTime();
        boolean generatedKnownRegionAnnotations = false;
        if (!Files.isRegularFile(annotationsPath)) {
            if (suppliedAnnotations.getFileName() == null
                    || !suppliedAnnotations.getFileName().toString().equals("annotations.json")) {
                annotationDirectory = suppliedAnnotations;
            }
            annotationsPath = annotationDirectory.resolve("annotations.json");
            generatedKnownRegionAnnotations = true;
            try {
                SyntheticPuzzle.annotateScene(groundTruth, annotationDirectory);
            } catch (IOException | RuntimeException exception) {
                errors.add(new StageError("annotation", exception.toString()));
            }
        }
        double annotationSeconds = seconds(System.nanoTime() - annotationStart);
        Integer detectedPieceCount = null;
        GridInference grid = null;
        Segmentation segmentation = null;
        Readiness readiness = null;
        if (Files.isRegularFile(annotationsPath)) {
            try {
                JsonNode annotations = JSON.readTree(annotationsPath.toFile());
                detectedPieceCount = annotations.path("pieceCandidates").isArray()
                        ? annotations.path("pieceCandidates").size() : null;
                grid = gridInference(annotations, context.generated().dataset().rows(),
                        context.generated().dataset().columns());
                SceneAnnotationEvaluation.DetectionEvaluation detection =
                        SceneAnnotationEvaluation.detailedEvaluate(groundTruth, annotationsPath);
                var metrics = detection.metrics();
                segmentation = new Segmentation(metrics.expectedPieces(), metrics.detectedPieces(),
                        metrics.matchedPieces(), metrics.expectedPieces() - metrics.matchedPieces(),
                        metrics.detectedPieces() - metrics.matchedPieces(),
                        metrics.precision(), metrics.recall(), metrics.meanMatchedIntersectionOverUnion(),
                        detection.boundaryTolerancePixels(), detection.boundaryPrecision(),
                        detection.boundaryRecall(), detection.boundaryF1(),
                        metrics.meanBoardCornerErrorPixels(), detection.detectedToExpected(),
                        detection.missedPieceIds(), detection.extraDetectionIds());
                List<String> failures = new ArrayList<>();
                boolean inventoryReady = metrics.matchedPieces() == metrics.expectedPieces()
                        && metrics.detectedPieces() == metrics.expectedPieces();
                if (!inventoryReady) {
                    failures.add("piece-inventory-mismatch");
                }
                boolean gridReady = Boolean.TRUE.equals(grid.correct());
                if (!gridReady) {
                    failures.add("board-grid-not-inferred-correctly");
                }
                if (!annotations.path("referenceAvailable").asBoolean(false)) {
                    failures.add("reference-artwork-not-available");
                }
                readiness = new Readiness(inventoryReady, gridReady, List.copyOf(failures));
            } catch (IOException | RuntimeException exception) {
                errors.add(new StageError("scene-evaluation", exception.toString()));
            }
        }
        if (segmentation != null && readiness != null) {
            Path solveDirectory = annotationDirectory;
            try {
                JsonNode annotations = JSON.readTree(annotationsPath.toFile());
                String annotationArtifacts = annotations.path("artifactDirectory").asText(null);
                if (annotationArtifacts == null || annotationArtifacts.isBlank()) {
                    throw new IOException("Annotation artifact directory is missing.");
                }
                int placedPieces = context.generated().dataset().rows()
                        * context.generated().dataset().columns() - context.generated().dataset().placements().size();
                List<SolveAlgorithm> supported = new ArrayList<>();
                for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
                    if ((only == null || only == algorithm) && unsupportedReason(algorithm, placedPieces) == null) {
                        supported.add(algorithm);
                    }
                }
                var defaults = SolveOptions.defaults();
                var options = new SolveOptions(null, false, false, defaults.minimumScore(),
                        defaults.minimumMargin(), SolveAlgorithm.GENETIC);
                Map<SolveAlgorithm, AlgorithmMeasurement> measurements = new HashMap<>();
                if (!supported.isEmpty()) {
                    JigsawImageService service = new JigsawImageService(message -> { });
                    service.measureAlgorithms(solveDirectory, options, annotationArtifacts, supported, repetitions)
                            .forEach(item -> measurements.put(item.algorithm(), item));
                }
                for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
                    if (only != null && only != algorithm) {
                        continue;
                    }
                    String unsupported = unsupportedReason(algorithm, placedPieces);
                    if (unsupported != null) {
                        solverResults.add(new SolverResult(algorithm.cliName(), "unsupported", null,
                                0, 0, 0, false, null, List.of(), null, null, unsupported));
                        continue;
                    }
                    AlgorithmMeasurement measurement = measurements.get(algorithm);
                    List<Double> samples = measurement.elapsedNanos().stream().map(SceneSolveEvaluation::seconds).toList();
                    if (measurement.error() != null || measurement.data() == null) {
                        String error = measurement.error() == null ? "Solver produced no result." : measurement.error();
                        errors.add(new StageError("solve-" + algorithm.cliName(), error));
                        solverResults.add(new SolverResult(algorithm.cliName(), "failed", null,
                                measurement.data() == null ? 0 : measurement.data().suggestions().size(),
                                0, 0, false, null, samples, null, measurement.stable(), error));
                        continue;
                    }
                    try {
                        AssemblyScore score = score(context.generated(), segmentation.detectedToExpected(),
                                measurement.data());
                        solverResults.add(new SolverResult(algorithm.cliName(), "ok", score.metrics(),
                                measurement.data().suggestions().size(), score.mappedSuggestions(),
                                score.unmappedSuggestions(), score.assemblyComplete(), score.assemblyCorrect(),
                                samples, median(samples), measurement.stable(), null));
                    } catch (IOException | RuntimeException exception) {
                        errors.add(new StageError("score-" + algorithm.cliName(), exception.toString()));
                        solverResults.add(new SolverResult(algorithm.cliName(), "failed", null,
                                measurement.data().suggestions().size(), 0,
                                measurement.data().suggestions().size(), false, null, samples, null,
                                measurement.stable(), exception.toString()));
                    }
                }
            } catch (IOException | RuntimeException exception) {
                errors.add(new StageError("solver", exception.toString()));
            }
        }
        boolean failed = !errors.isEmpty() || solverResults.stream().anyMatch(result -> result.status().equals("failed"));
        Report report = new Report(context.generated().dataset().seed(), context.generated().dataset().mode(),
                context.generated().dataset().rows(), context.generated().dataset().columns(),
                context.generated().dataset().placements().size(),
                context.sceneImage().toString(), annotationDirectory.toString(),
                generatedKnownRegionAnnotations ? "known-scene-regions"
                        : "provided-annotations; selection provenance unknown",
                false, detectedPieceCount, grid, segmentation, readiness, annotationSeconds,
                List.copyOf(solverResults), List.copyOf(errors), List.of(
                        "The generator uses one bundled table texture and fixed shadow/lighting treatment; lighting and table are not configurable.",
                        "Perspective creates a fixed depth-dependent scale gradient, but there is no controlled scale-variation option.",
                        "Loose pieces have seeded spacing/offsets; there is no deliberate touching-piece scenario control."),
                seconds(System.nanoTime() - totalStart));
        if (json) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            print(report);
        }
        return failed ? 1 : 0;
    }

    static AssemblyScore score(SyntheticPuzzle.Generated generated, Map<String, String> detectedToExpected,
            SolveData data) throws IOException {
        Map<String, GeneratedSolveEvaluation.Expected> expected = GeneratedSolveEvaluation.expected(generated);
        List<SlotMatch> translated = new ArrayList<>();
        int unmapped = 0;
        for (SlotMatch match : data.suggestions()) {
            String expectedId = detectedToExpected.get(match.pieceId());
            if (expectedId == null || !expected.containsKey(expectedId)) {
                unmapped++;
                continue;
            }
            translated.add(new SlotMatch(match.slotId(), expectedId, match.rotationDegrees(), match.shapeOverlap(),
                    match.outsideSlotFraction(), match.colorSimilarity(), match.score(), match.rank(),
                    match.slotMargin(), match.globallyAssigned(), match.targetX(), match.targetY(),
                    match.flipped(), match.eligible()));
        }
        SolveData translatedData = new SolveData(data.annotationDirectory(), data.workspaceImage(),
                data.referenceImage(), data.workspaceWidth(), data.workspaceHeight(), data.referenceWidth(),
                data.referenceHeight(), data.detectedPieces(), data.slotCount(), data.colorAvailable(), data.note(),
                translated, translated, data.assembly());
        GeneratedSolveEvaluation.Metrics metrics = GeneratedSolveEvaluation.evaluate(generated, expected, translatedData);
        boolean allDetectionsMapped = detectedToExpected.size() == expected.size()
                && new HashSet<>(detectedToExpected.values()).equals(expected.keySet());
        boolean complete = allDetectionsMapped && unmapped == 0 && metrics.suggested() == expected.size()
                && metrics.invalidTargets() == 0;
        return new AssemblyScore(metrics, translated.size(), unmapped, complete, metrics.solved());
    }

    private static GridInference gridInference(JsonNode annotations, int expectedRows, int expectedColumns) {
        JsonNode progress = annotations.path("boardTrace").path("progress");
        Integer rows = progress.path("rows").canConvertToInt() ? progress.path("rows").asInt() : null;
        Integer columns = progress.path("columns").canConvertToInt()
                ? progress.path("columns").asInt() : null;
        Boolean correct = rows == null || columns == null ? null
                : rows == expectedRows && columns == expectedColumns;
        return new GridInference(expectedRows, expectedColumns, rows, columns, correct);
    }

    private static String unsupportedReason(SolveAlgorithm algorithm, int placedPieces) {
        if (algorithm == SolveAlgorithm.ZOLVER && placedPieces > 0) {
            return "Zolver requires an unstarted puzzle.";
        }
        return null;
    }

    private static SceneContext sceneContext(Path groundTruth) throws IOException {
        Path scene = groundTruth.getParent().resolve("scene.png").normalize();
        for (Path directory = groundTruth.getParent(); directory != null; directory = directory.getParent()) {
            try {
                SyntheticPuzzle.Generated generated = SyntheticPuzzle.readGenerated(directory);
                Path expected = directory.resolve(generated.annotationArtifacts())
                        .resolve("scene-ground-truth.json").toAbsolutePath().normalize();
                if (expected.equals(groundTruth)) {
                    return new SceneContext(generated, scene);
                }
            } catch (IOException | RuntimeException ignored) {
                // The puzzle directory is an ancestor of the scene artifacts.
            }
        }
        throw new IOException("Scene ground truth must belong to a generated puzzle with matching puzzle ground truth.");
    }

    private static double seconds(long nanos) {
        return nanos / 1_000_000_000.0;
    }

    private static Double median(List<Double> samples) {
        if (samples.isEmpty()) {
            return null;
        }
        List<Double> sorted = samples.stream().sorted(Comparator.naturalOrder()).toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 0
                ? (sorted.get(middle - 1) + sorted.get(middle)) / 2 : sorted.get(middle);
    }

    private static void print(Report report) {
        System.out.printf(Locale.ROOT, "Scene %dx%d seed %d: expected %d loose pieces; detected %s%n",
                report.expectedRows(), report.expectedColumns(), report.seed(), report.expectedLoosePieces(),
                report.detectedPieceCount() == null ? "n/a" : report.detectedPieceCount());
        if (report.segmentation() != null) {
            Segmentation s = report.segmentation();
            System.out.printf(Locale.ROOT, "Segmentation: %d/%d matched; precision %s, recall %s, boundary F1 %s%n",
                    s.matchedPieces(), s.expectedPieces(), metric(s.precision()), metric(s.recall()),
                    metric(s.boundaryF1()));
        }
        if (report.gridInference() != null) {
            System.out.printf("Grid inferred %s x %s (expected %d x %d): %s%n",
                    report.gridInference().inferredRows(), report.gridInference().inferredColumns(),
                    report.gridInference().expectedRows(), report.gridInference().expectedColumns(),
                    report.gridInference().correct());
        }
        for (SolverResult result : report.solvers()) {
            System.out.printf(Locale.ROOT, "%s: %s, suggestions %d/%d, complete=%s, correct=%s%s%n",
                    result.algorithm(), result.status(), result.mappedSuggestions(),
                    report.expectedLoosePieces(), result.assemblyComplete(), result.assemblyCorrect(),
                    result.error() == null ? "" : " (" + result.error() + ")");
        }
        for (StageError error : report.errors()) {
            System.out.println(error.stage() + ": " + error.error());
        }
    }

    private static String metric(Double value) {
        return value == null ? "n/a" : String.format(Locale.ROOT, "%.3f", value);
    }

    private record SceneContext(SyntheticPuzzle.Generated generated, Path sceneImage) {
    }
}
