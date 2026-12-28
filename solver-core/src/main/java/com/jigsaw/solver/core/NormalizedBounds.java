package com.jigsaw.solver.core;

public record NormalizedBounds(double x, double y, double width, double height) {
    public NormalizedBounds {
        if (!Double.isFinite(x) || !Double.isFinite(y)
                || !Double.isFinite(width) || !Double.isFinite(height)
                || x < 0 || y < 0 || width <= 0 || height <= 0
                || x + width > 1 || y + height > 1) {
            throw new IllegalArgumentException("Bounds must be finite and fit inside the normalized image");
        }
    }
}
