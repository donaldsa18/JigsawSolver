package com.jigsaw.solver.image.internal.synthetic;

import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;

import com.jigsaw.solver.image.AnnotationPipelineEvaluation;
import com.jigsaw.solver.image.SyntheticPuzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationPipelineEvaluationTest {
    @BeforeAll
    static void loadOpenCv() {
        nu.pattern.OpenCV.loadLocally();
    }

    @Test
    void scoresStagesWithOracleInputsWithoutReplacingProductionAnnotations(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle,
                new SyntheticPuzzle.Options(4, 4, 42, null, 50, true, SyntheticPuzzle.CutStyle.CLASSIC, 1));
        Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                .resolve("scene-ground-truth.json");
        Path annotation = directory.resolve("annotation");
        SyntheticPuzzle.annotateScene(truth, annotation);
        byte[] before = java.nio.file.Files.readAllBytes(annotation.resolve("annotations.json"));
        var report = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"));
        assertEquals(10, report.stages().size());
        var looseDetection = report.stages().stream()
                .filter(stage -> stage.stage() == AnnotationPipelineEvaluation.Stage.LOOSE_DETECTION).findFirst()
                .orElseThrow();
        assertTrue(looseDetection.notes().stream().anyMatch(note -> note.contains("Selected algorithm: grabcut")),
                looseDetection.toString());
        assertTrue(looseDetection.notes().stream().anyMatch(note -> note.contains("Actual method:")),
                looseDetection.toString());
        assertTrue(report.stages().stream()
                .anyMatch(stage -> stage.stage() == AnnotationPipelineEvaluation.Stage.TOUCHING_SPLIT));
        assertTrue(report.stages().stream()
                .filter(stage -> stage.stage() == AnnotationPipelineEvaluation.Stage.CUTOUT_EXPORT)
                .allMatch(stage -> stage.metrics().get("meanMaskIou") > 0.9), report.toString());
        var occupancy = report.stages().stream()
                .filter(stage -> stage.stage() == AnnotationPipelineEvaluation.Stage.OCCUPANCY).findFirst()
                .orElseThrow();
        assertEquals(1.0, occupancy.metrics().get("accuracy"));
        assertFalse(report.stages().stream()
                .anyMatch(stage -> stage.status() == AnnotationPipelineEvaluation.Status.FAILED));
        org.junit.jupiter.api.Assertions.assertArrayEquals(before,
                java.nio.file.Files.readAllBytes(annotation.resolve("annotations.json")));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var altered = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(before);
        for (String algorithm : java.util.List.of("auto", "threshold")) {
            altered.put("annotationAlgorithm", algorithm);
            mapper.writeValue(annotation.resolve("annotations.json").toFile(), altered);
            var stage = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                    java.util.List.of(AnnotationPipelineEvaluation.Stage.LOOSE_DETECTION)).stages().get(0);
            assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, stage.status());
            assertTrue(stage.notes().stream().anyMatch(note -> note.contains("Selected algorithm: " + algorithm)));
            if ("threshold".equals(algorithm)) {
                assertTrue(stage.notes().stream().anyMatch(note -> note.contains("Actual method: threshold")));
            }
        }
        altered.remove("annotationAlgorithm");
        mapper.writeValue(annotation.resolve("annotations.json").toFile(), altered);
        var legacy = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                java.util.List.of(AnnotationPipelineEvaluation.Stage.LOOSE_DETECTION)).stages().get(0);
        assertEquals(AnnotationPipelineEvaluation.Status.UNAVAILABLE, legacy.status());
        altered.put("annotationAlgorithm", "unknown");
        mapper.writeValue(annotation.resolve("annotations.json").toFile(), altered);
        var unknown = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                java.util.List.of(AnnotationPipelineEvaluation.Stage.LOOSE_DETECTION)).stages().get(0);
        assertEquals(AnnotationPipelineEvaluation.Status.UNAVAILABLE, unknown.status());
        java.nio.file.Files.write(annotation.resolve("annotations.json"), before);
        var saved = new com.fasterxml.jackson.databind.ObjectMapper().readTree(before);
        java.nio.file.Files.writeString(annotation.resolve(saved.path("artifactDirectory").asText())
                .resolve("board-region-background-removed.png"), "not an image");
        var independent = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                java.util.List.of(AnnotationPipelineEvaluation.Stage.OCCUPANCY,
                        AnnotationPipelineEvaluation.Stage.END_TO_END_MASKS));
        assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, independent.stages().get(0).status());
        assertEquals(AnnotationPipelineEvaluation.Status.FAILED, independent.stages().get(1).status());
        assertTrue(independent.stages().get(1).error().contains("RGBA"));
        java.nio.file.Files.writeString(truth.getParent().resolve("ground-truth.json"), "");
        var invalid = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                        java.util.List.of(AnnotationPipelineEvaluation.Stage.OCCUPANCY)));
        assertTrue(invalid.getMessage().contains("ground-truth.json"));
    }

    @Test
    void segmentsLowResolutionWhiteBoardWithTableColoredOpenings(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle,
                new SyntheticPuzzle.Options(4, 4, 42, null, 50, true, SyntheticPuzzle.CutStyle.CLASSIC, 0.3,
                        SyntheticPuzzle.SceneArrangement.SPACED, true));
        Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                .resolve("scene-ground-truth.json");
        Path annotation = directory.resolve("annotation");
        SyntheticPuzzle.annotateScene(truth, annotation);
        Core.setRNGSeed(0);
        var report = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                java.util.List.of(AnnotationPipelineEvaluation.Stage.BOARD_SEGMENTATION,
                        AnnotationPipelineEvaluation.Stage.LOOSE_DETECTION));
        var stage = report.stages().get(0);
        assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, stage.status());
        assertTrue(stage.metrics().get("iou") > 0.75, report.toString());
        var looseStage = report.stages().get(1);
        assertEquals(AnnotationPipelineEvaluation.Status.UNAVAILABLE, looseStage.status());
        assertTrue(looseStage.notes().stream().anyMatch(note -> note.contains("pieces on the board")));
    }

    @Test
    void doesNotOversplitTouchingPiecesOnSeed301(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle,
                new SyntheticPuzzle.Options(8, 8, 301, null, 50, true, SyntheticPuzzle.CutStyle.JITTERED_GRID, 0.5,
                        SyntheticPuzzle.SceneArrangement.TOUCHING));
        Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                .resolve("scene-ground-truth.json");
        Path annotation = directory.resolve("annotation");
        SyntheticPuzzle.annotateScene(truth, annotation);
        var result = SyntheticPuzzle.evaluateSceneDetailed(truth, annotation.resolve("annotations.json"));
        assertEquals(32, result.metrics().matchedPieces(), result.toString());
        assertEquals(32, result.metrics().detectedPieces(), result.toString());
    }

    @Test
    void scoresContactPairSeparatelyFromOtherPieces(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle,
                new SyntheticPuzzle.Options(4, 4, 42, null, 50, true, SyntheticPuzzle.CutStyle.CLASSIC, 1,
                        SyntheticPuzzle.SceneArrangement.TOUCHING));
        Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                .resolve("scene-ground-truth.json");
        Path annotation = directory.resolve("annotation");
        SyntheticPuzzle.annotateScene(truth, annotation);
        var report = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                java.util.List.of(AnnotationPipelineEvaluation.Stage.TOUCHING_SPLIT));
        var stage = report.stages().get(0);
        assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, stage.status());
        assertEquals(2.0, stage.metrics().get("contactPieces"));
        assertTrue(stage.metrics().containsKey("contactRecall"));
        assertTrue(stage.metrics().get("inputComponents") < 8, report.toString());
        var splitters = SyntheticPuzzle.evaluateTouchingSplitters(truth, annotation.resolve("annotations.json"));
        assertEquals(3, splitters.size());
        assertEquals(java.util.List.of("none", "color-watershed", "distance-partition"),
                splitters.stream().map(SyntheticPuzzle.TouchingSplitterEvaluation::algorithm).toList());
        assertTrue(
                splitters.stream()
                        .allMatch(result -> result.result().status() == AnnotationPipelineEvaluation.Status.MEASURED),
                splitters.toString());
        assertTrue(splitters.stream().allMatch(result -> result.result().metrics().containsKey("contactRecall")));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var clustered = mapper.readValue(truth.toFile(), com.fasterxml.jackson.databind.node.ObjectNode.class);
        var contact = clustered.path("contacts").get(0);
        clustered.remove("contacts");
        clustered.putArray("clusters").addArray()
                .add(contact.path("firstPieceId").asText()).add(contact.path("secondPieceId").asText());
        mapper.writeValue(truth.toFile(), clustered);
        var clusteredScores = SyntheticPuzzle.evaluateTouchingSplitters(truth, annotation.resolve("annotations.json"));
        assertTrue(clusteredScores.stream().allMatch(result -> result.result().metrics().get("contactPieces") == 2.0));
        assertTrue(clusteredScores.stream().allMatch(result -> result.result().metrics().containsKey("contactRecall")));
    }
}
