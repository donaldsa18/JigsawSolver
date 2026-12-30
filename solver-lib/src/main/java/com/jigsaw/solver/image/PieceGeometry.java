package com.jigsaw.solver.image;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.List;

final class PieceGeometry {
    private static final double MAXIMUM_PIECE_SIZE_FACTOR = 1.25;

    private PieceGeometry() {
    }

    static double sourceScale(PieceCandidate candidate, int spriteArea) throws IOException {
        Rect bounds = candidate.pixelBounds();
        Point[] points = candidate.contour().toArray();
        for (Point point : points) {
            point.x -= bounds.x;
            point.y -= bounds.y;
        }
        MatOfPoint contour = new MatOfPoint(points);
        Mat mask = Mat.zeros(bounds.height, bounds.width, CvType.CV_8UC1);
        try {
            Imgproc.fillPoly(mask, List.of(contour), new Scalar(255));
            int area = Core.countNonZero(mask);
            if (area == 0) {
                throw new IOException("Cannot scale a piece with an empty source silhouette: "
                        + candidate.piece().id());
            }
            return Math.sqrt((double) area / spriteArea);
        } finally {
            contour.release();
            mask.release();
        }
    }

    static double destinationScale(
            int width, int height, double sourceFactor, double boardSize, double workspaceSize, double degrees) {
        double angle = Math.toRadians(degrees);
        double rotatedWidth = Math.abs(width * Math.cos(angle)) + Math.abs(height * Math.sin(angle));
        double rotatedHeight = Math.abs(width * Math.sin(angle)) + Math.abs(height * Math.cos(angle));
        return Math.min(boardSize / workspaceSize * sourceFactor,
                MAXIMUM_PIECE_SIZE_FACTOR * boardSize / Math.max(rotatedWidth, rotatedHeight));
    }
}
