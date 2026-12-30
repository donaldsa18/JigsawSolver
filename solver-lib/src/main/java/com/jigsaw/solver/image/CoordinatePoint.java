package com.jigsaw.solver.image;

/** A finite point in the pixel coordinate space identified by its containing geometry. */
public record CoordinatePoint(double x, double y) {
    public CoordinatePoint {
        if (!Double.isFinite(x) || !Double.isFinite(y)) {
            throw new IllegalArgumentException("Coordinate points must be finite.");
        }
    }
}
