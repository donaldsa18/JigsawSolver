package com.jigsaw.solver.image;

import java.io.IOException;
import java.util.List;

import com.jigsaw.solver.image.internal.geometry.PieceGeometrySupport;

/** Shared piece scaling rules for placement and rendering. */
public final class PieceGeometry {
    private PieceGeometry() {
    }

    /** Scale a canonical silhouette to the source contour's pixel area. */
    public static double sourceScale(SolveRenderer.PieceGeometry piece, int spriteArea) throws IOException {
        return PieceGeometrySupport.sourceScale(piece, spriteArea);
    }

    /** Apply the same rotated-size cap used by placement fitting. */
    public static double destinationScale(
            List<SolveRenderer.Point> silhouette, double sourceFactor, double boardSize, double workspaceSize,
            double degrees, boolean flipped) {
        return PieceGeometrySupport.destinationScale(
                silhouette, sourceFactor, boardSize, workspaceSize, degrees, flipped);
    }
}
