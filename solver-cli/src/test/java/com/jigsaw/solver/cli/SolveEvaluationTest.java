package com.jigsaw.solver.cli;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SolveEvaluationTest {
    @Test
    void measuresRankedAndAssignedPlacementsSeparately() throws Exception {
        var first = match("slot-0001", "piece-1", 1, true);
        var second = match("slot-0002", "piece-2", 3, false);
        var wrongAssignment = match("slot-0002", "piece-3", 1, true);
        var third = match("slot-0003", "piece-3", 4, false);
        List<PuzzlePiece> pieces = List.of(piece("piece-1"), piece("piece-2"), piece("piece-3"));
        SolveData data = new SolveData(Path.of("."), Path.of("workspace"), Path.of("reference"),
                1, 1, 1, 1, pieces, 3, true, "", List.of(first, second, wrongAssignment, third),
                List.of(first, wrongAssignment));
        var expected = Map.of("slot-0001", "piece-1", "slot-0002", "piece-2", "slot-0003", "piece-3");
        assertEquals(new SolveEvaluation.Metrics(3, 1, 2, 2, 1), SolveEvaluation.evaluate(data, expected));
        assertThrows(IOException.class, () -> SolveEvaluation.evaluate(data, Map.of("slot-9999", "piece-1")));
        assertThrows(IOException.class, () -> SolveEvaluation.evaluate(data, Map.of("slot-0001", "unknown")));
    }

    @Test
    void validatesReviewedPlacements(@TempDir Path directory) throws Exception {
        Path labels = directory.resolve("labels.json");
        Files.writeString(labels, """
                {"annotationArtifacts":"runs/annotation-test",
                 "placements":[{"slotId":"slot-0001","pieceId":"piece-1"}]}
                """);
        assertEquals(new SolveEvaluation.ReviewedPlacements(
                "runs/annotation-test", Map.of("slot-0001", "piece-1")), SolveEvaluation.readExpected(labels));
        Files.writeString(labels, """
                {"annotationArtifacts":"runs/annotation-test",
                 "placements":[{"slotId":"slot-0001","pieceId":"piece-1"},
                               {"slotId":"slot-0002","pieceId":"piece-1"}]}
                """);
        assertThrows(IOException.class, () -> SolveEvaluation.readExpected(labels));
        Files.writeString(labels, "{\"placements\":[]}");
        assertThrows(IOException.class, () -> SolveEvaluation.readExpected(labels));
        IOException error = assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[] {
                "evaluate", "--", "scene", labels.toString(), "reference.png"
        }));
        assertTrue(error.getMessage().contains("Reviewed placements must"));
        IOException legacy = assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[] {
                "evaluate", "solve", labels.toString()
        }));
        assertTrue(legacy.getMessage().contains("Reviewed placements must"));
    }

    @Test
    void comparesAlgorithmsWithoutPublishing(@TempDir Path directory) throws Exception {
        Path artifacts = Files.createDirectories(directory.resolve("runs").resolve("annotation-test"));
        BufferedImage workspace = new BufferedImage(99, 80, BufferedImage.TYPE_3BYTE_BGR);
        BufferedImage board = new BufferedImage(60, 80, BufferedImage.TYPE_3BYTE_BGR);
        BufferedImage mask = new BufferedImage(60, 80, BufferedImage.TYPE_INT_ARGB);
        var graphics = mask.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 60, 80);
            graphics.setComposite(java.awt.AlphaComposite.Clear);
            graphics.fillRect(10, 10, 20, 20);
        } finally {
            graphics.dispose();
        }
        ImageIO.write(workspace, "jpg", artifacts.resolve("loose-pieces-rectified.jpg").toFile());
        ImageIO.write(board, "jpg", artifacts.resolve("board-region.jpg").toFile());
        ImageIO.write(board, "jpg", artifacts.resolve("reference-image.jpg").toFile());
        ImageIO.write(mask, "png", artifacts.resolve("board-gap-outline.png").toFile());
        Files.writeString(directory.resolve("annotations.json"), """
                {
                  "formatVersion":1, "artifactDirectory":"runs/annotation-test",
                  "photo":"photo.jpg", "imageWidth":100, "imageHeight":100,
                  "board":[{"x":30,"y":5},{"x":90,"y":5},{"x":90,"y":85},{"x":30,"y":85}],
                  "loosePieceRegion":[{"x":0,"y":5},{"x":96,"y":5},{"x":96,"y":81},{"x":0,"y":81}],
                  "estimatedPieceSize":{"width":20,"height":20},
                  "pieceCandidates":[{"id":"piece-0001","bounds":{"x":10,"y":10,"width":20,"height":20},
                    "polygon":[{"x":10,"y":10},{"x":29,"y":10},{"x":29,"y":29},{"x":10,"y":29}],
                    "rectifiedBounds":{"x":10,"y":10,"width":20,"height":20},
                    "rectifiedPolygon":[{"x":10,"y":10},{"x":29,"y":10},{"x":29,"y":29},{"x":10,"y":29}],
                    "confidence":0.8,"contourPointCount":4}],
                  "boardTrace":{"boardWidth":60,"boardHeight":80,"progress":{"columns":6,"rows":8},
                    "gaps":[{"id":"gap","bounds":{"x":10,"y":10,"width":20,"height":20},
                      "polygon":[{"x":10,"y":10},{"x":29,"y":10},{"x":29,"y":29},{"x":10,"y":29}],
                      "confidence":1}]}
                }
                """);
        Path labels = directory.resolve("labels.json");
        Files.writeString(labels, """
                {"annotationArtifacts":"runs/annotation-test",
                 "placements":[{"slotId":"slot-0001","pieceId":"piece-0001"}]}
                """);
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "evaluate", directory.toString(), labels.toString(), "-no-flip",
                    "-min-score", "0", "-min-margin", "0"
            }));
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "evaluate", "solve", directory.toString(), labels.toString(), "-no-flip",
                    "-min-score", "0", "-min-margin", "0"
            }));
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "evaluate", "--", directory.toString(), labels.toString(), "-no-flip",
                    "-min-score", "0", "-min-margin", "0"
            }));
        } finally {
            System.setOut(original);
        }
        assertTrue(output.toString().contains("baseline: top-1 1/1"));
        assertTrue(output.toString().contains("lab-histogram: top-1 1/1"));
        assertTrue(output.toString().contains("Flipped-piece matching is disabled"));
        assertTrue(output.toString().contains("minimum score 0.0, minimum slot margin 0.0"));
        assertTrue(Files.notExists(directory.resolve("matches.json")));
        Files.writeString(labels, """
                {"annotationArtifacts":"runs/old",
                 "placements":[{"slotId":"slot-0001","pieceId":"piece-0001"}]}
                """);
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[] {
                "evaluate", directory.toString(), labels.toString()
        }));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {
                "evaluate", directory.toString(), labels.toString(), "-min-score", "0.5", "-min-score", "0.6"
        }));
    }

    private static PuzzlePiece piece(String id) {
        return new PuzzlePiece(id, new NormalizedBounds(0, 0, 1, 1), 4, 1);
    }

    private static SlotMatch match(String slot, String piece, int rank, boolean assigned) {
        return new SlotMatch(slot, piece, 0, 1, 0, 1.0, 1, rank, 0.1, assigned,
                null, null, false, true);
    }
}
