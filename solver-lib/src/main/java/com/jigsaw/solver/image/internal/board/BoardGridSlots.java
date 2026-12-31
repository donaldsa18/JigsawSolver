package com.jigsaw.solver.image.internal.board;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.List;

public final class BoardGridSlots {
    private static final int MAXIMUM_DIMENSION = 2000;

    private BoardGridSlots() {
    }

    /** Full-grid renderer geometry for algorithms that assemble beyond the current board frontier. */
    public static List<BoardPieceTracer.BoundaryTrace> fullGrid(int width, int height, int columns, int rows) {
        List<BoardPieceTracer.BoundaryTrace> slots = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            int top = (int) Math.round((double) row * height / rows);
            int bottom = (int) Math.round((double) (row + 1) * height / rows);
            for (int column = 0; column < columns; column++) {
                int left = (int) Math.round((double) column * width / columns);
                int right = (int) Math.round((double) (column + 1) * width / columns);
                Point[] polygon = {new Point(left, top), new Point(right - 1, top),
                        new Point(right - 1, bottom - 1), new Point(left, bottom - 1)};
                slots.add(new BoardPieceTracer.BoundaryTrace(
                        polygon, new Rect(left, top, right - left, bottom - top), 1));
            }
        }
        return List.copyOf(slots);
    }

    public static List<BoardPieceTracer.BoundaryTrace> split(
            int width, int height, int columns, int rows, List<BoardPieceTracer.BoundaryTrace> gaps,
            Mat foreground) {
        if (foreground == null) {
            throw new IllegalArgumentException("Grid slots require the completed-puzzle mask.");
        }
        List<BoardPieceTracer.BoundaryTrace> slots = new ArrayList<>();
        try (GapMask gapMask = mask(width, height, gaps, foreground)) {
            Mat pixels = gapMask.pixels();
            Mat edgeBand = edgeBand(gapMask, foreground);
            Mat contourInput = new Mat();
            Mat hierarchy = new Mat();
            List<MatOfPoint> contours = new ArrayList<>();
            try {
                for (int row = 0; row < rows; row++) {
                    int top = (int) Math.round((double) row * pixels.rows() / rows);
                    int bottom = (int) Math.round((double) (row + 1) * pixels.rows() / rows);
                    for (int column = 0; column < columns; column++) {
                        int left = (int) Math.round((double) column * pixels.cols() / columns);
                        int right = (int) Math.round((double) (column + 1) * pixels.cols() / columns);
                        if (right <= left || bottom <= top) {
                            continue;
                        }
                        Rect cellBounds = new Rect(left, top, right - left, bottom - top);
                        Mat cell = pixels.submat(cellBounds);
                        Mat cellEdges = edgeBand.submat(cellBounds);
                        try {
                            if (Core.countNonZero(cellEdges) == 0) {
                                continue;
                            }
                            cell.copyTo(contourInput);
                            Imgproc.findContours(contourInput, contours, hierarchy,
                                    Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                            MatOfPoint largest = null;
                            double largestArea = 0;
                            for (MatOfPoint contour : contours) {
                                double area = Imgproc.contourArea(contour);
                                if (area > largestArea) {
                                    largest = contour;
                                    largestArea = area;
                                }
                            }
                            if (largest == null || largestArea < cell.total() * 0.45) {
                                continue;
                            }
                            Point[] points = largest.toArray();
                            if (points.length < 3) {
                                continue;
                            }
                            for (Point point : points) {
                                point.x = Math.min(width - 1, (point.x + left) / gapMask.scaleX());
                                point.y = Math.min(height - 1, (point.y + top) / gapMask.scaleY());
                            }
                            MatOfPoint boardContour = new MatOfPoint(points);
                            try {
                                slots.add(new BoardPieceTracer.BoundaryTrace(
                                        points, Imgproc.boundingRect(boardContour),
                                        Math.min(1, largestArea / cell.total())));
                            } finally {
                                boardContour.release();
                            }
                        } finally {
                            cell.release();
                            cellEdges.release();
                            contours.forEach(MatOfPoint::release);
                            contours.clear();
                        }
                    }
                }
            } finally {
                edgeBand.release();
                contourInput.release();
                hierarchy.release();
                contours.forEach(MatOfPoint::release);
            }
        }
        return List.copyOf(slots);
    }

    public static Mat edgeBand(GapMask gapMask, Mat foreground) {
        if (foreground == null || foreground.channels() != 1
                || Math.abs(foreground.cols() * gapMask.scaleX() - gapMask.pixels().cols()) > 0.5
                || Math.abs(foreground.rows() * gapMask.scaleY() - gapMask.pixels().rows()) > 0.5) {
            throw new IllegalArgumentException("A matching completed-puzzle mask is required.");
        }
        Mat resized = new Mat();
        Mat occupied = new Mat();
        Mat edges = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new org.opencv.core.Size(3, 3));
        try {
            Imgproc.resize(foreground, resized, gapMask.pixels().size(), 0, 0, Imgproc.INTER_NEAREST);
            Imgproc.threshold(resized, occupied, 127, 1, Imgproc.THRESH_BINARY);
            Imgproc.dilate(occupied, edges, kernel);
            Core.bitwise_and(edges, gapMask.pixels(), edges);
            return edges;
        } catch (RuntimeException | Error exception) {
            edges.release();
            throw exception;
        } finally {
            resized.release();
            occupied.release();
            kernel.release();
        }
    }

    public static GapMask mask(int width, int height, List<BoardPieceTracer.BoundaryTrace> gaps, Mat foreground) {
        if (foreground != null && (foreground.rows() != height || foreground.cols() != width
                || foreground.channels() != 1)) {
            throw new IllegalArgumentException("Board foreground mask must match the board dimensions.");
        }
        double scale = Math.min(1, (double) MAXIMUM_DIMENSION / Math.max(width, height));
        int scaledWidth = Math.max(1, (int) Math.round(width * scale));
        int scaledHeight = Math.max(1, (int) Math.round(height * scale));
        double scaleX = (double) scaledWidth / width;
        double scaleY = (double) scaledHeight / height;
        Mat pixels = Mat.zeros(scaledHeight, scaledWidth, CvType.CV_8UC1);
        try {
            for (BoardPieceTracer.BoundaryTrace gap : gaps) {
                Point[] points = gap.polygon();
                for (Point point : points) {
                    point.x *= scaleX;
                    point.y *= scaleY;
                }
                MatOfPoint polygon = new MatOfPoint(points);
                try {
                    Imgproc.fillPoly(pixels, List.of(polygon), new Scalar(1));
                } finally {
                    polygon.release();
                }
            }
            if (foreground != null) {
                Mat resized = new Mat();
                Mat empty = new Mat();
                try {
                    Imgproc.resize(foreground, resized, pixels.size(), 0, 0, Imgproc.INTER_NEAREST);
                    Imgproc.threshold(resized, empty, 127, 1, Imgproc.THRESH_BINARY_INV);
                    Core.bitwise_and(pixels, empty, pixels);
                } finally {
                    resized.release();
                    empty.release();
                }
            }
            return new GapMask(pixels, scaleX, scaleY);
        } catch (RuntimeException | Error exception) {
            pixels.release();
            throw exception;
        }
    }

    public record GapMask(Mat pixels, double scaleX, double scaleY) implements AutoCloseable {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
                justification = "GapMask takes ownership of this native Mat and releases it on close.")
        public GapMask {
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP",
                justification = "GapMask owns this native Mat and releases it on close.")
        public Mat pixels() {
            return pixels;
        }

        @Override
        public void close() {
            pixels.release();
        }
    }
}
