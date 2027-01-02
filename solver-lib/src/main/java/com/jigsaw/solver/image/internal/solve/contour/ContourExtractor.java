package com.jigsaw.solver.image.internal.solve.contour;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.TermCriteria;
import org.opencv.imgproc.Imgproc;

/** Scale-aware Harris corners, contour snapping and edge splitting adapted from piece.cpp. */
public final class ContourExtractor {
    /** Center is the mean of the four snapped corners in the input mask's pixels. */
    public record Extracted(List<ContourEdge> edges, double alignmentDegrees, double centerX, double centerY) {
        public Extracted {
            edges = List.copyOf(edges);
        }

        public Extracted(List<ContourEdge> edges, double alignmentDegrees) {
            this(edges, alignmentDegrees, Double.NaN, Double.NaN);
        }
    }

    private ContourExtractor() {
    }

    public static Extracted extract(String id, Mat alpha, boolean validatePiece) throws IOException {
        return extract(id, alpha, validatePiece, null);
    }

    public static Extracted extract(String id, Mat alpha, boolean validatePiece, Mat bgr) throws IOException {
        if (alpha == null || alpha.empty() || alpha.type() != CvType.CV_8UC1) {
            throw new IOException("PuzzleSolver requires a single-channel piece mask: " + id);
        }
        if (bgr != null && (bgr.type() != CvType.CV_8UC3 || bgr.rows() != alpha.rows() || bgr.cols() != alpha.cols())) {
            throw new IOException("Piece artwork dimensions do not match its mask: " + id);
        }
        Mat binary = new Mat();
        Mat lab = new Mat();
        Mat padded = new Mat();
        Mat hierarchy = new Mat();
        Mat emptyMask = new Mat();
        MatOfPoint corners = new MatOfPoint();
        MatOfPoint2f refined = new MatOfPoint2f();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.threshold(alpha, binary, 127, 255, Imgproc.THRESH_BINARY);
            if (bgr != null) {
                Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab);
            }
            int area = Core.countNonZero(binary);
            if (area < 100) {
                throw new IOException("PuzzleSolver piece mask is too small: " + id);
            }
            double pieceSize = Math.sqrt(area);
            int block = Math.max(3, Math.min(25, (int) Math.round(pieceSize / 16) | 1));
            int padding = block + 2;
            Core.copyMakeBorder(binary, padded, padding, padding, padding, padding,
                    Core.BORDER_CONSTANT, new Scalar(0));
            Imgproc.goodFeaturesToTrack(padded, corners, 100, 0.01,
                    pieceSize * 0.15, emptyMask, block, true, 0.04);
            refined.fromArray(cornerQuadrilateral(corners, id));
            Imgproc.cornerSubPix(padded, refined, new org.opencv.core.Size(block, block),
                    new org.opencv.core.Size(-1, -1),
                    new TermCriteria(TermCriteria.EPS + TermCriteria.MAX_ITER, 40, 0.001));
            Imgproc.findContours(padded, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE);
            if (contours.size() != 1) {
                throw new IOException("PuzzleSolver requires one connected contour per piece: " + id);
            }
            List<Point> contour = new ArrayList<>();
            Set<ContourEdge.Sample> seen = new HashSet<>();
            for (Point point : contours.get(0).toArray()) {
                if (seen.add(new ContourEdge.Sample(point.x, point.y))) {
                    contour.add(point);
                }

            }
            double areaSign = 0;
            for (int index = 0; index < contour.size(); index++) {
                Point first = contour.get(index);
                Point second = contour.get((index + 1) % contour.size());
                areaSign += first.x * second.y - second.x * first.y;
            }
            if (areaSign > 0) {
                java.util.Collections.reverse(contour);
            }
            List<Integer> indices = new ArrayList<>();
            for (Point corner : refined.toArray()) {
                int closest = -1;
                double best = Double.POSITIVE_INFINITY;
                for (int index = 0; index < contour.size(); index++) {
                    Point point = contour.get(index);
                    double distance = Math.hypot(point.x - corner.x, point.y - corner.y);
                    if (distance < best) {
                        closest = index;
                        best = distance;
                    }
                }
                if (indices.contains(closest)) {
                    throw new IOException("PuzzleSolver corners collapse onto the same contour point: " + id);
                }
                indices.add(closest);
            }
            int first = indices.stream()
                    .min(Comparator.comparingDouble(index -> contour.get(index).x + contour.get(index).y))
                    .orElseThrow();
            indices.sort(Comparator.comparingInt(index -> Math.floorMod(index - first, contour.size())));
            List<ContourEdge> edges = new ArrayList<>();
            for (int edge = 0; edge < 4; edge++) {
                int start = indices.get(edge);
                int end = indices.get((edge + 1) % 4);
                int count = Math.floorMod(end - start, contour.size());
                if (count < 2) {
                    throw new IOException("PuzzleSolver found a degenerate contour edge: " + id);
                }
                List<ContourEdge.Sample> points = new ArrayList<>();
                // Both snapped corners define the normalization chord; adjacent edges share the endpoint.
                for (int offset = 0; offset <= count; offset++) {
                    Point point = contour.get((start + offset) % contour.size());
                    points.add(new ContourEdge.Sample(point.x, point.y));
                }
                double[][] colors = bgr == null ? null : new double[32][3];
                if (colors != null) {
                    for (int sample = 0; sample < colors.length; sample++) {
                        Point p = contour.get((start + (int) Math.round((double) count * sample
                                / (colors.length - 1))) % contour.size());
                        colors[sample] = EdgeArtwork.sample(lab, binary,
                                new Point(p.x - padding, p.y - padding));
                    }
                }
                edges.add(new ContourEdge(points, colors));
            }
            long outer = edges.stream().filter(edge -> edge.type() == ContourEdge.Type.FLAT).count();
            if (validatePiece && outer > 2) {
                throw new IOException("PuzzleSolver found more than two outer edges for piece: " + id + "; " + edges);
            }
            Point topLeft = contour.get(indices.get(0));
            Point bottomLeft = contour.get(indices.get(1));
            double alignment = Math.toDegrees(Math.atan2(bottomLeft.y - topLeft.y, bottomLeft.x - topLeft.x)) - 90;
            double centerX = 0;
            double centerY = 0;
            for (int index : indices) {
                centerX += contour.get(index).x - padding;
                centerY += contour.get(index).y - padding;
            }
            return new Extracted(List.copyOf(edges), alignment, centerX / 4, centerY / 4);
        } finally {
            binary.release();
            lab.release();
            padded.release();
            hierarchy.release();
            emptyMask.release();
            corners.release();
            refined.release();
            contours.forEach(Mat::release);
        }
    }

    private static Point[] cornerQuadrilateral(MatOfPoint candidates, String id) throws IOException {
        MatOfInt indices = new MatOfInt();
        try {
            if (candidates.total() < 4) {
                throw new IOException("PuzzleSolver could not identify four Harris corners for piece: " + id);
            }
            Imgproc.convexHull(candidates, indices);
            Point[] points = candidates.toArray();
            int[] hull = indices.toArray();
            Point[] best = null;
            double bestArea = 0;
            // Each diagonal splits the maximum-area quadrilateral into two independently chosen triangles.
            for (int first = 0; first < hull.length - 3; first++) {
                for (int third = first + 2; third < hull.length - 1; third++) {
                    int second = -1;
                    int fourth = -1;
                    double firstArea = 0;
                    double secondArea = 0;
                    for (int index = first + 1; index < third; index++) {
                        double area = triangle(points[hull[first]], points[hull[index]], points[hull[third]]);
                        if (area > firstArea) {
                            firstArea = area;
                            second = index;
                        }
                    }
                    for (int index = third + 1; index < hull.length; index++) {
                        double area = triangle(points[hull[first]], points[hull[third]], points[hull[index]]);
                        if (area > secondArea) {
                            secondArea = area;
                            fourth = index;
                        }
                    }
                    if (second >= 0 && fourth >= 0 && firstArea + secondArea > bestArea) {
                        bestArea = firstArea + secondArea;
                        best = new Point[]{points[hull[first]], points[hull[second]],
                                points[hull[third]], points[hull[fourth]]};
                    }
                }
            }
            if (best == null) {
                throw new IOException("PuzzleSolver Harris corners do not form a quadrilateral: " + id);
            }
            return best;
        } finally {
            indices.release();
        }
    }

    private static double triangle(Point a, Point b, Point c) {
        return Math.abs((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x));
    }
}
