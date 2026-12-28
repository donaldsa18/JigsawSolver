package com.jigsaw.solver.core;

import java.util.Objects;

public record PieceMatch(
        PuzzlePiece piece,
        double targetX,
        double targetY,
        double confidence,
        int inlierCount) {
    public PieceMatch {
        Objects.requireNonNull(piece, "piece");
        if (!Double.isFinite(targetX) || !Double.isFinite(targetY)
                || targetX < 0 || targetX > 1 || targetY < 0 || targetY > 1) {
            throw new IllegalArgumentException("Target coordinates must be between 0 and 1");
        }
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
            throw new IllegalArgumentException("Match confidence must be between 0 and 1");
        }
        if (inlierCount < 0) {
            throw new IllegalArgumentException("Inlier count must not be negative");
        }
    }
}
