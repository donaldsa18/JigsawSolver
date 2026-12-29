package com.jigsaw.solver.cli;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GroundTruthEvaluatorTest {
    @Test
    void calculatesObjectPrecisionAndRecallFromReviewedOutlines() throws Exception {
        GroundTruthAnnotationTool.Review review = new GroundTruthAnnotationTool.Review(
                "rectified.jpg",
                100,
                100,
                List.of(
                        outline("piece-0001", GroundTruthAnnotationTool.Source.OPENCV,
                                GroundTruthAnnotationTool.Status.CONFIRMED),
                        outline("piece-0002", GroundTruthAnnotationTool.Source.OPENCV,
                                GroundTruthAnnotationTool.Status.REJECTED),
                        outline("manual-0001", GroundTruthAnnotationTool.Source.MANUAL,
                                GroundTruthAnnotationTool.Status.CONFIRMED),
                        outline("manual-0002", GroundTruthAnnotationTool.Source.MANUAL,
                                GroundTruthAnnotationTool.Status.REJECTED)));

        GroundTruthEvaluator.Metrics metrics = new GroundTruthEvaluator().evaluate(
                review, List.of(candidate("piece-0001"), candidate("piece-0002")));

        assertEquals(1, metrics.truePositives());
        assertEquals(1, metrics.falsePositives());
        assertEquals(1, metrics.falseNegatives());
        assertEquals(0.5, metrics.precision());
        assertEquals(0.5, metrics.recall());
        assertEquals(0.5, metrics.f1());
    }

    @Test
    void refusesToEvaluateUnresolvedOrMissingCandidateReviews() {
        GroundTruthAnnotationTool.Review pending = new GroundTruthAnnotationTool.Review(
                "rectified.jpg", 100, 100,
                List.of(outline("piece-0001", GroundTruthAnnotationTool.Source.OPENCV,
                        GroundTruthAnnotationTool.Status.PENDING)));

        assertThrows(IOException.class, () -> new GroundTruthEvaluator().evaluate(
                pending, List.of(candidate("piece-0001"))));
        assertThrows(IOException.class, () -> new GroundTruthEvaluator().evaluate(
                new GroundTruthAnnotationTool.Review(
                        "rectified.jpg", 100, 100,
                        List.of(outline("piece-0001", GroundTruthAnnotationTool.Source.OPENCV,
                                GroundTruthAnnotationTool.Status.REJECTED))),
                List.of(candidate("piece-0001"), candidate("piece-0002"))));
    }

    private static GroundTruthAnnotationTool.Outline outline(
            String id, GroundTruthAnnotationTool.Source source, GroundTruthAnnotationTool.Status status) {
        return new GroundTruthAnnotationTool.Outline(
                id,
                source,
                status,
                List.of(
                        new GroundTruthAnnotationTool.PixelPoint(1, 1),
                        new GroundTruthAnnotationTool.PixelPoint(20, 1),
                        new GroundTruthAnnotationTool.PixelPoint(20, 20),
                        new GroundTruthAnnotationTool.PixelPoint(1, 20)));
    }

    private static DatasetAnnotationTool.PieceCandidateAnnotation candidate(String id) {
        DatasetAnnotationTool.PixelBounds bounds = new DatasetAnnotationTool.PixelBounds(1, 1, 20, 20);
        List<DatasetAnnotationTool.PixelPoint> polygon = List.of(
                new DatasetAnnotationTool.PixelPoint(1, 1),
                new DatasetAnnotationTool.PixelPoint(20, 1),
                new DatasetAnnotationTool.PixelPoint(20, 20),
                new DatasetAnnotationTool.PixelPoint(1, 20));
        return new DatasetAnnotationTool.PieceCandidateAnnotation(
                id, bounds, polygon, bounds, polygon, 0.5, 4, null, 0);
    }
}
