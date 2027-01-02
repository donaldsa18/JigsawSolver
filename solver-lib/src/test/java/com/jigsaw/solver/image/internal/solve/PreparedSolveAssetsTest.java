package com.jigsaw.solver.image.internal.solve;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.PuzzleReadiness.IssueCode;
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

    @Test
    void invalidOcclusionDiscardsForegroundAndReportsItsCause(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var inputs = new SolveInputLoader().load(puzzle, null);
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            assertTrue(assets.readiness().ready(), assets.readiness().issues().toString());
            assertFalse(assets.prepared().foreground().empty());
        }
        Path maskPath = inputs.artifactDirectory().resolve("board-occlusion-mask.png");
        Mat wrongSize = Mat.zeros(1, 1, CvType.CV_8UC1);
        try {
            assertTrue(Imgcodecs.imwrite(maskPath.toString(), wrongSize));
        } finally {
            wrongSize.release();
        }
        Mat workspace;
        Mat contour;
        Mat cutout;
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            assertFalse(assets.readiness().ready());
            assertNull(assets.prepared().foreground());
            assertTrue(
                    assets.readiness().issues().stream().anyMatch(issue -> issue.code() == IssueCode.MISSING_FOREGROUND
                            && issue.message().contains("Board occlusion mask must be board-sized")));
            assertEquals(-1, assets.readiness().expectedLoosePieces());
            workspace = assets.workspace();
            contour = assets.pieces().get(0).contour();
            cutout = assets.prepared().pieces().get(0).cutout();
        }
        assertTrue(workspace.empty());
        assertTrue(contour.empty());
        assertTrue(cutout.empty());
        Files.delete(maskPath);
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            assertTrue(assets.readiness().ready(), assets.readiness().issues().toString());
        }
    }

    @Test
    void invalidGeometryAndMissingImageKeepCandidatePositions(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        var json = new ObjectMapper();
        ObjectNode annotations = (ObjectNode) json.readTree(path.toFile());
        var candidates = annotations.withArray("pieceCandidates");
        ((ObjectNode) candidates.get(0).path("rectifiedPolygon").get(0)).put("x", -1);
        ((ObjectNode) candidates.get(1)).put("confidence", -0.5);
        ((ObjectNode) candidates.get(2)).remove("imageFile");
        json.writeValue(path.toFile(), annotations);
        var inputs = new SolveInputLoader().load(puzzle, null);
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            assertFalse(assets.readiness().ready());
            assertNull(assets.pieces().get(0));
            assertNull(assets.pieces().get(1));
            assertEquals(candidates.get(2).path("id").asText(), assets.pieces().get(2).piece().id());
            var prepared = assets.prepared().pieces();
            assertEquals(candidates.get(0).path("id").asText(), prepared.get(0).id());
            assertEquals(candidates.get(1).path("id").asText(), prepared.get(1).id());
            assertFalse(prepared.get(0).cutout().empty());
            assertFalse(prepared.get(1).cutout().empty());
            assertNull(prepared.get(2).cutout());
            assertFalse(prepared.get(3).cutout().empty());
            assertTrue(
                    assets.readiness().issues().stream().anyMatch(issue -> issue.code() == IssueCode.INVALID_CANDIDATE
                            && issue.message().contains("Candidate 1: Polygon outside")));
            assertTrue(
                    assets.readiness().issues().stream().anyMatch(issue -> issue.code() == IssueCode.INVALID_CANDIDATE
                            && issue.message().contains("Candidate 2: Invalid piece candidate")));
            assertTrue(assets.readiness().issues().stream().anyMatch(issue -> issue.code() == IssueCode.MISSING_CUTOUT
                    && issue.message().contains(candidates.get(2).path("id").asText())));
        }
    }

    @Test
    void staleWorkspaceDimensionsBlockReadiness(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var inputs = new SolveInputLoader().load(puzzle, null);
        Path workspacePath = inputs.artifactDirectory().resolve("loose-pieces-rectified.jpg");
        Mat wrongSize = Mat.zeros(16, 16, CvType.CV_8UC3);
        try {
            assertTrue(Imgcodecs.imwrite(workspacePath.toString(), wrongSize));
        } finally {
            wrongSize.release();
        }
        try (var assets = PreparedSolveAssets.load(inputs, SolveOptions.defaults())) {
            assertFalse(assets.readiness().ready());
            assertTrue(assets.readiness().issues().stream().anyMatch(issue -> issue.code() == IssueCode.INVALID_SCALE
                    && issue.message().contains("Persisted coordinate dimensions do not match")));
        }
    }
}
