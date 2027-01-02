package com.jigsaw.solver.image.internal.geometry;

import java.awt.geom.Line2D;

import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.imgproc.Imgproc;

/** Tests complete contour edges against a possibly concave polygon. */
public final class PolygonContainment {
    private PolygonContainment() {
    }

    public static boolean contains(Point[] polygon, MatOfPoint contour) {
        MatOfPoint2f boundary = new MatOfPoint2f(polygon);
        try {
            Point[] points = contour.toArray();
            if (points.length < 3) {
                return false;
            }
            for (int i = 0; i < points.length; i++) {
                Point a = points[i];
                Point b = points[(i + 1) % points.length];
                if (Imgproc.pointPolygonTest(boundary, a, false) <= 0) {
                    return false;
                }
                for (int edge = 0; edge < polygon.length; edge++) {
                    Point c = polygon[edge];
                    Point d = polygon[(edge + 1) % polygon.length];
                    if (Line2D.linesIntersect(a.x, a.y, b.x, b.y, c.x, c.y, d.x, d.y)) {
                        return false;
                    }
                }
            }
            return true;
        } finally {
            boundary.release();
        }
    }
}
