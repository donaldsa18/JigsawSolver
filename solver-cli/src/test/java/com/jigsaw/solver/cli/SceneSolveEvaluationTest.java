package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.SyntheticPuzzle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneSolveEvaluationTest {
    @Test
    void endToEndEvaluationReportsMeasuredDetectionAndSolverStages(@TempDir Path directory) throws Exception {
        Path puzzleDirectory = directory.resolve("scene");
        SyntheticPuzzle.generate(puzzleDirectory,
                new SyntheticPuzzle.Options(2, 2, 42, null, 50, true));
        var generated = SyntheticPuzzle.readGenerated(puzzleDirectory);
        Path artifacts = puzzleDirectory.resolve(generated.annotationArtifacts());
        Path sceneTruth = artifacts.resolve("scene-ground-truth.json");
        Path annotationDirectory = directory.resolve("ordinary-annotations");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        int exit;
        try {
            System.setOut(new PrintStream(output, true));
            exit = JigsawSolverCli.run(new String[] {
                    "evaluate", "scene-solve", sceneTruth.toString(), annotationDirectory.toString(),
                    "-algorithm", "genetic", "-json"
            });
        } finally {
            System.setOut(original);
        }
        var report = new ObjectMapper().readTree(output.toByteArray());
        assertEquals(42, report.path("seed").asInt());
        assertEquals(2, report.path("expectedRows").asInt());
        assertEquals(2, report.path("expectedColumns").asInt());
        assertEquals(2, report.path("expectedLoosePieces").asInt());
        assertEquals("known-scene-regions", report.path("regionSelection").asText());
        assertFalse(report.path("groundTruthUsedForSolving").asBoolean());
        assertTrue(report.path("annotationSeconds").asDouble() >= 0);
        assertTrue(report.path("totalSeconds").asDouble() >= report.path("annotationSeconds").asDouble());

        var segmentation = report.path("segmentation");
        assertTrue(segmentation.path("expectedPieces").asInt() == 2);
        assertTrue(segmentation.path("detectedPieces").asInt() >= 0);
        assertEquals(segmentation.path("matchedPieces").asInt(),
                segmentation.path("detectedToExpected").size());
        assertEquals(segmentation.path("expectedPieces").asInt() - segmentation.path("matchedPieces").asInt(),
                segmentation.path("missedPieces").asInt());
        assertEquals(segmentation.path("detectedPieces").asInt() - segmentation.path("matchedPieces").asInt(),
                segmentation.path("extraPieces").asInt());
        assertTrue(report.path("gridInference").path("correct").isBoolean()
                || report.path("gridInference").path("correct").isNull());
        assertEquals(3, report.path("generatorCoverageLimitations").size());
        assertEquals(1, report.path("solvers").size());
        var solver = report.path("solvers").get(0);
        assertEquals("genetic", solver.path("algorithm").asText());
        assertTrue(List.of("ok", "failed").contains(solver.path("status").asText()));
        if (solver.path("status").asText().equals("ok")) {
            assertEquals(2, solver.path("metrics").path("pieces").asInt());
            assertEquals(solver.path("metrics").path("solved").asBoolean(),
                    solver.path("assemblyCorrect").asBoolean());
            assertTrue(solver.path("seconds").isArray());
        } else {
            assertTrue(solver.path("error").isTextual());
        }
        assertEquals(exit == 0, report.path("errors").isEmpty()
                && !solver.path("status").asText().equals("failed"));

        output.reset();
        try {
            System.setOut(new PrintStream(output, true));
            JigsawSolverCli.run(new String[] {
                    "evaluate", "scene-solve", sceneTruth.toString(), annotationDirectory.toString(),
                    "-algorithm", "zolver", "-json"
            });
        } finally {
            System.setOut(original);
        }
        var unsupported = new ObjectMapper().readTree(output.toByteArray()).path("solvers").get(0);
        assertEquals("unsupported", unsupported.path("status").asText());
        assertTrue(unsupported.path("error").asText().contains("unstarted"));
    }

    @Test
    void scoringKeepsMissingAndExtraDetectionsSeparateFromCorrectAssembly() throws Exception {
        var generated = generatedPuzzle();
        var incomplete = SceneSolveEvaluation.score(generated, Map.of("det-a", "a"),
                data(List.of(match("det-a", 32, 32, 0), match("false-positive", 96, 96, 0))));
        assertEquals(1, incomplete.mappedSuggestions());
        assertEquals(1, incomplete.unmappedSuggestions());
        assertEquals(1, incomplete.metrics().correctPositions());
        assertFalse(incomplete.assemblyComplete());
        assertFalse(incomplete.assemblyCorrect());

        var completeButWrongPose = SceneSolveEvaluation.score(generated,
                Map.of("det-a", "a", "det-b", "b"),
                data(List.of(match("det-a", 32, 32, 45), match("det-b", 96, 32, 0))));
        assertTrue(completeButWrongPose.assemblyComplete());
        assertFalse(completeButWrongPose.assemblyCorrect());
        assertEquals(1, completeButWrongPose.metrics().correctPoses());

        var invalidTarget = SceneSolveEvaluation.score(generated, Map.of("det-a", "a", "det-b", "b"),
                data(List.of(match("det-a", 32, 32, 0), match("det-b", 128, 32, 0))));
        assertEquals(1, invalidTarget.metrics().invalidTargets());
        assertFalse(invalidTarget.assemblyComplete());
        assertFalse(invalidTarget.assemblyCorrect());
    }

    private static SyntheticPuzzle.Generated generatedPuzzle() {
        return new SyntheticPuzzle.Generated(new SyntheticPuzzle.Dataset(1, 7, 2, 2, "white",
                List.of(placement("a", 0, 0), placement("b", 0, 1))), "runs/test", 128, 128);
    }

    private static SyntheticPuzzle.Placement placement(String id, int row, int column) {
        int x = column * 64;
        int y = row * 64;
        return new SyntheticPuzzle.Placement("slot-" + id, id, 0, 0, 0, List.of(
                new SyntheticPuzzle.Pixel(x, y), new SyntheticPuzzle.Pixel(x + 63, y),
                new SyntheticPuzzle.Pixel(x + 63, y + 63), new SyntheticPuzzle.Pixel(x, y + 63)));
    }

    private static SlotMatch match(String id, double x, double y, double rotation) {
        return new SlotMatch("slot-" + id, id, rotation, 1, 0, null, 1, 1, 0,
                true, x, y, false, true);
    }

    private static SolveData data(List<SlotMatch> suggestions) {
        return new SolveData(Path.of("."), Path.of("workspace"), null, 128, 128, 0, 0,
                List.<PuzzlePiece>of(), 4, false, "", suggestions, suggestions);
    }
}
