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
import java.util.ArrayList;
import java.util.Arrays;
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

    static Point[] silhouette(Mat mask) throws IOException {
        Mat copy = mask.clone();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.findContours(copy, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            Point[] points = contours.stream().flatMap(contour -> Arrays.stream(contour.toArray()))
                    .toArray(Point[]::new);
            if (points.length == 0) {
                throw new IOException("Cannot scale a piece with an empty silhouette.");
            }
            return points;
        } finally {
            contours.forEach(Mat::release);
            hierarchy.release();
            copy.release();
        }
    }

    static double destinationScale(
            Point[] silhouette, double sourceFactor, double boardSize, double workspaceSize,
            double degrees, boolean flipped) {
        double angle = Math.toRadians(degrees);
        double cosine = Math.cos(angle);
        double sine = Math.sin(angle);
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        for (Point point : silhouette) {
            double x = flipped ? -point.x : point.x;
            double rotatedX = x * cosine + point.y * sine;
            double rotatedY = -x * sine + point.y * cosine;
            minX = Math.min(minX, rotatedX);
            maxX = Math.max(maxX, rotatedX);
            minY = Math.min(minY, rotatedY);
            maxY = Math.max(maxY, rotatedY);
        }
        double rotatedWidth = maxX - minX + 1;
        double rotatedHeight = maxY - minY + 1;
        return Math.min(boardSize / workspaceSize * sourceFactor,
                MAXIMUM_PIECE_SIZE_FACTOR * boardSize / Math.max(rotatedWidth, rotatedHeight));
    }
}
