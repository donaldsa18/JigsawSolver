package com.jigsaw.solver.image.internal.solve.zolver;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Extracts four contour edges and their interior colors from a transparent piece image. */
final class ZolverPieceExtractor {
    private static final int SAMPLES = 32;

    record Extracted(ZolverAssembly.Piece piece, double firstEdgeAngle, double centerX, double centerY) {
    }

    private ZolverPieceExtractor() {
    }

    static Extracted extract(String id, Mat image, boolean artworkAvailable) throws IOException {
        if (image == null || image.empty() || image.channels() != 4) {
            throw new IOException("Zolver requires a transparent piece image: " + id);
        }
        Mat alpha = new Mat();
        Mat hierarchy = new Mat();
        Mat bgr = new Mat();
        Mat lab = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Core.extractChannel(image, alpha, 3);
            Imgproc.threshold(alpha, alpha, 127, 255, Imgproc.THRESH_BINARY);
            if (artworkAvailable) {
                Imgproc.cvtColor(image, bgr, Imgproc.COLOR_BGRA2BGR);
                Imgproc.cvtColor(bgr, lab, Imgproc.COLOR_BGR2Lab);
            }
            Imgproc.findContours(alpha, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE);
            MatOfPoint largest = contours.stream().max(Comparator.comparingDouble(Imgproc::contourArea))
                    .orElseThrow(() -> new IOException("Piece has no visible outline: " + id));
            Point[] contour = largest.toArray();
            if (contour.length < 48 || Imgproc.contourArea(largest) < 100) {
                throw new IOException("Piece outline is too small to identify its edges: " + id);
            }
            if (signedArea(contour) < 0) {
                for (int i = 0; i < contour.length / 2; i++) {
                    Point point = contour[i];
                    contour[i] = contour[contour.length - 1 - i];
                    contour[contour.length - 1 - i] = point;
                }
            }
            int[] corners = corners(contour, id);
            List<ZolverAssembly.Edge> edges = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) {
                int start = corners[i];
                int end = corners[(i + 1) % 4];
                if (end <= start) {
                    end += contour.length;
                }
                Point from = contour[start];
                Point to = contour[end % contour.length];
                double dx = to.x - from.x;
                double dy = to.y - from.y;
                double length = Math.hypot(dx, dy);
                double[] shape = new double[SAMPLES];
                double[][] colors = artworkAvailable ? new double[SAMPLES][3] : null;
                double signed = 0;
                double largestDeviation = 0;
                for (int sample = 0; sample < SAMPLES; sample++) {
                    int index = start + (int) Math.round((double) (end - start) * sample / (SAMPLES - 1));
                    Point point = contour[index % contour.length];
                    double offset = (dx * (point.y - from.y) - dy * (point.x - from.x)) / (length * length);
                    shape[sample] = offset;
                    signed += offset;
                    largestDeviation = Math.max(largestDeviation, Math.abs(offset));
                    if (colors != null) {
                        colors[sample] = medianColor(lab, alpha, point);
                    }
                }
                ZolverAssembly.EdgeType type = largestDeviation < 0.045
                        ? ZolverAssembly.EdgeType.FLAT
                        : signed < 0 ? ZolverAssembly.EdgeType.TAB : ZolverAssembly.EdgeType.BLANK;
                edges.add(new ZolverAssembly.Edge(type, length, shape, colors));
            }
            Point a = contour[corners[0]];
            Point b = contour[corners[1]];
            double centerX = 0;
            double centerY = 0;
            for (int corner : corners) {
                centerX += contour[corner].x / 4;
                centerY += contour[corner].y / 4;
            }
            return new Extracted(new ZolverAssembly.Piece(id, edges),
                    Math.toDegrees(Math.atan2(b.y - a.y, b.x - a.x)), centerX, centerY);
        } finally {
            alpha.release();
            hierarchy.release();
            bgr.release();
            lab.release();
            contours.forEach(MatOfPoint::release);
        }
    }

    private static double signedArea(Point[] contour) {
        double area = 0;
        for (int i = 0; i < contour.length; i++) {
            Point a = contour[i];
            Point b = contour[(i + 1) % contour.length];
            area += a.x * b.y - b.x * a.y;
        }
        return area;
    }

    private static int[] corners(Point[] points, String id) throws IOException {
        int n = points.length;
        int radius = Math.max(4, n / 60);
        List<Integer> candidates = new ArrayList<>();
        double[] turns = new double[n];
        for (int i = 0; i < n; i++) {
            Point a = points[Math.floorMod(i - radius, n)];
            Point b = points[i];
            Point c = points[(i + radius) % n];
            double x1 = b.x - a.x;
            double y1 = b.y - a.y;
            double x2 = c.x - b.x;
            double y2 = c.y - b.y;
            turns[i] = Math.atan2(x1 * y2 - y1 * x2, x1 * x2 + y1 * y2);
        }
        for (int i = 0; i < n; i++) {
            if (turns[i] <= 0.15) {
                continue;
            }
            boolean peak = true;
            for (int j = 1; j <= radius; j++) {
                if (turns[Math.floorMod(i - j, n)] > turns[i]
                        || turns[(i + j) % n] > turns[i]) {
                    peak = false;
                    break;
                }
            }
            if (peak) {
                candidates.add(i);
            }
        }
        candidates.sort(Comparator.comparingDouble((Integer i) -> turns[i]).reversed());
        if (candidates.size() > 32) {
            candidates = new ArrayList<>(candidates.subList(0, 32));
        }
        candidates.sort(Integer::compareTo);
        int[] best = null;
        double bestScore = Double.POSITIVE_INFINITY;
        for (int a = 0; a < candidates.size(); a++) {
            for (int b = a + 1; b < candidates.size(); b++) {
                for (int c = b + 1; c < candidates.size(); c++) {
                    for (int d = c + 1; d < candidates.size(); d++) {
                        int[] selected = {candidates.get(a), candidates.get(b),
                                candidates.get(c), candidates.get(d)};
                        double score = cornerScore(points, selected);
                        if (score < bestScore) {
                            bestScore = score;
                            best = selected;
                        }
                    }
                }
            }
        }
        if (best == null || !Double.isFinite(bestScore)) {
            throw new IOException("Could not identify four piece corners: " + id);
        }
        return best;
    }

    private static double cornerScore(Point[] points, int[] corners) {
        double[] lengths = new double[4];
        double mean = 0;
        for (int i = 0; i < 4; i++) {
            int start = corners[i];
            int end = corners[(i + 1) % 4];
            if (end <= start) {
                end += points.length;
            }
            if (end - start < points.length / 10 || end - start > points.length * 4 / 10) {
                return Double.POSITIVE_INFINITY;
            }
            Point a = points[start];
            Point b = points[end % points.length];
            lengths[i] = Math.hypot(b.x - a.x, b.y - a.y);
            mean += lengths[i] / 4;
        }
        if (mean < 5) {
            return Double.POSITIVE_INFINITY;
        }
        double score = 0;
        for (int i = 0; i < 4; i++) {
            int start = corners[i];
            int end = corners[(i + 1) % 4];
            if (end <= start) {
                end += points.length;
            }
            Point a = points[start];
            Point b = points[end % points.length];
            Point next = points[corners[(i + 2) % 4]];
            double dx = b.x - a.x;
            double dy = b.y - a.y;
            double ex = next.x - b.x;
            double ey = next.y - b.y;
            score += Math.abs(lengths[i] / mean - 1);
            score += Math.abs(dx * ex + dy * ey) / (lengths[i] * lengths[(i + 1) % 4]);
            for (int fraction : new int[] {1, 2, 6, 7}) {
                Point p = points[(start + (end - start) * fraction / 8) % points.length];
                score += Math.abs(dx * (p.y - a.y) - dy * (p.x - a.x)) / (lengths[i] * lengths[i]);
            }
        }
        return score;
    }

    private static double[] medianColor(Mat image, Mat alpha, Point point) throws IOException {
        // The median filter cannot exclude transparent pixels from its neighborhood.
        List<List<Double>> channels = List.of(new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        for (int y = Math.max(0, (int) point.y - 3); y <= Math.min(image.rows() - 1, (int) point.y + 3); y++) {
            for (int x = Math.max(0, (int) point.x - 3); x <= Math.min(image.cols() - 1, (int) point.x + 3); x++) {
                if (alpha.get(y, x)[0] >= 128) {
                    double[] pixel = image.get(y, x);
                    for (int channel = 0; channel < 3; channel++) {
                        channels.get(channel).add(pixel[channel]);
                    }
                }
            }
        }
        if (channels.get(0).isEmpty()) {
            throw new IOException("Piece edge has no opaque artwork pixels.");
        }
        double[] result = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            channels.get(channel).sort(Double::compare);
            result[channel] = channels.get(channel).get(channels.get(channel).size() / 2);
        }
        return result;
    }
}
