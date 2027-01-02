package com.jigsaw.solver.image.internal.synthetic;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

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
    void checksSamplesAcrossSeededScenes(@TempDir Path directory) throws Exception {
        int cleanWarnings = 0;
        int contaminatedWarnings = 0;
        int eligible = 0;
        for (long seed : List.of(7L, 17L, 23L, 42L, 81L, 109L, 337L, 1001L)) {
            Path puzzle = directory.resolve("puzzle-" + seed);
            SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(
                    4, 4, seed, null, 50, true, SyntheticPuzzle.CutStyle.CLASSIC, 0.5,
                    SyntheticPuzzle.SceneArrangement.SPACED, false, SyntheticPuzzle.ReferenceStyle.BOX,
                    SyntheticPuzzle.Manufacturer.WHITE_MOUNTAIN));
            Path artifacts = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts());
            var truth = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(artifacts.resolve("scene-ground-truth.json").toFile());
            var photo = com.jigsaw.solver.image.internal.opencv.OpenCvImages.readColor(artifacts.resolve("scene.png"));
            try {
                var board = SceneAnnotationEvaluation.polygon(truth.path("board"), photo.cols(), photo.rows())
                        .toArray(org.opencv.core.Point[]::new);
                var check = inspectPreview(photo, board);
                if (check.outsidePhoto()) {
                    continue;
                }
                eligible++;
                if (check.inconsistentSamples()) {
                    cleanWarnings++;
                }
                double cx = 0;
                double cy = 0;
                for (var point : board) {
                    cx += point.x / 4;
                    cy += point.y / 4;
                }
                int x = (int) Math.round(cx + (board[0].x - cx) * 1.12);
                int y = (int) Math.round(cy + (board[0].y - cy) * 1.12);
                double[] pixel = photo.get(y, x);
                double value = (pixel[0] + pixel[1] + pixel[2]) / 3 < 128 ? 255 : 0;
                org.opencv.imgproc.Imgproc.rectangle(photo,
                        new org.opencv.core.Point(Math.max(0, x - 20), Math.max(0, y - 20)),
                        new org.opencv.core.Point(Math.min(photo.cols() - 1, x + 20),
                                Math.min(photo.rows() - 1, y + 20)),
                        org.opencv.core.Scalar.all(value), org.opencv.imgproc.Imgproc.FILLED);
                if (inspectPreview(photo, board).inconsistentSamples()) {
                    contaminatedWarnings++;
                }
            } finally {
                photo.release();
            }
        }
        System.out.printf("Seeded board sample checks: eligible=%d, natural warnings=%d, injected warnings=%d%n",
                eligible, cleanWarnings, contaminatedWarnings);
        assertTrue(eligible >= 5, "Not enough scenes have in-frame sample contexts");
        assertTrue(cleanWarnings <= eligible / 3, "Too many natural scenes warned");
        assertTrue(contaminatedWarnings >= eligible - 1, "Injected contamination was missed");
    }

    private static com.jigsaw.solver.image.JigsawImageService.BoardSampleWarning inspectPreview(
            org.opencv.core.Mat photo, org.opencv.core.Point[] board) throws Exception {
        var image = com.jigsaw.solver.image.internal.opencv.OpenCvImages.createPreview(photo);
        try {
            var points = java.util.Arrays.stream(board)
                    .map(point -> new com.jigsaw.solver.image.JigsawImageService.AnnotationPoint(
                            (int) Math.round(point.x * image.cols() / photo.cols()),
                            (int) Math.round(point.y * image.rows() / photo.rows())))
                    .toList();
            return com.jigsaw.solver.image.JigsawImageService.inspectBoardSamples(
                    com.jigsaw.solver.image.internal.opencv.OpenCvImages.selectionPreview(photo), points);
        } finally {
            image.release();
        }
    }

    @Test
    void scoresInternalSeamsAndKeepsEmptyDenominatorsUnavailable() throws Exception {
        var left = new SceneAnnotationEvaluation.Shape("left", List.of(
                new org.opencv.core.Point(2, 2), new org.opencv.core.Point(20, 2),
                new org.opencv.core.Point(20, 37), new org.opencv.core.Point(2, 37)),
                new org.opencv.core.Rect(2, 2, 19, 36));
        var right = new SceneAnnotationEvaluation.Shape("right", List.of(
                new org.opencv.core.Point(20, 2), new org.opencv.core.Point(37, 2),
                new org.opencv.core.Point(37, 37), new org.opencv.core.Point(20, 37)),
                new org.opencv.core.Rect(20, 2, 18, 36));
        var truth = ScenePipelineEvaluation.truthSeams(List.of(left, right), 40, 40);
        var empty = org.opencv.core.Mat.zeros(40, 40, org.opencv.core.CvType.CV_8UC1);
        try {
            assertTrue(Core.countNonZero(truth) > 20);
            assertEquals(0, truth.get(20, 2)[0]);
            assertEquals(255, truth.get(20, 20)[0]);
            var perfect = ScenePipelineEvaluation.seamScores(truth, truth);
            assertEquals(1.0, perfect.get("precision"));
            assertEquals(1.0, perfect.get("recall"));
            assertEquals(1.0, perfect.get("f1"));
            var missed = ScenePipelineEvaluation.seamScores(truth, empty);
            assertEquals(0.0, missed.get("recall"));
            assertFalse(missed.containsKey("precision"));
            assertFalse(ScenePipelineEvaluation.seamScores(empty, empty).containsKey("f1"));
        } finally {
            truth.release();
            empty.release();
        }
    }

    @Test
    void maintainsSeededBoardMaskAccuracy(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("artwork.png");
        BufferedImage image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, new Color((x + y) % 256, (x * 3 + y) % 256, (x + y * 2) % 256).getRGB());
            }
        }
        assertTrue(ImageIO.write(image, "png", artwork.toFile()));
        record Fixture(long seed, Path artwork, SyntheticPuzzle.CutStyle cut,
                SyntheticPuzzle.ReferenceStyle reference, double megapixels, Map<String, Double> minimums) {
        }
        List<Fixture> fixtures = List.of(
                new Fixture(42, null, SyntheticPuzzle.CutStyle.CLASSIC, SyntheticPuzzle.ReferenceStyle.BOX, 0.5,
                        Map.of("board.precision", 0.980, "board.recall", 0.975,
                                "board.iou", 0.960, "board.boundaryF1", 0.875)),
                new Fixture(17, artwork, SyntheticPuzzle.CutStyle.JITTERED_GRID,
                        SyntheticPuzzle.ReferenceStyle.POSTER, 1.0,
                        Map.of("board.precision", 0.980, "board.recall", 0.965,
                                "board.iou", 0.950, "board.boundaryF1", 0.865)),
                new Fixture(23, artwork, SyntheticPuzzle.CutStyle.ROUNDED, SyntheticPuzzle.ReferenceStyle.BOX, 1.0,
                        Map.of("board.precision", 0.980, "board.recall", 0.990,
                                "board.iou", 0.970, "board.boundaryF1", 0.850)));
        List<String> failures = new ArrayList<>();
        for (Fixture fixture : fixtures) {
            Path puzzle = directory.resolve("puzzle-" + fixture.seed());
            SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(
                    4, 4, fixture.seed(), fixture.artwork(), 50, true, fixture.cut(), fixture.megapixels(),
                    SyntheticPuzzle.SceneArrangement.SPACED, false, fixture.reference(),
                    SyntheticPuzzle.Manufacturer.WHITE_MOUNTAIN));
            Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                    .resolve("scene-ground-truth.json");
            Path annotation = directory.resolve("annotation-" + fixture.seed());
            Core.setRNGSeed(0);
            SyntheticPuzzle.annotateScene(truth, annotation);
            var stage = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                    List.of(AnnotationPipelineEvaluation.Stage.END_TO_END_MASKS)).stages().get(0);
            assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, stage.status(), stage.toString());
            for (var minimum : fixture.minimums().entrySet()) {
                Double actual = stage.metrics().get(minimum.getKey());
                if (actual == null || !Double.isFinite(actual) || actual < minimum.getValue()) {
                    failures.add("seed " + fixture.seed() + " " + minimum.getKey() + "=" + actual
                            + " (minimum " + minimum.getValue() + ")");
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("; ", failures));
    }

    @Test
    void detectsGridOnLowResolutionGeneratedScene(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(
                8, 8, 11414, null, 60, true, SyntheticPuzzle.CutStyle.ROUNDED, 0.8,
                SyntheticPuzzle.SceneArrangement.SPACED, false, SyntheticPuzzle.ReferenceStyle.BOX,
                SyntheticPuzzle.Manufacturer.WHITE_MOUNTAIN));
        Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                .resolve("scene-ground-truth.json");
        Path annotation = directory.resolve("annotation");
        Core.setRNGSeed(0);
        SyntheticPuzzle.annotateScene(truth, annotation);
        var saved = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(annotation.resolve("annotations.json").toFile());
        var progress = saved.path("boardTrace").path("progress");
        assertEquals(8, progress.path("columns").asInt(), progress.toString());
        assertEquals(8, progress.path("rows").asInt(), progress.toString());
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
                        SyntheticPuzzle.SceneArrangement.SPACED, true, SyntheticPuzzle.ReferenceStyle.BOX,
                        SyntheticPuzzle.Manufacturer.WHITE_MOUNTAIN));
        Path truth = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                .resolve("scene-ground-truth.json");
        Path annotation = directory.resolve("annotation");
        SyntheticPuzzle.annotateScene(truth, annotation);
        Core.setRNGSeed(0);
        var report = SyntheticPuzzle.evaluateAnnotationStages(truth, annotation.resolve("annotations.json"),
                java.util.List.of(AnnotationPipelineEvaluation.Stage.BOARD_SEGMENTATION,
                        AnnotationPipelineEvaluation.Stage.LOOSE_DETECTION,
                        AnnotationPipelineEvaluation.Stage.OCCUPANCY));
        var stage = report.stages().get(0);
        assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, stage.status());
        assertTrue(stage.metrics().get("iou") > 0.75, report.toString());
        assertTrue(stage.metrics().containsKey("before.iou"), report.toString());
        assertTrue(stage.metrics().containsKey("falseForegroundPixelsBefore"), report.toString());
        assertTrue(stage.metrics().containsKey("falseForegroundPixelsAfter"), report.toString());
        assertTrue(stage.metrics().containsKey("occludedPixels"), report.toString());
        var looseStage = report.stages().get(1);
        assertEquals(AnnotationPipelineEvaluation.Status.UNAVAILABLE, looseStage.status());
        assertTrue(looseStage.notes().stream().anyMatch(note -> note.contains("pieces on the board")));
        var occupancy = report.stages().get(2);
        assertEquals(AnnotationPipelineEvaluation.Status.MEASURED, occupancy.status());
        assertTrue(occupancy.metrics().containsKey("falseOccupiedCellsBefore"), report.toString());
        assertTrue(occupancy.metrics().containsKey("falseOccupiedCellsAfter"), report.toString());
        assertTrue(occupancy.metrics().containsKey("unknownCellsAfter"), report.toString());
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
