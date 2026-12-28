package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GroundTruthAnnotationToolTest {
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
}
