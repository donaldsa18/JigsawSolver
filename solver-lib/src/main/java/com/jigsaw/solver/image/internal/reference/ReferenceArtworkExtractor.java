package com.jigsaw.solver.image.internal.reference;

import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class ReferenceArtworkExtractor {
    private static final int MAX_CANDIDATES = 8;
    private static final double MAX_PROCESSING_DIMENSION = 1800;

    List<Candidate> extract(Mat source, Path outputDirectory) throws IOException {
        double scale = Math.min(1, MAX_PROCESSING_DIMENSION / Math.max(source.cols(), source.rows()));
        Mat working = new Mat();
        Imgproc.resize(source, working, new Size(source.cols() * scale, source.rows() * scale));

        Mat gray = new Mat();
        Mat edges = new Mat();
        Mat closedEdges = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(5, 5));
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        try {
            Imgproc.cvtColor(working, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.GaussianBlur(gray, gray, new Size(5, 5), 0);
            Imgproc.Canny(gray, edges, 50, 150);
            Imgproc.morphologyEx(edges, closedEdges, Imgproc.MORPH_CLOSE, kernel);
            Imgproc.findContours(closedEdges, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE);

            List<Quad> quads = findCandidates(contours, source.cols(), source.rows(), scale);
            List<Candidate> candidates = new ArrayList<>();
            for (int index = 0; index < Math.min(MAX_CANDIDATES, quads.size()); index++) {
                Quad quad = quads.get(index);
                Mat rectified = rectify(source, quad.points());
                String filename = String.format("reference-candidate-%02d.jpg", index + 1);
                try {
                    OpenCvImages.writeImage(outputDirectory.resolve(filename), rectified);
                } finally {
                    rectified.release();
                }
                candidates.add(new Candidate(filename, quad.confidence(), quad.area()));
            }

            Mat annotated = source.clone();
            try {
                for (int index = 0; index < candidates.size(); index++) {
                    Quad quad = quads.get(index);
                    for (int pointIndex = 0; pointIndex < quad.points().length; pointIndex++) {
                        Imgproc.line(annotated, quad.points()[pointIndex],
                                quad.points()[(pointIndex + 1) % quad.points().length],
                                new Scalar(0, 210, 0), 7);
                    }
                    Point labelPoint = quad.points()[0];
                    Imgproc.putText(annotated, Integer.toString(index + 1),
                            new Point(labelPoint.x + 10, labelPoint.y + 45),
                            Imgproc.FONT_HERSHEY_SIMPLEX, 1.5, new Scalar(0, 0, 255), 4);
                }
                OpenCvImages.writeImage(outputDirectory.resolve("reference-candidates.jpg"), annotated);
            } finally {
                annotated.release();
            }
            return List.copyOf(candidates);
        } finally {
            working.release();
            gray.release();
            edges.release();
            closedEdges.release();
            kernel.release();
            hierarchy.release();
            contours.forEach(Mat::release);
        }
    }

    private static List<Quad> findCandidates(
            List<MatOfPoint> contours,
            int originalWidth,
            int originalHeight,
            double scale) {
        double originalImageArea = (double) originalWidth * originalHeight;
        List<Quad> possible = new ArrayList<>();
        for (MatOfPoint contour : contours) {
            MatOfPoint2f contour2f = new MatOfPoint2f(contour.toArray());
            MatOfPoint2f approximation = new MatOfPoint2f();
            try {
                double perimeter = Imgproc.arcLength(contour2f, true);
                Imgproc.approxPolyDP(contour2f, approximation, perimeter * 0.02, true);
                Point[] polygon = approximation.toArray();
                if (polygon.length != 4) {
                    continue;
                }
                MatOfPoint polygonContour = new MatOfPoint(polygon);
                boolean convex;
                try {
                    convex = Imgproc.isContourConvex(polygonContour);
                } finally {
                    polygonContour.release();
                }
                if (!convex) {
                    continue;
                }

                double area = Math.abs(Imgproc.contourArea(approximation)) / (scale * scale);
                double areaFraction = area / originalImageArea;
                if (areaFraction < 0.003 || areaFraction > 0.22) {
                    continue;
                }

                Point[] points = orderPoints(polygon, scale);
                double width = Math.max(distance(points[0], points[1]), distance(points[3], points[2]));
                double height = Math.max(distance(points[0], points[3]), distance(points[1], points[2]));
                if (width < 100 || height < 100) {
                    continue;
                }
                double aspectBalance = Math.min(width, height) / Math.max(width, height);
                if (aspectBalance < 0.25) {
                    continue;
                }

                double rectangularity = Math.min(1, area / (width * height));
                double sizeScore = Math.max(0, 1 - Math.abs(Math.log(areaFraction / 0.08)) / 3.5);
                double confidence = clamp(0.55 * rectangularity + 0.3 * aspectBalance + 0.15 * sizeScore);
                possible.add(new Quad(points, confidence, area));
            } finally {
                contour2f.release();
                approximation.release();
            }
        }

        possible.sort(Comparator.comparingDouble(Quad::confidence).reversed()
                .thenComparing(Comparator.comparingDouble(Quad::area).reversed()));
        List<Quad> unique = new ArrayList<>();
        for (Quad candidate : possible) {
            if (unique.stream().noneMatch(existing -> intersectionOverUnion(candidate, existing) > 0.8)) {
                unique.add(candidate);
            }
        }
        return unique;
    }

    private static Point[] orderPoints(Point[] points, double scale) {
        Point[] ordered = new Point[4];
        Point topLeft = points[0];
        Point topRight = points[0];
        Point bottomRight = points[0];
        Point bottomLeft = points[0];
        for (Point point : points) {
            double sum = point.x + point.y;
            double difference = point.x - point.y;
            if (sum < topLeft.x + topLeft.y) {
                topLeft = point;
            }
            if (sum > bottomRight.x + bottomRight.y) {
                bottomRight = point;
            }
            if (difference > topRight.x - topRight.y) {
                topRight = point;
            }
            if (difference < bottomLeft.x - bottomLeft.y) {
                bottomLeft = point;
            }
        }
        ordered[0] = scale(topLeft, scale);
        ordered[1] = scale(topRight, scale);
        ordered[2] = scale(bottomRight, scale);
        ordered[3] = scale(bottomLeft, scale);
        return ordered;
    }

    private static Point scale(Point point, double factor) {
        return new Point(point.x / factor, point.y / factor);
    }

    private static Mat rectify(Mat source, Point[] corners) {
        double width = Math.max(distance(corners[0], corners[1]), distance(corners[3], corners[2]));
        double height = Math.max(distance(corners[0], corners[3]), distance(corners[1], corners[2]));
        Size outputSize = new Size(Math.max(64, width), Math.max(64, height));
        MatOfPoint2f inputPoints = new MatOfPoint2f(corners);
        MatOfPoint2f outputPoints = new MatOfPoint2f(
                new Point(0, 0),
                new Point(outputSize.width - 1, 0),
                new Point(outputSize.width - 1, outputSize.height - 1),
                new Point(0, outputSize.height - 1));
        Mat transform = Imgproc.getPerspectiveTransform(inputPoints, outputPoints);
        Mat rectified = new Mat();
        try {
            Imgproc.warpPerspective(source, rectified, transform, outputSize);
            return rectified;
        } finally {
            inputPoints.release();
            outputPoints.release();
            transform.release();
        }
    }

    private static double intersectionOverUnion(Quad first, Quad second) {
        double firstLeft = minX(first.points());
        double firstTop = minY(first.points());
        double firstRight = maxX(first.points());
        double firstBottom = maxY(first.points());
        double secondLeft = minX(second.points());
        double secondTop = minY(second.points());
        double secondRight = maxX(second.points());
        double secondBottom = maxY(second.points());
        double intersectionWidth = Math.max(0, Math.min(firstRight, secondRight) - Math.max(firstLeft, secondLeft));
        double intersectionHeight = Math.max(0, Math.min(firstBottom, secondBottom) - Math.max(firstTop, secondTop));
        double intersection = intersectionWidth * intersectionHeight;
        double union = (firstRight - firstLeft) * (firstBottom - firstTop)
                + (secondRight - secondLeft) * (secondBottom - secondTop) - intersection;
        return union > 0 ? intersection / union : 0;
    }

    private static double minX(Point[] points) {
        return java.util.Arrays.stream(points).mapToDouble(point -> point.x).min().orElseThrow();
    }

    private static double maxX(Point[] points) {
        return java.util.Arrays.stream(points).mapToDouble(point -> point.x).max().orElseThrow();
    }

    private static double minY(Point[] points) {
        return java.util.Arrays.stream(points).mapToDouble(point -> point.y).min().orElseThrow();
    }

    private static double maxY(Point[] points) {
        return java.util.Arrays.stream(points).mapToDouble(point -> point.y).max().orElseThrow();
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }

    record Candidate(String image, double confidence, double areaPixels) {
    }

    private record Quad(Point[] points, double confidence, double area) {
    }
}
