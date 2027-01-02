package com.jigsaw.solver.image.internal.solve;

import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Mat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreparedSolveAssetsTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void ownsBorrowedImagesAndContoursUntilClosed(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var inputs = new SolveInputLoader().load(puzzle, null);
        Mat workspace;
        Mat board;
        Mat foreground;
        Mat contour;
        Mat cutout;
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            assertTrue(assets.readiness().ready(), assets.readiness().issues().toString());
            workspace = assets.workspace();
            board = assets.prepared().board();
            foreground = assets.prepared().foreground();
            contour = assets.pieces().get(0).contour();
            cutout = assets.prepared().pieces().get(0).cutout();
            assertFalse(workspace.empty());
            assertFalse(board.empty());
            assertFalse(foreground.empty());
            assertFalse(contour.empty());
            assertFalse(cutout.empty());
        }
        assertTrue(workspace.empty());
        assertTrue(board.empty());
        assertTrue(foreground.empty());
        assertTrue(contour.empty());
        assertTrue(cutout.empty());
    }

    @Test
    void duplicateIdsKeepCutoutsAlignedWithCandidatePositions(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        var json = new ObjectMapper();
        ObjectNode annotations = (ObjectNode) json.readTree(path.toFile());
        var candidates = annotations.withArray("pieceCandidates");
        String id = candidates.get(0).path("id").asText();
        ((ObjectNode) candidates.get(1)).put("id", id).put("imageFile", "missing.png");
        json.writeValue(path.toFile(), annotations);
        var inputs = new SolveInputLoader().load(puzzle, null);
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            var pieces = assets.prepared().pieces();
            assertEquals(id, pieces.get(0).id());
            assertEquals(id, pieces.get(1).id());
            assertFalse(pieces.get(0).cutout().empty());
            assertNull(pieces.get(1).cutout());
            assertSame(pieces.get(0).cutout(), assets.input().canonicalPieces().get(id));
            assertTrue(assets.readiness().issues().stream()
                    .anyMatch(issue -> issue.code() == com.jigsaw.solver.image.PuzzleReadiness.IssueCode.DUPLICATE_ID));
        }
    }
}
