package com.jigsaw.solver.image.internal.annotation;

import java.util.List;

import com.jigsaw.solver.image.internal.model.AnnotationData.PixelBounds;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelPoint;

final class AnnotationPixelGeometry {
    private AnnotationPixelGeometry() {
    }

    static PixelBounds boundsOf(List<PixelPoint> points, int imageWidth, int imageHeight) {
        int minX = points.stream().mapToInt(PixelPoint::x).min().orElse(0);
        int minY = points.stream().mapToInt(PixelPoint::y).min().orElse(0);
        int maxX = points.stream().mapToInt(PixelPoint::x).max().orElse(minX);
        int maxY = points.stream().mapToInt(PixelPoint::y).max().orElse(minY);
        minX = Math.max(0, Math.min(imageWidth - 1, minX));
        minY = Math.max(0, Math.min(imageHeight - 1, minY));
        maxX = Math.max(minX, Math.min(imageWidth - 1, maxX));
        maxY = Math.max(minY, Math.min(imageHeight - 1, maxY));
        return new PixelBounds(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }
}
