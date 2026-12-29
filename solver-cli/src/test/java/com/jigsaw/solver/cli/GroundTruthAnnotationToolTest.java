package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GroundTruthAnnotationToolTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void roundTripsReviewedPolygonStatesAsJson() throws Exception {
        GroundTruthAnnotationTool.Review review = new GroundTruthAnnotationTool.Review(
                "rectified.jpg",
                3200,
                1930,
                List.of(new GroundTruthAnnotationTool.Outline(
                        "piece-0001",
                        GroundTruthAnnotationTool.Source.OPENCV,
                        GroundTruthAnnotationTool.Status.CONFIRMED,
                        List.of(
                                new GroundTruthAnnotationTool.PixelPoint(10, 12),
                                new GroundTruthAnnotationTool.PixelPoint(24, 12),
                                new GroundTruthAnnotationTool.PixelPoint(20, 28)))));

        ObjectMapper json = new ObjectMapper();
        String encoded = json.writeValueAsString(review);
        GroundTruthAnnotationTool.Review decoded =
                json.readValue(encoded, GroundTruthAnnotationTool.Review.class);

        assertEquals(review, decoded);
    }

    @Test
    void refusesToOverwriteMachineAnnotations(@TempDir Path directory) {
        IOException exception = assertThrows(IOException.class, () ->
                new GroundTruthAnnotationTool().annotate(
                        directory, directory.resolve("annotations.json")));
        assertTrue(exception.getMessage().contains("must not overwrite"));
    }

    @Test
    void rejectsMachineAnnotationsWithoutCandidateList(@TempDir Path directory) throws Exception {
        DatasetAnnotationTool.Annotations annotations = new DatasetAnnotationTool.Annotations(
                "photo.jpg", 100, 100, List.of(), List.of(), null, null, null, null);
        new ObjectMapper().writeValue(directory.resolve("annotations.json").toFile(), annotations);

        IOException exception = assertThrows(IOException.class, () ->
                new GroundTruthAnnotationTool().annotate(
                        directory, directory.resolve("ground-truth.json")));
        assertTrue(exception.getMessage().contains("no piece candidate list"));
    }

    @Test
    void restoresReviewedAndManualOutlinesInPreviewCoordinates(@TempDir Path directory) throws Exception {
        Path imagePath = directory.resolve("loose-pieces-rectified.jpg");
        Path reviewPath = directory.resolve("ground-truth.json");
        DatasetAnnotationTool.PieceCandidateAnnotation candidate = candidate("piece-0001");
        GroundTruthAnnotationTool.Review saved = new GroundTruthAnnotationTool.Review(
                imagePath.toAbsolutePath().toString(),
                100,
                80,
                List.of(
                        outline(candidate.id(), GroundTruthAnnotationTool.Source.OPENCV,
                                GroundTruthAnnotationTool.Status.CONFIRMED, 20),
                        outline("manual-0001", GroundTruthAnnotationTool.Source.MANUAL,
                                GroundTruthAnnotationTool.Status.PENDING, 40)));
        JSON.writeValue(reviewPath.toFile(), saved);

        List<GroundTruthAnnotationTool.Outline> restored =
                GroundTruthAnnotationTool.loadInitialOutlines(
                        annotations(candidate), reviewPath, imagePath, 100, 80, 0.5, 0.25);

        assertEquals(2, restored.size());
        assertEquals(GroundTruthAnnotationTool.Status.CONFIRMED, restored.get(0).status());
        assertEquals(new GroundTruthAnnotationTool.PixelPoint(10, 5), restored.get(0).polygon().get(0));
        assertEquals("manual-0001", restored.get(1).id());
        assertEquals(new GroundTruthAnnotationTool.PixelPoint(20, 10), restored.get(1).polygon().get(0));

        List<GroundTruthAnnotationTool.Outline> initial =
                GroundTruthAnnotationTool.loadInitialOutlines(
                        annotations(candidate), directory.resolve("missing-review.json"),
                        imagePath, 100, 80, 0.5, 0.25);
        assertEquals(GroundTruthAnnotationTool.Status.PENDING, initial.get(0).status());
        assertEquals(new GroundTruthAnnotationTool.PixelPoint(5, 3), initial.get(0).polygon().get(0));
    }

    @Test
    void rejectsStaleOrInvalidSavedOutlineData(@TempDir Path directory) throws Exception {
        Path imagePath = directory.resolve("loose-pieces-rectified.jpg");
        Path reviewPath = directory.resolve("ground-truth.json");
        DatasetAnnotationTool.PieceCandidateAnnotation candidate = candidate("piece-0001");
        GroundTruthAnnotationTool.Review stale = new GroundTruthAnnotationTool.Review(
                directory.resolve("another-image.jpg").toAbsolutePath().toString(),
                100, 80, List.of());
        JSON.writeValue(reviewPath.toFile(), stale);
        assertThrows(IOException.class, () -> GroundTruthAnnotationTool.loadInitialOutlines(
                annotations(candidate), reviewPath, imagePath, 100, 80, 1, 1));

        GroundTruthAnnotationTool.Review invalid = new GroundTruthAnnotationTool.Review(
                imagePath.toAbsolutePath().toString(),
                100,
                80,
                List.of(outline("manual-0001", GroundTruthAnnotationTool.Source.MANUAL,
                        GroundTruthAnnotationTool.Status.CONFIRMED, 100)));
        JSON.writeValue(reviewPath.toFile(), invalid);
        assertThrows(IOException.class, () -> GroundTruthAnnotationTool.loadInitialOutlines(
                annotations(candidate), reviewPath, imagePath, 100, 80, 1, 1));
    }

    private static DatasetAnnotationTool.Annotations annotations(
            DatasetAnnotationTool.PieceCandidateAnnotation candidate) {
        return new DatasetAnnotationTool.Annotations(
                "photo.jpg", 100, 80, List.of(), List.of(), null, null,
                new DatasetAnnotationTool.EstimatedPieceSize(20, 20), List.of(candidate));
    }

    private static DatasetAnnotationTool.PieceCandidateAnnotation candidate(String id) {
        DatasetAnnotationTool.PixelBounds bounds = new DatasetAnnotationTool.PixelBounds(10, 10, 20, 20);
        List<DatasetAnnotationTool.PixelPoint> points = List.of(
                new DatasetAnnotationTool.PixelPoint(10, 10),
                new DatasetAnnotationTool.PixelPoint(30, 10),
                new DatasetAnnotationTool.PixelPoint(30, 30),
                new DatasetAnnotationTool.PixelPoint(10, 30));
        return new DatasetAnnotationTool.PieceCandidateAnnotation(
                id, bounds, points, bounds, points, 0.8, 4, null, 0);
    }

    private static GroundTruthAnnotationTool.Outline outline(
            String id,
            GroundTruthAnnotationTool.Source source,
            GroundTruthAnnotationTool.Status status,
            int coordinate) {
        return new GroundTruthAnnotationTool.Outline(
                id,
                source,
                status,
                List.of(
                        new GroundTruthAnnotationTool.PixelPoint(coordinate, coordinate),
                        new GroundTruthAnnotationTool.PixelPoint(coordinate + 10, coordinate),
                        new GroundTruthAnnotationTool.PixelPoint(coordinate + 10, coordinate + 10)));
    }
}
