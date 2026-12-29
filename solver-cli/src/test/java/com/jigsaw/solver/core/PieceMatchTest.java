package com.jigsaw.solver.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PieceMatchTest {
    private final PuzzlePiece piece =
            new PuzzlePiece("piece", new NormalizedBounds(0.1, 0.1, 0.2, 0.2), 4, 0.5);

    @Test
    void rejectsInvalidTargetsConfidenceAndInlierCounts() {
        assertThrows(NullPointerException.class, () -> new PieceMatch(null, 0.5, 0.5, 0.8, 8));
        assertThrows(IllegalArgumentException.class,
                () -> new PieceMatch(piece, Double.NaN, 0.5, 0.8, 8));
        assertThrows(IllegalArgumentException.class, () -> new PieceMatch(piece, -0.1, 0.5, 0.8, 8));
        assertThrows(IllegalArgumentException.class, () -> new PieceMatch(piece, 0.5, 1.1, 0.8, 8));
        assertThrows(IllegalArgumentException.class,
                () -> new PieceMatch(piece, 0.5, 0.5, Double.NaN, 8));
        assertThrows(IllegalArgumentException.class, () -> new PieceMatch(piece, 0.5, 0.5, -0.1, 8));
        assertThrows(IllegalArgumentException.class, () -> new PieceMatch(piece, 0.5, 0.5, 1.1, 8));
        assertThrows(IllegalArgumentException.class, () -> new PieceMatch(piece, 0.5, 0.5, 0.8, -1));
    }
}
