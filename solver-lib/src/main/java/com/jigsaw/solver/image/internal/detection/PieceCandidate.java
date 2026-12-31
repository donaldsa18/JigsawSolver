package com.jigsaw.solver.image.internal.detection;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import com.jigsaw.solver.core.PuzzlePiece;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Rect;

public final class PieceCandidate implements AutoCloseable {
    private final PuzzlePiece piece;
    private final MatOfPoint contour;
    private final Rect pixelBounds;

    @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
            justification = "The candidate takes ownership of this native contour and releases it on close.")
    public PieceCandidate(PuzzlePiece piece, MatOfPoint contour, Rect pixelBounds) {
        this.piece = piece;
        this.contour = contour;
        this.pixelBounds = copyRect(pixelBounds);
    }

    public PuzzlePiece piece() {
        return piece;
    }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP",
            justification = "Callers use the owned native contour for processing; this object releases it on close.")
    public MatOfPoint contour() {
        return contour;
    }

    public Rect pixelBounds() {
        return copyRect(pixelBounds);
    }

    private static Rect copyRect(Rect rect) {
        return new Rect(rect.x, rect.y, rect.width, rect.height);
    }

    @Override
    public void close() {
        contour.release();
    }
}
