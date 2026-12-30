package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.SyntheticPuzzle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneratedSolveEvaluationTest {
    @Test
    void scoresWholeBoardRotationAndPieceOrientationSeparately() throws Exception {
        var puzzle = puzzle(List.of(
                placement("a", 0, 0, 30), placement("b", 0, 1, 60),
                placement("c", 1, 0, 90), placement("d", 1, 1, 120)));
        var expected = GeneratedSolveEvaluation.expected(puzzle);
        var data = data(List.of(
                match("a", 1, 0, 60), match("b", 0, 0, 30),
                match("c", 1, 1, 0), match("d", 0, 1, -30)));
        var metrics = GeneratedSolveEvaluation.evaluate(puzzle, expected, data);
        assertEquals(4, metrics.correctPositions());
        assertEquals(4, metrics.correctPoses());
        assertEquals(1, metrics.clockwiseQuarterTurns());
        assertEquals(4, metrics.correctNeighborPairs());
        assertEquals(4, metrics.suggestedNeighborPairs());
        assertEquals(4, metrics.expectedNeighborPairs());
        assertTrue(metrics.solved());

        var wrongRotation = data(List.of(
                match("a", 1, 0, 80), match("b", 0, 0, 30),
                match("c", 1, 1, 0), match("d", 0, 1, -30)));
        var rotated = GeneratedSolveEvaluation.evaluate(puzzle, expected, wrongRotation);
        assertEquals(4, rotated.correctPositions());
        assertEquals(3, rotated.correctPoses());
        assertFalse(rotated.solved());
    }

    @Test
    void fixedBoardsAreNotRotatedAndMissingOrInvalidTargetsCountAgainstCoverage() throws Exception {
        var puzzle = puzzle(List.of(placement("a", 0, 0, 30), placement("b", 0, 1, 60),
                placement("c", 1, 0, 90)));
        var expected = GeneratedSolveEvaluation.expected(puzzle);
        var data = data(List.of(match("a", 1, 0, 60), match("b", 0, 0, 30),
                new SlotMatch("slot-3", "c", 0, 1, 0, null, 1, 1, 0, true,
                        null, null, false, true)));
        var metrics = GeneratedSolveEvaluation.evaluate(puzzle, expected, data);
        assertEquals(0, metrics.clockwiseQuarterTurns());
        assertEquals(0, metrics.correctPositions());
        assertEquals(1, metrics.invalidTargets());
        assertEquals(3, metrics.suggested());
        assertEquals(2, metrics.expectedNeighborPairs());
        assertFalse(metrics.solved());
        assertThrows(IOException.class, () -> GeneratedSolveEvaluation.evaluate(puzzle, expected,
                data(List.of(match("a", 0, 0, 0), match("b", 0, 0, 0)))));
    }

    @Test
    void alignsAnUnstartedPartialClusterWithoutInventingOtherPlacements() throws Exception {
        List<SyntheticPuzzle.Placement> placements = new ArrayList<>();
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                placements.add(placement("p" + row + column, row, column, 0));
            }
        }
        var puzzle = new SyntheticPuzzle.Generated(
                new SyntheticPuzzle.Dataset(1, 42, 3, 3, "white", placements), "runs/test", 192, 192);
        var metrics = GeneratedSolveEvaluation.evaluate(puzzle, GeneratedSolveEvaluation.expected(puzzle),
                data(List.of(match("p11", 0, 0, 0))));
        assertEquals(1, metrics.correctPositions());
        assertEquals(1, metrics.correctPoses());
        assertEquals(1, metrics.rowShift());
        assertEquals(1, metrics.columnShift());
        assertEquals(1, metrics.suggested());
        assertEquals(9, metrics.pieces());
        assertFalse(metrics.solved());
    }

    @Test
    void acceptsHalfTurnsForRectangularUnstartedPuzzles() throws Exception {
        List<SyntheticPuzzle.Placement> placements = new ArrayList<>();
        List<SlotMatch> matches = new ArrayList<>();
        for (int row = 0; row < 2; row++) {
            for (int column = 0; column < 3; column++) {
                String id = "p" + row + column;
                placements.add(placement(id, row, column, 0));
                matches.add(match(id, 1 - row, 2 - column, 180));
            }
        }
        var puzzle = new SyntheticPuzzle.Generated(
                new SyntheticPuzzle.Dataset(1, 42, 2, 3, "white", placements), "runs/test", 192, 128);
        var metrics = GeneratedSolveEvaluation.evaluate(puzzle, GeneratedSolveEvaluation.expected(puzzle), data(matches));
        assertEquals(6, metrics.correctPoses());
        assertEquals(2, metrics.clockwiseQuarterTurns());
        assertTrue(metrics.solved());
    }

    @Test
    void comparesGeneratedPuzzleAndKeepsReviewedEvaluationSeparate(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("generated");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, 50));
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "evaluate", "solve", root.toString(), "-repeat", "2", "-json"
            }));
        } finally {
            System.setOut(original);
        }
        var report = new ObjectMapper().readTree(output.toByteArray());
        assertEquals(42, report.path("seed").asInt());
        assertEquals(2, report.path("placedPieces").asInt());
        assertEquals(2, report.path("loosePieces").asInt());
        assertEquals(7, report.path("algorithms").size());
        for (var algorithm : report.path("algorithms")) {
            if (algorithm.path("algorithm").asText().equals("zolver")) {
                assertEquals("unsupported", algorithm.path("status").asText());
            } else {
                assertEquals("ok", algorithm.path("status").asText(), algorithm.toString());
                assertEquals(2, algorithm.path("seconds").size());
                assertEquals(2, algorithm.path("metrics").path("pieces").asInt());
                assertTrue(algorithm.path("stable").asBoolean());
            }
        }
        assertFalse(Files.exists(root.resolve("matches.json")));
        output.reset();
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "evaluate", "solve", root.toString(), "-algorithm", "zolver", "-json"
            }));
        } finally {
            System.setOut(original);
        }
        var single = new ObjectMapper().readTree(output.toByteArray()).path("algorithms");
        assertEquals(1, single.size());
        assertEquals("unsupported", single.get(0).path("status").asText());
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {
                "evaluate", "solve", root.toString(), "-repeat", "0"
        }));
        Path truthPath = root.resolve(SyntheticPuzzle.readGenerated(root).annotationArtifacts())
                .resolve("ground-truth.json");
        var mapper = new ObjectMapper();
        var truth = mapper.readTree(truthPath.toFile());
        var point = (com.fasterxml.jackson.databind.node.ObjectNode) truth.path("placements").get(0)
                .path("slotContour").get(0);
        point.put("x", point.path("x").asInt() == 0 ? 1 : point.path("x").asInt() - 1);
        mapper.writeValue(truthPath.toFile(), truth);
        var error = assertThrows(IOException.class, () -> SyntheticPuzzle.readGenerated(root));
        assertTrue(error.getMessage().contains("gap contours disagree"));
    }

    @Test
    void reportsIndividualSolverFailuresAndReturnsNonzero(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("generated");
        var dataset = SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 42, null, 50));
        Path artifacts = root.resolve(SyntheticPuzzle.readGenerated(root).annotationArtifacts());
        Files.delete(artifacts.resolve("pieces").resolve(dataset.placements().get(0).pieceId() + ".png"));
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(1, JigsawSolverCli.run(new String[] {
                    "evaluate", "solve", root.toString(), "-algorithm", "puzzlesolver", "-json"
            }));
        } finally {
            System.setOut(original);
        }
        var result = new ObjectMapper().readTree(output.toByteArray()).path("algorithms").get(0);
        assertEquals("failed", result.path("status").asText());
        assertTrue(result.path("error").asText().contains("Could not read canonical"));
    }

    @Test
    void identifiesSlotMatchersAsUnsupportedForAnUnstartedPuzzle(@TempDir Path directory) throws Exception {
        Path root = directory.resolve("generated");
        SyntheticPuzzle.generate(root, new SyntheticPuzzle.Options(2, 2, 43, null, 0));
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "evaluate", "solve", root.toString(), "-algorithm", "baseline", "-json"
            }));
        } finally {
            System.setOut(original);
        }
        var result = new ObjectMapper().readTree(output.toByteArray()).path("algorithms").get(0);
        assertEquals("unsupported", result.path("status").asText());
        assertTrue(result.path("error").asText().contains("existing assembled boundary"));
    }

    private static SyntheticPuzzle.Generated puzzle(List<SyntheticPuzzle.Placement> placements) {
        return new SyntheticPuzzle.Generated(new SyntheticPuzzle.Dataset(1, 42, 2, 2, "white", placements),
                "runs/test", 128, 128);
    }

    private static SyntheticPuzzle.Placement placement(String id, int row, int column, int rotation) {
        int x = column * 64;
        int y = row * 64;
        return new SyntheticPuzzle.Placement("slot-" + id, id, rotation, 0, 0, List.of(
                new SyntheticPuzzle.Pixel(x, y), new SyntheticPuzzle.Pixel(x + 63, y),
                new SyntheticPuzzle.Pixel(x + 63, y + 63), new SyntheticPuzzle.Pixel(x, y + 63)));
    }

    private static SlotMatch match(String id, int row, int column, double rotation) {
        return new SlotMatch("slot-" + id, id, rotation, 1, 0, null, 1, 1, 0, true,
                column * 64.0 + 32, row * 64.0 + 32, false, true);
    }

    private static SolveData data(List<SlotMatch> matches) {
        List<PuzzlePiece> pieces = new ArrayList<>();
        for (SlotMatch match : matches) {
            pieces.add(new PuzzlePiece(match.pieceId(), new NormalizedBounds(0, 0, 1, 1), 4, 1));
        }
        return new SolveData(Path.of("."), Path.of("workspace"), null, 128, 128, 0, 0,
                pieces, 4, false, "", matches, matches);
    }
}
