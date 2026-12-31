package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationEvaluationTest {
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
        assertEquals(report, mapper.readTree(outputDirectory.resolve("annotation-evaluation.json").toFile()));
        assertEquals(42, report.path("seed").asInt());
        var annotations = mapper.readTree(outputDirectory.resolve("annotations.json").toFile());
        assertEquals("threshold", report.path("annotationAlgorithm").asText());
        assertEquals("threshold", report.path("annotationMethod").asText());
        assertEquals(report.path("annotationMethod"), annotations.path("annotationMethod"));
        int width = report.path("sceneWidth").asInt();
        int height = report.path("sceneHeight").asInt();
        assertEquals(annotations.path("imageWidth").asInt(), width);
        assertEquals(annotations.path("imageHeight").asInt(), height);
        assertTrue(Math.abs((long) width * height - 1_000_000) < 20_000);
        assertTrue(report.path("artifactsRetained").asBoolean());
        assertEquals("known-scene-regions", report.path("regionSelection").asText());
        assertTrue(Files.isRegularFile(Path.of(report.path("sceneImage").asText())));
        assertTrue(Files.isRegularFile(outputDirectory.resolve("annotations.json")));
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
    }

    @Test
    void parsesNamedStagesAndRejectsUnknownNames() {
        assertEquals(com.jigsaw.solver.image.AnnotationPipelineEvaluation.Stage.TOUCHING_SPLIT,
                AnnotationStageEvaluation.parseStage("touching-split"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> AnnotationStageEvaluation.parseStage("not-a-stage"));
    }
}
