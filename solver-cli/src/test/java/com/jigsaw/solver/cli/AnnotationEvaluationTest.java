package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationEvaluationTest {
    @Test
    void rejectsRootAsStageAnnotationFile() {
        Path root = Path.of("").toAbsolutePath().getRoot();
        var failure = org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> AnnotationStageEvaluation.run(new String[]{"evaluate", "stages", "unused.json",
                        root.toString()}));
        assertTrue(failure.getMessage().contains("parent directory"));
    }

    @Test
    void scoresLoosePiecesOnTheBoard(@TempDir Path directory) throws Exception {
        Path outputDirectory = directory.resolve("evaluation");
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{"evaluate", "annotation", outputDirectory.toString(),
                    "-white", "-pieces", "64", "-seed", "42", "-completion", "60", "-megapixels", "1",
                    "-board-pieces", "-json", "-board-annotation-algorithm", "threshold"}));
        } finally {
            System.setOut(original);
        }
        var mapper = new ObjectMapper();
        var report = mapper.readTree(output.toByteArray());
        Path scene = Path.of(report.path("sceneImage").asText());
        var truth = mapper.readTree(scene.resolveSibling("scene-ground-truth.json").toFile());
        var board = truth.path("boardPlane");
        int left = board.get(0).path("x").asInt();
        int top = board.get(0).path("y").asInt();
        int right = board.get(2).path("x").asInt();
        int bottom = board.get(2).path("y").asInt();
        var accounted = new HashSet<String>();
        report.path("detection").path("missedPieceIds").forEach(id -> accounted.add(id.asText()));
        report.path("detection").path("matches").forEach(match -> accounted.add(match.path("expectedId").asText()));
        int onBoard = 0;
        int matchedOnBoard = 0;
        for (var piece : truth.path("loosePieces")) {
            boolean inside = true;
            for (var point : piece.path("planePolygon")) {
                int x = point.path("x").asInt();
                int y = point.path("y").asInt();
                inside &= x >= left && x <= right && y >= top && y <= bottom;
            }
            if (inside) {
                onBoard++;
                assertTrue(accounted.contains(piece.path("id").asText()));
                for (var match : report.path("detection").path("matches")) {
                    if (match.path("expectedId").asText().equals(piece.path("id").asText())) {
                        matchedOnBoard++;
                    }
                }
            }
        }
        assertTrue(onBoard > 0);
        assertTrue(matchedOnBoard > 0, "the selected detector should recognize a board piece in this scene");
        assertEquals(truth.path("loosePieces").size(), report.path("detection").path("metrics")
                .path("expectedPieces").asInt());
    }

    @Test
    void reportsGeneratedBoardGridAndExperimentalOutlineAccuracy(@TempDir Path directory) throws Exception {
        Path output = directory.resolve("evaluation");
        var captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(captured, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{"evaluate", "annotation", output.toString(),
                    "-white", "-pieces", "16", "-seed", "42", "-completion", "50", "-megapixels", "1",
                    "-no-board-pieces", "-json", "-board-outline-algorithm", "interlock-photo"}));
        } finally {
            System.setOut(original);
        }
        var json = new ObjectMapper();
        var report = json.readTree(captured.toByteArray());
        var evaluation = report.path("boardOutlineEvaluation");
        assertEquals(4, evaluation.path("expectedRows").asInt());
        assertEquals(4, evaluation.path("expectedColumns").asInt());
        assertEquals("interlock-photo", evaluation.path("experimental").path("algorithm").asText());
        assertTrue(evaluation.path("experimental").path("pieces").path("metrics")
                .path("expectedPieces").isNumber());
        assertTrue(evaluation.path("standard").path("pieces").path("metrics")
                .path("expectedPieces").isNumber());
        var annotations = json.readTree(output.resolve("detected").resolve("annotations.json").toFile());
        Path artifacts = output.resolve("detected").resolve(annotations.path("artifactDirectory").asText());
        assertTrue(Files.isRegularFile(artifacts.resolve("board-interlock-preview.png")));
        assertTrue(Files.isRegularFile(artifacts.resolve("board-interlock-outlines.json")));
        assertTrue(Files.isRegularFile(artifacts.resolve("board-gap-outline.png")));
        Path truth = Path.of(report.path("groundTruth").asText());
        var mismatched = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(truth.toFile());
        mismatched.put("photoFingerprint", "not-the-scene");
        Path wrongTruth = directory.resolve("wrong-truth.json");
        json.writeValue(wrongTruth.toFile(), mismatched);
        org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class,
                () -> com.jigsaw.solver.image.SyntheticPuzzle.evaluateBoardOutlines(
                        wrongTruth, output.resolve("detected").resolve("annotations.json")));
    }

    @Test
    void evaluatesSceneAnnotationWithoutRunningSolvers(@TempDir Path directory) throws Exception {
        Path outputDirectory = directory.resolve("evaluation");
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        int exit;
        try {
            System.setOut(new PrintStream(output, true));
            exit = JigsawSolverCli.run(new String[]{"evaluate", "annotation", outputDirectory.toString(),
                    "-white", "-pieces", "16", "-seed", "42", "-completion", "50", "-megapixels", "1", "-json",
                    "-annotation-algorithm", "threshold"});
        } finally {
            System.setOut(original);
        }
        assertEquals(0, exit);
        var mapper = new ObjectMapper();
        var report = mapper.readTree(output.toByteArray());
        assertEquals(report,
                mapper.readTree(outputDirectory.resolve("detected").resolve("annotation-evaluation.json").toFile()));
        assertEquals(42, report.path("seed").asInt());
        assertTrue(report.path("boardOutlineEvaluation").path("experimental").isNull());
        var annotations = mapper.readTree(outputDirectory.resolve("detected").resolve("annotations.json").toFile());
        assertEquals("threshold", report.path("annotationAlgorithm").asText());
        assertEquals("threshold", report.path("annotationMethod").asText());
        assertEquals("table", report.path("boardAnnotationAlgorithm").asText());
        assertEquals(report.path("annotationMethod"), annotations.path("annotationMethod"));
        int width = report.path("sceneWidth").asInt();
        int height = report.path("sceneHeight").asInt();
        assertEquals(annotations.path("imageWidth").asInt(), width);
        assertEquals(annotations.path("imageHeight").asInt(), height);
        assertTrue(Math.abs((long) width * height - 1_000_000) < 20_000);
        assertTrue(report.path("artifactsRetained").asBoolean());
        assertEquals("known-scene-regions", report.path("regionSelection").asText());
        assertTrue(Files.isRegularFile(Path.of(report.path("sceneImage").asText())));
        assertTrue(Files.isRegularFile(outputDirectory.resolve("detected").resolve("annotations.json")));
        assertFalse(report.has("solvers"));
        assertEquals(10, report.path("pipeline").path("stages").size());
        assertTrue(report.path("pipeline").path("stages").findValuesAsText("inputs").contains("ORACLE"));
        assertFalse(Files.exists(outputDirectory.resolve("solve-suggestions.mp4")));
        var detection = report.path("detection");
        var metrics = detection.path("metrics");
        assertEquals(8, metrics.path("expectedPieces").asInt());
        assertEquals(metrics.path("matchedPieces").asInt(), detection.path("matches").size());
        assertEquals(metrics.path("expectedPieces").asInt() - metrics.path("matchedPieces").asInt(),
                detection.path("missedPieceIds").size());
        assertEquals(metrics.path("detectedPieces").asInt() - metrics.path("matchedPieces").asInt(),
                detection.path("extraDetectionIds").size());
        assertTrue(report.path("gridInference").path("correct").isBoolean()
                || report.path("gridInference").path("correct").isNull());
        byte[] saved = Files.readAllBytes(outputDirectory.resolve("detected").resolve("annotations.json"));
        output.reset();
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{"evaluate", "splitters",
                    report.path("groundTruth").asText(),
                    outputDirectory.resolve("detected").resolve("annotations.json").toString(),
                    "-json"}));
        } finally {
            System.setOut(original);
        }
        var splitters = mapper.readTree(output.toByteArray());
        assertEquals(splitters, mapper
                .readTree(outputDirectory.resolve("detected").resolve("touching-splitter-evaluation.json").toFile()));
        assertEquals(3, splitters.size());
        assertEquals("distance-partition", splitters.get(2).path("algorithm").asText());
        assertTrue(splitters.get(2).path("result").path("metrics").path("objectF1").isNumber());
        org.junit.jupiter.api.Assertions.assertArrayEquals(saved,
                Files.readAllBytes(outputDirectory.resolve("detected").resolve("annotations.json")));
    }

    @Test
    void rejectsSplitterStageSelectionAndUnknownOptions() {
        for (String option : new String[]{"-stage", "-unknown"}) {
            var failure = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                    () -> AnnotationStageEvaluation.run(new String[]{"evaluate", "splitters", "unused.json",
                            "annotations.json", option}));
            assertTrue(failure.getMessage().contains(option));
        }
    }

    @Test
    void parsesNamedStagesAndRejectsUnknownNames() {
        assertEquals(com.jigsaw.solver.image.AnnotationPipelineEvaluation.Stage.TOUCHING_SPLIT,
                AnnotationStageEvaluation.parseStage("touching-split"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> AnnotationStageEvaluation.parseStage("not-a-stage"));
    }
}
