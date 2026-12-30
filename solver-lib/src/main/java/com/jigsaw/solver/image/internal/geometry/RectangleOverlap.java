package com.jigsaw.solver.image.internal.geometry;

import org.opencv.core.Rect;

public final class RectangleOverlap {
    private RectangleOverlap() {
    }

    public static double intersectionOverUnion(Rect first, Rect second) {
        int left = Math.max(first.x, second.x);
        int top = Math.max(first.y, second.y);
        int right = Math.min(first.x + first.width, second.x + second.width);
        int bottom = Math.min(first.y + first.height, second.y + second.height);
        double intersection = (double) Math.max(0, right - left) * Math.max(0, bottom - top);
        double union = (double) first.width * first.height + (double) second.width * second.height - intersection;
        return union > 0 ? intersection / union : 0;
    }
}
