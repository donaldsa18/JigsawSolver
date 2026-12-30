package com.jigsaw.solver.image;

import com.jigsaw.solver.core.PuzzlePiece;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Rect;

final class PieceCandidate implements AutoCloseable {
    private final PuzzlePiece piece;
    private final MatOfPoint contour;
    private final Rect pixelBounds;

    PieceCandidate(PuzzlePiece piece, MatOfPoint contour, Rect pixelBounds) {
        this.piece = piece;
        this.contour = contour;
        this.pixelBounds = pixelBounds;
    }

    PuzzlePiece piece() {
        return piece;
    }

    MatOfPoint contour() {
        return contour;
    }

    Rect pixelBounds() {
        return pixelBounds;
    }

    @Override
    public void close() {
        contour.release();
    }
}
