package com.jigsaw.solver.image.internal.detection;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class PieceDetector {
    private static final int MINIMUM_BOUND_SIZE = 24;
    private static final int MAXIMUM_PIECES = 1500;

    List<PieceCandidate> detect(Mat photo) {
        return detect(photo, (Rect) null);
    }

    List<PieceCandidate> detect(Mat photo, Rect excludedRegion) {
        return detect(photo, excludedRegion, null, null);
    }

    List<PieceCandidate> detect(Mat photo, Point[] excludedPolygon) {
        return detect(photo, excludedPolygon, null);
    }

    List<PieceCandidate> detect(Mat photo, Point[] excludedPolygon, Point[] includedPolygon) {
        MatOfPoint excluded = excludedPolygon == null ? null : new MatOfPoint(excludedPolygon);
        MatOfPoint included = includedPolygon == null ? null : new MatOfPoint(includedPolygon);
        try {
            return detect(photo, null, excluded, included);
        } finally {
            if (excluded != null) {
                excluded.release();
            }
            if (included != null) {
                included.release();
            }
        }
    }

    private List<PieceCandidate> detect(
            Mat photo, Rect excludedRegion, MatOfPoint excludedPolygon, MatOfPoint includedPolygon) {
        Mat gray = new Mat();
        Mat blurred = new Mat();
        Mat edges = new Mat();
        Mat closedEdges = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(3, 3));
        Mat allowedMask = new Mat(photo.rows(), photo.cols(), org.opencv.core.CvType.CV_8UC1,
                new Scalar(255));
        Mat hierarchy = new Mat();
        MatOfPoint2f excludedPolygon2f = excludedPolygon == null
                ? null : new MatOfPoint2f(excludedPolygon.toArray());
        MatOfPoint2f includedPolygon2f = includedPolygon == null
                ? null : new MatOfPoint2f(includedPolygon.toArray());
        Point[] excludedPolygonPoints = excludedPolygon == null ? null : excludedPolygon.toArray();
        List<MatOfPoint> contours = new ArrayList<>();
        List<PieceCandidate> accepted = new ArrayList<>();
        try {
            if (includedPolygon != null) {
                allowedMask.setTo(new Scalar(0));
                Imgproc.fillPoly(allowedMask, List.of(includedPolygon), new Scalar(255));
            }
            if (excludedRegion != null) {
                Imgproc.rectangle(allowedMask, excludedRegion, new Scalar(0), Imgproc.FILLED);
            }
            if (excludedPolygon != null) {
                Imgproc.fillPoly(allowedMask, List.of(excludedPolygon), new Scalar(0));
            }
            Imgproc.erode(allowedMask, allowedMask, kernel);

            Imgproc.cvtColor(photo, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.GaussianBlur(gray, blurred, new Size(5, 5), 0);
            Imgproc.Canny(blurred, edges, 45, 130);
            Core.bitwise_and(edges, allowedMask, edges);
            Imgproc.morphologyEx(edges, closedEdges, Imgproc.MORPH_CLOSE, kernel);
            Imgproc.findContours(closedEdges, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);

            double imageArea = (double) photo.cols() * photo.rows();
            List<ContourCandidate> candidates = new ArrayList<>();
            for (MatOfPoint contour : contours) {
                Point[] contourPoints = contour.toArray();
                double area = Math.abs(Imgproc.contourArea(contour));
                Rect bounds = Imgproc.boundingRect(contour);
                if (bounds.width < MINIMUM_BOUND_SIZE || bounds.height < MINIMUM_BOUND_SIZE
                        || (excludedRegion != null && intersects(bounds, excludedRegion))
                        || (excludedPolygon2f != null
                        && intersects(bounds, contourPoints, excludedPolygonPoints, excludedPolygon2f))
                        || (includedPolygon2f != null && !isFullyWithin(contourPoints, includedPolygon2f))
                        || area < Math.max(800, imageArea * 0.00008)
                        || area > imageArea * 0.008) {
                    continue;
                }
                double aspect = (double) bounds.width / bounds.height;
                if (aspect < 0.45 || aspect > 2.2) {
                    continue;
                }
                double rectangularity = area / ((double) bounds.width * bounds.height);
                if (rectangularity < 0.18 || rectangularity > 0.98) {
                    continue;
                }

                MatOfPoint2f contour2f = new MatOfPoint2f(contourPoints);
                try {
                    double perimeter = Imgproc.arcLength(contour2f, true);
                    if (perimeter < MINIMUM_BOUND_SIZE * 2) {
                        continue;
                    }
                    double aspectScore = 1 - Math.min(1, Math.abs(Math.log(aspect)) / Math.log(2.2));
                    double shapeConfidence = Math.max(0, Math.min(1,
                            0.65 * (1 - rectangularity) + 0.35 * aspectScore));
                    candidates.add(new ContourCandidate(contour, bounds, shapeConfidence, contourPoints.length));
                } finally {
                    contour2f.release();
                }
            }

            candidates.sort(Comparator.comparingInt((ContourCandidate candidate) -> candidate.bounds().y)
                    .thenComparingInt(candidate -> candidate.bounds().x));
            List<ContourCandidate> unique = new ArrayList<>();
            for (ContourCandidate candidate : candidates) {
                boolean overlaps = unique.stream().anyMatch(existing ->
                        intersectionOverUnion(candidate.bounds(), existing.bounds()) > 0.6);
                if (!overlaps) {
                    unique.add(candidate);
                }
            }

            double medianWidth = medianDimension(unique, true);
            double medianHeight = medianDimension(unique, false);
            List<ContourCandidate> pieceSizedCandidates = unique.stream()
                    .filter(candidate -> hasTypicalPieceSize(candidate.bounds(), medianWidth, medianHeight))
                    .toList();
            for (int index = 0; index < Math.min(pieceSizedCandidates.size(), MAXIMUM_PIECES); index++) {
                ContourCandidate candidate = pieceSizedCandidates.get(index);
                Rect bounds = candidate.bounds();
                PuzzlePiece piece = new PuzzlePiece(
                        String.format("piece-%04d", index + 1),
                        new NormalizedBounds(
                                (double) bounds.x / photo.cols(),
                                (double) bounds.y / photo.rows(),
                                (double) bounds.width / photo.cols(),
                                (double) bounds.height / photo.rows()),
                        candidate.contourPointCount(),
                        candidate.shapeConfidence());
                accepted.add(new PieceCandidate(piece, candidate.contour(), bounds));
            }

            return accepted;
        } catch (RuntimeException | Error exception) {
            accepted.forEach(PieceCandidate::close);
            throw exception;
        } finally {
            gray.release();
            blurred.release();
            edges.release();
            closedEdges.release();
            kernel.release();
            hierarchy.release();
            allowedMask.release();
            if (excludedPolygon2f != null) {
                excludedPolygon2f.release();
            }
            if (includedPolygon2f != null) {
                includedPolygon2f.release();
            }
            for (MatOfPoint contour : contours) {
                if (accepted.stream().noneMatch(piece -> piece.contour() == contour)) {
                    contour.release();
                }
            }
        }
    }

    private static double intersectionOverUnion(Rect first, Rect second) {
        int left = Math.max(first.x, second.x);
        int top = Math.max(first.y, second.y);
        int right = Math.min(first.x + first.width, second.x + second.width);
        int bottom = Math.min(first.y + first.height, second.y + second.height);
        double intersection = (double) Math.max(0, right - left) * Math.max(0, bottom - top);
        double union = (double) first.width * first.height + (double) second.width * second.height - intersection;
        return union > 0 ? intersection / union : 0;
    }

    private static boolean intersects(Rect first, Rect second) {
        return first.x < second.x + second.width && first.x + first.width > second.x
                && first.y < second.y + second.height && first.y + first.height > second.y;
    }

    private static boolean intersects(
            Rect bounds, Point[] contourPoints, Point[] excludedPoints, MatOfPoint2f excludedPolygon2f) {
        for (Point point : contourPoints) {
            if (Imgproc.pointPolygonTest(excludedPolygon2f, point, false) >= 0) {
                return true;
            }
        }
        for (Point point : excludedPoints) {
            if (point.x >= bounds.x && point.x <= bounds.x + bounds.width
                    && point.y >= bounds.y && point.y <= bounds.y + bounds.height) {
                return true;
            }
        }
        return false;
    }

    private static boolean isFullyWithin(Point[] contourPoints, MatOfPoint2f includedPolygon) {
        for (Point point : contourPoints) {
            if (Imgproc.pointPolygonTest(includedPolygon, point, false) <= 0) {
                return false;
            }
        }
        return true;
    }

    private static double medianDimension(List<ContourCandidate> candidates, boolean width) {
        List<Integer> dimensions = candidates.stream()
                .map(candidate -> width ? candidate.bounds().width : candidate.bounds().height)
                .sorted()
                .toList();
        return dimensions.isEmpty() ? 0 : dimensions.get(dimensions.size() / 2);
    }

    private static boolean hasTypicalPieceSize(Rect bounds, double medianWidth, double medianHeight) {
        return medianWidth > 0 && medianHeight > 0
                && bounds.width >= medianWidth * 0.35 && bounds.width <= medianWidth * 3
                && bounds.height >= medianHeight * 0.35 && bounds.height <= medianHeight * 3;
    }

    private record ContourCandidate(
            MatOfPoint contour,
            Rect bounds,
            double shapeConfidence,
            int contourPointCount) {
    }
}
