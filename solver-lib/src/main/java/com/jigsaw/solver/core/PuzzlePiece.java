package com.jigsaw.solver.core;

import java.util.Objects;

public record PuzzlePiece(String id, NormalizedBounds bounds, int contourPointCount, double shapeConfidence) {
    public PuzzlePiece {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(bounds, "bounds");
        if (id.isBlank()) {
            throw new IllegalArgumentException("Piece id must not be blank");
        }
        if (contourPointCount < 0) {
            throw new IllegalArgumentException("Contour point count must not be negative");
        }
        if (!Double.isFinite(shapeConfidence) || shapeConfidence < 0 || shapeConfidence > 1) {
            throw new IllegalArgumentException("Shape confidence must be between 0 and 1");
        }
    }
}
