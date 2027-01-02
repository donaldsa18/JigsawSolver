package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.geometry.PolygonContainment;

/**
 * Finds loose pieces lying on the exposed table inside an unfinished puzzle. The table colour is sampled just
 * outside the board; islands that differ from it and touch neither the board edge nor the assembled puzzle are
 * loose pieces. Piece size is measured from the similar islands around the board, which lie on the same plane.
 *
 * <p>Pieces whose artwork matches the table colour, pieces touching or very close to the assembled puzzle,
 * and placed pieces disconnected from the border by wider gaps defeat this heuristic.
 */
public final class BoardTableColorPieceDetector {
    private static final double RING_MARGIN = 0.25;
    private static final double MIN_THRESHOLD = 15;
    private static final double RING_PERCENTILE = 0.8;
    private static final int MIN_MEASURED_PIECES = 3;
    private static final int MAX_DIMENSION = PerspectiveCropper.MAXIMUM_RECTIFIED_DIMENSION;

    private BoardTableColorPieceDetector() {
    }

    /**
     * Returns photo-space outlines owned by the caller, or empty when too few pieces around the board are visible
     * to measure a piece. The excluded reference polygon, if any, is neither sampled nor searched.
     */
    public static Optional<List<MatOfPoint>> detect(Mat photo, Point[] board, Point[] region, Point[] reference) {
        if (photo == null || photo.empty() || photo.type() != CvType.CV_8UC3) {
            throw new IllegalArgumentException("Board detection requires an 8-bit BGR photo.");
        }
        if (board == null || board.length != 4 || region == null || region.length < 3
                || (reference != null && reference.length < 3)) {
            throw new IllegalArgumentException("Board requires four corners and loose-piece region at least three.");
        }
        try (Workspace workspace = new Workspace(photo, board, region, reference)) {
            Double pieceArea = workspace.measurePiece();
            return pieceArea == null ? Optional.empty() : Optional.of(workspace.findBoardPieces(pieceArea));
        }
    }

    /** The rectified board and its surroundings, with the table-colour foreground mask. */
    private static final class Workspace implements AutoCloseable {
        private final Rect board;
        private final Mat allowed;
        private final Mat foreground = new Mat();
        private final Mat toPhoto = new Mat();
        private final Point[] region;

        Workspace(Mat photo, Point[] boardCorners, Point[] regionCorners, Point[] reference) {
            this.region = regionCorners;
            int width = PerspectiveCropper.rectifiedWidth(boardCorners);
            int height = PerspectiveCropper.rectifiedHeight(boardCorners);
            MatOfPoint2f source = new MatOfPoint2f(boardCorners);
            MatOfPoint2f target = new MatOfPoint2f(new Point(0, 0), new Point(width, 0),
                    new Point(width, height), new Point(0, height));
            Mat toBoard = Imgproc.getPerspectiveTransform(source, target);
            source.release();
            target.release();
            Point[] region = map(regionCorners, toBoard);
            double left = 0;
            double top = 0;
            double right = width;
            double bottom = height;
            for (Point point : region) {
                left = Math.min(left, point.x);
                top = Math.min(top, point.y);
                right = Math.max(right, point.x);
                bottom = Math.max(bottom, point.y);
            }
            double scale = Math.min(1, MAX_DIMENSION / Math.max(right - left, bottom - top));
            Mat shift = Mat.eye(3, 3, CvType.CV_64F);
            shift.put(0, 0, scale, 0, -left * scale, 0, scale, -top * scale);
            Mat transform = new Mat();
            Core.gemm(shift, toBoard, 1, new Mat(), 0, transform);
            shift.release();
            toBoard.release();
            board = new Rect((int) Math.round(-left * scale), (int) Math.round(-top * scale),
                    Math.max(1, (int) Math.round(width * scale)), Math.max(1, (int) Math.round(height * scale)));
            Size size = new Size(Math.ceil((right - left) * scale), Math.ceil((bottom - top) * scale));

            allowed = Mat.zeros(size, CvType.CV_8UC1);
            fill(allowed, map(regionCorners, transform), 255);
            Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(5, 5));
            Imgproc.erode(allowed, allowed, kernel);
            kernel.release();
            if (reference != null) {
                fill(allowed, map(reference, transform), 0);
            }
            Mat image = new Mat();
            Imgproc.warpPerspective(photo, image, transform, size);
            Core.invert(transform, toPhoto);
            transform.release();
            Imgproc.medianBlur(image, image, 5);
            Imgproc.cvtColor(image, image, Imgproc.COLOR_BGR2Lab);
            segment(image);
            image.release();
        }

        private void segment(Mat lab) {
            int columns = lab.cols();
            int pixels = columns * lab.rows();
            byte[] colors = new byte[pixels * 3];
            lab.get(0, 0, colors);
            byte[] valid = new byte[pixels];
            allowed.get(0, 0, valid);
            int marginX = (int) Math.round(board.width * RING_MARGIN);
            int marginY = (int) Math.round(board.height * RING_MARGIN);
            Rect outer = new Rect(board.x - marginX, board.y - marginY,
                    board.width + 2 * marginX, board.height + 2 * marginY);
            boolean[] ring = new boolean[pixels];
            int[][] histogram = new int[3][256];
            int samples = 0;
            Point point = new Point();
            for (int i = 0; i < pixels; i++) {
                point.x = i % columns;
                int row = i / columns;
                point.y = row;
                if (valid[i] != 0 && outer.contains(point) && !board.contains(point)) {
                    ring[i] = true;
                    samples++;
                    for (int channel = 0; channel < 3; channel++) {
                        histogram[channel][colors[i * 3 + channel] & 255]++;
                    }
                }
            }
            int[] table = new int[3];
            for (int channel = 0; channel < 3; channel++) {
                table[channel] = percentile(histogram[channel], samples, 0.5);
            }
            int[] distances = new int[pixels];
            int[] ringDistances = new int[442];
            for (int i = 0; i < pixels; i++) {
                int squared = 0;
                for (int channel = 0; channel < 3; channel++) {
                    int delta = (colors[i * 3 + channel] & 255) - table[channel];
                    squared += delta * delta;
                }
                distances[i] = (int) Math.round(Math.sqrt(squared));
                if (ring[i]) {
                    ringDistances[distances[i]]++;
                }
            }
            double threshold = Math.max(MIN_THRESHOLD, percentile(ringDistances, samples, RING_PERCENTILE));
            byte[] mask = new byte[pixels];
            for (int i = 0; i < pixels; i++) {
                mask[i] = (byte) (distances[i] > threshold ? 255 : 0);
            }
            foreground.create(lab.rows(), columns, CvType.CV_8UC1);
            foreground.put(0, 0, mask);
        }

        /** Median area of compact islands around the board, or null if there are too few to trust. */
        Double measurePiece() {
            double boardArea = board.area();
            Mat outside = new Mat();
            Core.bitwise_and(foreground, allowed, outside);
            Imgproc.rectangle(outside, new Point(board.x - 4, board.y - 4),
                    new Point(board.x + board.width + 3, board.y + board.height + 3), new Scalar(0), Imgproc.FILLED);
            smooth(outside, Imgproc.MORPH_OPEN, kernelSize(Math.sqrt(boardArea) / 150));
            List<MatOfPoint> contours = externalContours(outside);
            outside.release();
            try {
                List<Double> areas = new ArrayList<>();
                for (MatOfPoint contour : contours) {
                    double area = Imgproc.contourArea(contour);
                    if (area >= boardArea / 4000 && area <= boardArea / 8 && compact(contour, area, 0.65, 2)) {
                        areas.add(area);
                    }
                }
                areas.sort(null);
                if (areas.size() < MIN_MEASURED_PIECES) {
                    return null;
                }
                double typical = areaWeightedMedian(areas);
                List<Double> pieces = areas.stream().filter(area -> area >= typical * 0.5).toList();
                if (pieces.size() < MIN_MEASURED_PIECES) {
                    return null;
                }
                int middle = pieces.size() / 2;
                return pieces.size() % 2 == 1 ? pieces.get(middle) : (pieces.get(middle - 1) + pieces.get(middle)) / 2;
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        }

        List<MatOfPoint> findBoardPieces(double pieceArea) {
            double side = Math.sqrt(pieceArea);
            Mat boardMask = new Mat();
            Rect inside = intersect(board, new Rect(0, 0, foreground.cols(), foreground.rows()));
            Mat view = foreground.submat(inside);
            view.copyTo(boardMask);
            view.release();
            int kernel = kernelSize(side / 20);
            int seamKernel = kernelSize(side / 10);
            Mat connectivity = boardMask.clone();
            smooth(connectivity, Imgproc.MORPH_CLOSE, seamKernel);
            smooth(connectivity, Imgproc.MORPH_OPEN, kernel);
            smooth(connectivity, Imgproc.MORPH_CLOSE, kernel);
            Mat labels = new Mat();
            Mat stats = new Mat();
            Mat centroids = new Mat();
            Imgproc.connectedComponentsWithStats(connectivity, labels, stats, centroids);
            connectivity.release();
            centroids.release();
            smooth(boardMask, Imgproc.MORPH_OPEN, kernel);
            smooth(boardMask, Imgproc.MORPH_CLOSE, kernel);
            List<MatOfPoint> contours = outerContoursOfAllIslands(boardMask);
            int edge = (int) Math.max(2, side * 0.05);
            List<MatOfPoint> result = new ArrayList<>();
            try {
                for (MatOfPoint contour : contours) {
                    Rect bounds = Imgproc.boundingRect(contour);
                    double area = Imgproc.contourArea(contour);
                    if (bounds.x <= edge || bounds.y <= edge || bounds.x + bounds.width >= boardMask.cols() - edge
                            || bounds.y + bounds.height >= boardMask.rows() - edge
                            || area < pieceArea * 0.55 || area > pieceArea * 1.6
                            || !compact(contour, area, 0.6, 2 * side / Math.sqrt(area))
                            || connectedAcrossSeam(boardMask, labels, stats, contour, bounds,
                                    inside, pieceArea, side, seamKernel)) {
                        continue;
                    }
                    Point[] points = contour.toArray();
                    for (Point point : points) {
                        point.x += inside.x;
                        point.y += inside.y;
                    }
                    Point[] mapped = map(points, toPhoto);
                    for (Point point : mapped) {
                        point.x = Math.round(point.x);
                        point.y = Math.round(point.y);
                    }
                    MatOfPoint candidate = new MatOfPoint(mapped);
                    if (PolygonContainment.contains(region, candidate)) {
                        result.add(candidate);
                    } else {
                        candidate.release();
                    }
                }
                return result;
            } finally {
                contours.forEach(MatOfPoint::release);
                boardMask.release();
                labels.release();
                stats.release();
            }
        }

        private boolean connectedAcrossSeam(Mat boardMask, Mat labels, Mat stats, MatOfPoint contour, Rect bounds,
                Rect inside, double pieceArea, double side, int seamKernel) {
            int left = Math.max(0, bounds.x - seamKernel);
            int top = Math.max(0, bounds.y - seamKernel);
            int right = Math.min(boardMask.cols(), bounds.x + bounds.width + seamKernel);
            int bottom = Math.min(boardMask.rows(), bounds.y + bounds.height + seamKernel);
            Rect region = new Rect(left, top, right - left, bottom - top);
            Point[] points = contour.toArray();
            for (Point point : points) {
                point.x -= left;
                point.y -= top;
            }
            MatOfPoint local = new MatOfPoint(points);
            Mat own = Mat.zeros(region.height, region.width, CvType.CV_8UC1);
            Mat labelView = labels.submat(region);
            Mat maskedLabels = new Mat();
            Mat boardView = boardMask.submat(region);
            Mat other = boardView.clone();
            boardView.release();
            Mat border = Mat.zeros(region.height, region.width, CvType.CV_8UC1);
            Mat near = new Mat();
            Mat proximityKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE,
                    new Size(2 * seamKernel + 1, 2 * seamKernel + 1));
            try {
                Imgproc.drawContours(own, List.of(local), 0, new Scalar(255), Imgproc.FILLED);
                labelView.copyTo(maskedLabels, own);
                int[] values = new int[region.width * region.height];
                maskedLabels.get(0, 0, values);
                Map<Integer, Integer> counts = new HashMap<>();
                for (int value : values) {
                    if (value > 0) {
                        counts.merge(value, 1, Integer::sum);
                    }
                }
                int label = counts.entrySet().stream().max(Map.Entry.comparingByValue())
                        .map(Map.Entry::getKey).orElse(0);
                if (label == 0 || stats.get(label, Imgproc.CC_STAT_AREA)[0] <= pieceArea * 1.6
                        || !touchesBoardEdge(stats, label, inside)) {
                    return false;
                }
                other.setTo(new Scalar(0), own);
                Imgproc.dilate(other, near, proximityKernel);
                Imgproc.drawContours(border, List.of(local), 0, new Scalar(255), 1);
                Core.bitwise_and(near, border, near);
                // A corner contact is not enough: require nearby perimeter totaling half a piece side.
                return Core.countNonZero(near) >= side * 0.5;
            } finally {
                local.release();
                own.release();
                labelView.release();
                maskedLabels.release();
                other.release();
                border.release();
                near.release();
                proximityKernel.release();
            }
        }

        private boolean touchesBoardEdge(Mat stats, int label, Rect inside) {
            int left = (int) stats.get(label, Imgproc.CC_STAT_LEFT)[0];
            int top = (int) stats.get(label, Imgproc.CC_STAT_TOP)[0];
            int right = left + (int) stats.get(label, Imgproc.CC_STAT_WIDTH)[0];
            int bottom = top + (int) stats.get(label, Imgproc.CC_STAT_HEIGHT)[0];
            // A clipped image edge is not evidence that the component reaches the board frame.
            return (inside.x == board.x && left == 0)
                    || (inside.y == board.y && top == 0)
                    || (inside.x + inside.width == board.x + board.width && right == inside.width)
                    || (inside.y + inside.height == board.y + board.height && bottom == inside.height);
        }

        @Override
        public void close() {
            allowed.release();
            foreground.release();
            toPhoto.release();
        }
    }

    /**
     * The area at which half of the total island area is reached. Unlike a count-based statistic, numerous table
     * specks barely move it. The areas must be sorted.
     */
    private static double areaWeightedMedian(List<Double> areas) {
        double half = areas.stream().mapToDouble(Double::doubleValue).sum() / 2;
        double covered = 0;
        for (double area : areas) {
            covered += area;
            if (covered >= half) {
                return area;
            }
        }
        return 0;
    }

    /** Outer contours of every island, including those enclosed by the assembled frame. */
    private static List<MatOfPoint> outerContoursOfAllIslands(Mat mask) {
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_SIMPLE);
        List<MatOfPoint> outer = new ArrayList<>();
        for (int i = 0; i < contours.size(); i++) {
            if (hierarchy.get(0, i)[3] < 0) {
                outer.add(contours.get(i));
            } else {
                contours.get(i).release();
            }
        }
        hierarchy.release();
        return outer;
    }

    private static List<MatOfPoint> externalContours(Mat mask) {
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
        hierarchy.release();
        return contours;
    }

    /** Whether the outline is solid and its longest side is at most maxElongation times the area's square root. */
    private static boolean compact(MatOfPoint contour, double area, double minSolidity, double maxElongation) {
        MatOfInt hullIndices = new MatOfInt();
        Imgproc.convexHull(contour, hullIndices);
        Point[] points = contour.toArray();
        int[] indices = hullIndices.toArray();
        hullIndices.release();
        Point[] hullPoints = new Point[indices.length];
        for (int i = 0; i < indices.length; i++) {
            hullPoints[i] = points[indices[i]];
        }
        MatOfPoint hull = new MatOfPoint(hullPoints);
        MatOfPoint2f points2f = new MatOfPoint2f(points);
        Size box = Imgproc.minAreaRect(points2f).size;
        double solidity = area / Math.max(1, Imgproc.contourArea(hull));
        hull.release();
        points2f.release();
        return solidity >= minSolidity && Math.max(box.width, box.height) <= maxElongation * Math.sqrt(area);
    }

    private static int percentile(int[] histogram, int total, double fraction) {
        long count = 0;
        for (int value = 0; value < histogram.length; value++) {
            count += histogram[value];
            if (count > total * fraction) {
                return value;
            }
        }
        return histogram.length - 1;
    }

    private static int kernelSize(double size) {
        return Math.max(3, (int) size | 1);
    }

    private static void smooth(Mat mask, int operation, int size) {
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(size, size));
        Imgproc.morphologyEx(mask, mask, operation, kernel);
        kernel.release();
    }

    private static Rect intersect(Rect a, Rect b) {
        int x = Math.max(a.x, b.x);
        int y = Math.max(a.y, b.y);
        return new Rect(x, y, Math.min(a.x + a.width, b.x + b.width) - x,
                Math.min(a.y + a.height, b.y + b.height) - y);
    }

    private static Point[] map(Point[] points, Mat transform) {
        MatOfPoint2f source = new MatOfPoint2f(points);
        MatOfPoint2f target = new MatOfPoint2f();
        Core.perspectiveTransform(source, target, transform);
        Point[] mapped = target.toArray();
        source.release();
        target.release();
        return mapped;
    }

    private static void fill(Mat mask, Point[] polygon, int value) {
        MatOfPoint points = new MatOfPoint(polygon);
        Imgproc.fillPoly(mask, List.of(points), new Scalar(value));
        points.release();
    }
}
