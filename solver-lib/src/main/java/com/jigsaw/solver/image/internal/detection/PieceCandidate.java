package com.jigsaw.solver.image.internal.detection;

import org.opencv.core.MatOfPoint;
import org.opencv.core.Rect;

import com.jigsaw.solver.core.PuzzlePiece;

public final class PieceCandidate implements AutoCloseable {
    private final PuzzlePiece piece;
    private final MatOfPoint contour;
    private final Rect pixelBounds;

    public PieceCandidate(PuzzlePiece piece, MatOfPoint contour, Rect pixelBounds) {
        this.piece = piece;
        this.contour = contour;
        this.pixelBounds = pixelBounds;
    }

    public PuzzlePiece piece() {
        return piece;
    }

    public MatOfPoint contour() {
        return contour;
    }

    public Rect pixelBounds() {
        return pixelBounds;
    }

    @Override
    public void close() {
        contour.release();
    }
}
