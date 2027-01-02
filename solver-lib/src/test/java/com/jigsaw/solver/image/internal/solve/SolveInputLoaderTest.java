package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.PuzzleReadiness;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;
import com.jigsaw.solver.image.internal.board.GridOccupancy;
import com.jigsaw.solver.image.internal.model.AnnotationData;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SolveInputLoaderTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path root;

    @Test
    void syntheticNormalizationPreservesMetadataAndReadinessWarnings() throws IOException {
        var saved = annotations("synthetic", 500);
        var loaded = load(saved);

        assertEquals(0, loaded.pieceCandidates().get(0).canonicalRotationDegrees());
        var expected = JSON.valueToTree(saved);
        ((com.fasterxml.jackson.databind.node.ObjectNode) expected.path("pieceCandidates").get(0))
                .put("canonicalRotationDegrees", 0.0);
        assertEquals(expected, JSON.valueToTree(loaded));

        var source = new PreparedPuzzle.Readiness(
                new PreparedPuzzle.Grid(10, 10, 100, 0),
                List.of(new GridOccupancy.Cell(0, 0, GridOccupancy.State.EMPTY, 0)),
                0, 100, 0, 100, 0,
                new PreparedPuzzle.Capabilities(false, false, false, false, false, false), List.of());
        var readiness = ReadinessView.from(source, loaded, false, false, null, List.of(), null);
        assertEquals(PuzzleReadiness.CellState.UNCERTAIN, readiness.cells().get(0).state());
        assertTrue(
                readiness.issues().stream().anyMatch(issue -> issue.code() == PuzzleReadiness.IssueCode.UNRELIABLE_GRID
                        && issue.message().contains("user-confirmed puzzle piece count 500")));
    }

    @Test
    void legacySyntheticAndNonSyntheticAnnotationsRetainTheirSemantics() throws IOException {
        var legacy = annotations("synthetic", null);
        assertFalse(JSON.valueToTree(legacy).has("confirmedPieceCount"));
        var loadedLegacy = load(legacy);
        assertNull(loadedLegacy.confirmedPieceCount());
        assertEquals(0, loadedLegacy.pieceCandidates().get(0).canonicalRotationDegrees());

        var photo = annotations("photo.jpg", 500);
        assertEquals(photo, load(photo));
    }

    private AnnotationData.Annotations load(AnnotationData.Annotations saved) throws IOException {
        Files.createDirectories(root.resolve("runs").resolve("fixture"));
        JSON.writeValue(root.resolve("annotations.json").toFile(), saved);
        return new SolveInputLoader().load(root, null).annotations();
    }

    private static AnnotationData.Annotations annotations(String photo, Integer confirmedCount) {
        var board = List.of(new AnnotationData.PixelPoint(0, 0), new AnnotationData.PixelPoint(100, 0),
                new AnnotationData.PixelPoint(100, 100), new AnnotationData.PixelPoint(0, 100));
        var bounds = new AnnotationData.PixelBounds(1, 2, 10, 10);
        var candidate = new AnnotationData.PieceCandidateAnnotation("piece-1", bounds, board, bounds, board,
                0.8, 4, "piece.png", 90, transform("canonical-cutout", "rectified-workspace"));
        var coordinates = new AnnotationData.CoordinateMetadata(
                transform("photo", "rectified-workspace"), transform("photo", "rectified-board"),
                transform("rectified-board", "rectified-workspace"), 1);
        var trace = new AnnotationData.BoardPieceTraceReport(100, 100,
                new AnnotationData.EstimatedPieceSize(10, 10), "note",
                new AnnotationData.PuzzleProgress(10, 10, 100, 0), List.of(), List.of(),
                PuzzleReadiness.GridProvenance.EXACT);
        return new AnnotationData.Annotations(photo, 100, 100, board, board, null, null,
                new AnnotationData.EstimatedPieceSize(10, 10), List.of(candidate), 1, "runs/fixture", trace,
                new AnnotationData.ReferenceAlignment("board", "reference"), true, false, CutStyle.CLASSIC,
                coordinates, "annotation", "method", "board", board, confirmedCount);
    }

    private static CoordinateTransform transform(String source, String target) {
        return new CoordinateTransform(source, target, "pixel", 100, 100, 100, 100,
                List.of(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0));
    }
}
