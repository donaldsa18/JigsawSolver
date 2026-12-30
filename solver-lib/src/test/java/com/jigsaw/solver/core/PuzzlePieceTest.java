package com.jigsaw.solver.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;

class PuzzlePieceTest {
    private final NormalizedBounds bounds = new NormalizedBounds(0.1, 0.2, 0.3, 0.4);

    @Test
    void rejectsInvalidIdentityGeometryAndConfidence() {
        assertThrows(NullPointerException.class, () -> new PuzzlePiece(null, bounds, 4, 0.5));
        assertThrows(NullPointerException.class, () -> new PuzzlePiece("piece", null, 4, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new PuzzlePiece(" ", bounds, 4, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new PuzzlePiece("piece", bounds, -1, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new PuzzlePiece("piece", bounds, 4, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new PuzzlePiece("piece", bounds, 4, -0.1));
        assertThrows(IllegalArgumentException.class, () -> new PuzzlePiece("piece", bounds, 4, 1.1));
    }
}
