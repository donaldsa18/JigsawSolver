package com.jigsaw.solver.image.internal.solve;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.jigsaw.solver.image.internal.run.OptionalMetricSerializer;

public record BoardSlotMatch(
        String slotId,
        String pieceId,
        double rotationDegrees,
        @JsonSerialize(using = OptionalMetricSerializer.class) double shapeOverlap,
        @JsonSerialize(using = OptionalMetricSerializer.class) double outsideSlotFraction,
        Double colorSimilarity,
        @JsonSerialize(using = OptionalMetricSerializer.class) double score,
        int rank,
        @JsonSerialize(using = OptionalMetricSerializer.class) double slotMargin,
        boolean globallyAssigned,
        Double targetX,
        Double targetY,
        boolean flipped,
        boolean eligible) {
    public BoardSlotMatch(
            String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
            double outsideSlotFraction, Double colorSimilarity, double score, int rank,
            double slotMargin, boolean globallyAssigned, Double targetX, Double targetY,
            boolean flipped) {
        this(slotId, pieceId, rotationDegrees, shapeOverlap, outsideSlotFraction, colorSimilarity,
                score, rank, slotMargin, globallyAssigned, targetX, targetY, flipped, true);
    }

    public BoardSlotMatch(
            String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
            double outsideSlotFraction, Double colorSimilarity, double score, int rank,
            double slotMargin, boolean globallyAssigned) {
        this(slotId, pieceId, rotationDegrees, shapeOverlap, outsideSlotFraction, colorSimilarity,
                score, rank, slotMargin, globallyAssigned, null, null, false);
    }

    public BoardSlotMatch(
            String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
            double outsideSlotFraction, Double colorSimilarity, double score, int rank,
            double slotMargin, boolean globallyAssigned, boolean flipped) {
        this(slotId, pieceId, rotationDegrees, shapeOverlap, outsideSlotFraction, colorSimilarity,
                score, rank, slotMargin, globallyAssigned, null, null, flipped);
    }
}
