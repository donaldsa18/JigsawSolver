package com.jigsaw.solver.image.internal.geometry;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SolveRenderer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;

/** Shared piece scaling rules for placement and rendering. */
public final class PieceGeometrySupport {
    private static final double MAXIMUM_PIECE_SIZE_FACTOR = 1.25;

    private PieceGeometrySupport() {
    }

    public static double sourceScale(PieceCandidate candidate, int spriteArea) throws IOException {
        return sourceScale(candidate.piece().id(), candidate.pixelBounds(), candidate.contour().toArray(), spriteArea);
    }

    /** Scale a canonical silhouette to the source contour's pixel area. */
    public static double sourceScale(SolveRenderer.PieceGeometry piece, int spriteArea) throws IOException {
        if (piece == null || piece.workspaceBounds() == null || spriteArea <= 0) {
            throw new IllegalArgumentException("A piece, valid bounds and positive sprite area are required.");
        }
        if (piece.canonicalToWorkspace() != null) {
            return piece.canonicalToWorkspace().similarityScale();
        }
        SolveRenderer.Bounds bounds = piece.workspaceBounds();
        if (bounds.x() < 0 || bounds.y() < 0 || bounds.width() <= 0 || bounds.height() <= 0
                || (long) bounds.x() + bounds.width() > Integer.MAX_VALUE
                || (long) bounds.y() + bounds.height() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid workspace piece bounds.");
        }
        validateSilhouette(piece.workspaceContour(), 3);
        return sourceScale(piece.pieceId(), new Rect(bounds.x(), bounds.y(), bounds.width(), bounds.height()),
                piece.workspaceContour().stream().map(point -> new Point(point.x(), point.y())).toArray(Point[]::new),
                spriteArea);
    }

    private static double sourceScale(String pieceId, Rect bounds, Point[] points, int spriteArea) throws IOException {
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
                        + pieceId);
            }
            return Math.sqrt((double) area / spriteArea);
        } finally {
            contour.release();
            mask.release();
        }
    }

    public static Point[] silhouette(Mat mask) throws IOException {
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

    public static double destinationScale(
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

    /** Apply the same rotated-size cap used by placement fitting. */
    public static double destinationScale(
            List<SolveRenderer.Point> silhouette, double sourceFactor, double boardSize, double workspaceSize,
            double degrees, boolean flipped) {
        validateSilhouette(silhouette, 1);
        if (!Double.isFinite(sourceFactor) || sourceFactor <= 0
                || !Double.isFinite(boardSize) || boardSize <= 0
                || !Double.isFinite(workspaceSize) || workspaceSize <= 0 || !Double.isFinite(degrees)) {
            throw new IllegalArgumentException("Scale, piece sizes and rotation must be finite and valid.");
        }
        double result = destinationScale(silhouette.stream().map(point -> new Point(point.x(), point.y()))
                .toArray(Point[]::new), sourceFactor, boardSize, workspaceSize, degrees, flipped);
        if (!Double.isFinite(result) || result <= 0) {
            throw new IllegalArgumentException("Piece geometry cannot produce a finite positive scale.");
        }
        return result;
    }

    private static void validateSilhouette(List<SolveRenderer.Point> points, int minimumSize) {
        if (points == null || points.size() < minimumSize
                || points.stream().anyMatch(point -> point == null
                        || !Double.isFinite(point.x()) || !Double.isFinite(point.y()))) {
            throw new IllegalArgumentException("Piece silhouette must contain finite points.");
        }
    }
}
