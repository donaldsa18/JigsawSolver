package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation;
import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.BoardAnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.BoardOutlineAlgorithm;
import com.jigsaw.solver.image.SyntheticPuzzle;

/** Evaluates photo annotation independently of the solvers. */
final class AnnotationEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();

    record Report(long seed, String mode, SyntheticPuzzle.CutStyle cutStyle, int rows, int columns,
            int sceneWidth, int sceneHeight,
            int completionPercentage, boolean artifactsRetained, String sceneImage, String annotationDirectory,
            String groundTruth, String regionSelection, String annotationAlgorithm, String annotationMethod,
            String boardAnnotationAlgorithm,
            SceneSolveEvaluation.GridInference gridInference,
            SyntheticPuzzle.DetectionEvaluation detection, AnnotationPipelineEvaluation pipeline,
            SyntheticPuzzle.BoardOutlineEvaluation boardOutlineEvaluation,
            double annotationSeconds, double evaluationSeconds,
            List<String> limitations) {
    }

    private AnnotationEvaluation() {
    }

    enum Phase {
        ANNOTATION, SCORING
    }

    static int run(Path puzzleDirectory, Path annotationDirectory, boolean json, boolean retainArtifacts,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm)
            throws IOException {
        return run(puzzleDirectory, annotationDirectory, json, retainArtifacts, algorithm, boardAlgorithm,
                BoardOutlineAlgorithm.STANDARD);
    }

    static int run(Path puzzleDirectory, Path annotationDirectory, boolean json, boolean retainArtifacts,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm)
            throws IOException {
        Report report = evaluate(puzzleDirectory, annotationDirectory, retainArtifacts, algorithm, boardAlgorithm,
                outlineAlgorithm, phase -> {
                });
        if (json) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            print(report);
        }
        return failed(report) ? 1 : 0;
    }

    static boolean failed(Report report) {
        return report.pipeline().stages().stream()
                .anyMatch(stage -> stage.status() == AnnotationPipelineEvaluation.Status.FAILED);
    }

    static Report evaluate(Path puzzleDirectory, Path annotationDirectory, boolean retainArtifacts,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm) throws IOException {
        return evaluate(puzzleDirectory, annotationDirectory, retainArtifacts, algorithm, boardAlgorithm, phase -> {
        });
    }

    static Report evaluate(Path puzzleDirectory, Path annotationDirectory, boolean retainArtifacts,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm, Consumer<Phase> phase)
            throws IOException {
        return evaluate(puzzleDirectory, annotationDirectory, retainArtifacts, algorithm, boardAlgorithm,
                BoardOutlineAlgorithm.STANDARD, phase);
    }

    static Report evaluate(Path puzzleDirectory, Path annotationDirectory, boolean retainArtifacts,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm,
            Consumer<Phase> phase) throws IOException {
        phase.accept(Phase.ANNOTATION);
        SyntheticPuzzle.Generated generated = SyntheticPuzzle.readGenerated(puzzleDirectory);
        Path artifacts = puzzleDirectory.resolve(generated.annotationArtifacts()).toAbsolutePath().normalize();
        Path truth = artifacts.resolve("scene-ground-truth.json");
        long start = System.nanoTime();
        SyntheticPuzzle.annotateScene(truth, annotationDirectory, algorithm, boardAlgorithm, outlineAlgorithm);
        double annotationSeconds = seconds(System.nanoTime() - start);
        phase.accept(Phase.SCORING);
        start = System.nanoTime();
        Path annotations = annotationDirectory.resolve("annotations.json");
        var detection = SyntheticPuzzle.evaluateSceneDetailed(truth, annotations);
        var annotation = JSON.readTree(annotations.toFile());
        var grid = SceneSolveEvaluation.gridInference(annotation,
                generated.dataset().rows(), generated.dataset().columns());
        var pipeline = SyntheticPuzzle.evaluateAnnotationStages(truth, annotations);
        var boardOutlines = SyntheticPuzzle.evaluateBoardOutlines(truth, annotations);
        double evaluationSeconds = seconds(System.nanoTime() - start);
        var dataset = generated.dataset();
        Report report = new Report(dataset.seed(), dataset.mode(), dataset.cutStyle(),
                dataset.rows(), dataset.columns(), annotation.path("imageWidth").asInt(),
                annotation.path("imageHeight").asInt(), dataset.completionPercentage(), retainArtifacts,
                retainArtifacts ? artifacts.resolve("scene.png").toString() : null,
                retainArtifacts ? annotationDirectory.toAbsolutePath().normalize().toString() : null,
                retainArtifacts ? truth.toString() : null, "known-scene-regions", algorithm.cliName(),
                annotation.path("annotationMethod").asText(null), boardAlgorithm.cliName(), grid, detection, pipeline,
                boardOutlines,
                annotationSeconds, evaluationSeconds, List.of(
                        "Generated regions are supplied to the annotator; region selection is not evaluated.",
                        "Overlap and boundaries compare source-photo polygons, not exported PNG alpha masks.",
                        "Boundary and IoU scores cover matched pairs only; misses and extras are reported separately.",
                        "Synthetic scenes use a limited camera, lighting, texture and occlusion model."));
        if (retainArtifacts) {
            JSON.writerWithDefaultPrettyPrinter().writeValue(
                    annotationDirectory.resolve("annotation-evaluation.json").toFile(), report);
        }
        return report;
    }

    private static void print(Report report) {
        var detection = report.detection();
        var metrics = detection.metrics();
        System.out.printf(Locale.ROOT, "Annotation %dx%d seed %d: detected %d/%d; matched %d%n",
                report.rows(), report.columns(), report.seed(), metrics.detectedPieces(),
                metrics.expectedPieces(), metrics.matchedPieces());
        System.out.printf(Locale.ROOT, "Precision %s, recall %s, matched IoU %s, boundary F1 %s (%d px)%n",
                metric(metrics.precision()), metric(metrics.recall()),
                metric(metrics.meanMatchedIntersectionOverUnion()),
                metric(detection.boundaryF1()), detection.boundaryTolerancePixels());
        System.out.printf("Grid inferred %s x %s (expected %d x %d): %s%n",
                report.gridInference().inferredRows(), report.gridInference().inferredColumns(),
                report.rows(), report.columns(), report.gridInference().correct());
        System.out.println("Missed expected pieces: " + detection.missedPieceIds());
        System.out.println("Extra detections: " + detection.extraDetectionIds());
        printBoardOutlines(report.boardOutlineEvaluation().standard(), "Standard");
        printBoardOutlines(report.boardOutlineEvaluation().experimental(), "Experimental");
        for (var match : detection.matches().stream().limit(10).toList()) {
            System.out.printf(Locale.ROOT, "  %s -> %s: IoU %.3f, boundary F1 %s%n",
                    match.detectedId(), match.expectedId(), match.intersectionOverUnion(), metric(match.boundaryF1()));
        }

        if (detection.matches().size() > 10) {
            System.out.println("  Showing the 10 lowest-IoU matches; JSON contains all matches.");
        }
        System.out.printf(Locale.ROOT, "Annotation %.3fs; scoring %.3fs%n",
                report.annotationSeconds(), report.evaluationSeconds());
        AnnotationStageEvaluation.print(report.pipeline());
        report.limitations().forEach(limitation -> System.out.println("Note: " + limitation));
        if (report.artifactsRetained()) {
            System.out.println("Detailed report: " + Path.of(report.annotationDirectory())
                    .resolve("annotation-evaluation.json"));
        }
    }

    private static void printBoardOutlines(SyntheticPuzzle.BoardOutlineScore score, String label) {
        if (score == null) {
            System.out.println(label + " board outlines: unavailable");
            return;
        }
        var pieces = score.pieces().metrics();
        System.out.printf("%s board pieces: matched %d/%d, detected %d; seam precision %s, recall %s, F1 %s%n",
                label, pieces.matchedPieces(), pieces.expectedPieces(), pieces.detectedPieces(),
                metric(score.seams().get("precision")), metric(score.seams().get("recall")),
                metric(score.seams().get("f1")));
        System.out.println("  Missed: " + score.pieces().missedPieceIds()
                + "; extra: " + score.pieces().extraDetectionIds());
        if (score.incompleteCells() != null) {
            System.out.printf("  Incomplete cells: %d; uncertain cells: %d%n",
                    score.incompleteCells(), score.uncertainCells());
        }
    }

    private static String metric(Double value) {
        return value == null ? "n/a" : String.format(Locale.ROOT, "%.3f", value);
    }

    private static double seconds(long nanos) {
        return nanos / 1_000_000_000.0;
    }
}
