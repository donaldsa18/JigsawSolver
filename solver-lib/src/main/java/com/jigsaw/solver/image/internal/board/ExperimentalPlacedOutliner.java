package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.model.AnnotationData.PixelPoint;

/** Experimental shared-edge candidates for review only; they are not solver inputs. */
public final class ExperimentalPlacedOutliner {
    private static final double[][] TAB = {
            {0, 0}, {.20, 0}, {.42, -.07}, {.40, .05}, {.38, .13}, {.33, .24}, {.50, .24},
            {.67, .24}, {.62, .13}, {.60, .05}, {.58, -.07}, {.80, 0}, {1, 0}
    };
    private static final double[][][] TEMPLATES = templates();

    private ExperimentalPlacedOutliner() {
    }

    public record Outline(int row, int column, List<PixelPoint> polygon) {
        public Outline {
            polygon = List.copyOf(polygon);
        }
    }

    public record Result(int columns, int rows, int incompleteCells, int uncertainCells,
            List<Outline> outlines, List<List<PixelPoint>> seams) {
        public Result {
            outlines = List.copyOf(outlines);
            seams = List.copyOf(seams.stream().map(List::copyOf).toList());
        }
    }

    public static Result trace(Mat board, Mat foreground, PlacedPieceOutliner.Result initial) {
        if (board == null || foreground == null || initial == null || board.empty() || board.channels() != 3
                || foreground.empty() || foreground.channels() != 1
                || board.rows() != foreground.rows() || board.cols() != foreground.cols()
                || board.depth() != CvType.CV_8U || foreground.depth() != CvType.CV_8U) {
            throw new IllegalArgumentException("Experimental tracing requires a color board and matching mask.");
        }
        int columns = initial.columns();
        int rows = initial.rows();
        if (columns == 0 && rows == 0) {
            return new Result(0, 0, 0, 0, List.of(), List.of());
        }
        if (columns <= 0 || rows <= 0 || columns > board.cols() || rows > board.rows()) {
            throw new IllegalArgumentException("Experimental tracing requires a valid inferred grid.");
        }
        return new Graph(board, foreground, initial).trace();
    }

    private static final class Graph {
        private final int width;
        private final int height;
        private final int columns;
        private final int rows;
        private final double pitch;
        private final byte[] mask;
        private final byte[] gray;
        private final byte[] lab;
        private final float[] seamDistance;
        private final float[] boundaryDistance;
        private final int[][] occupied;
        private final Point[][][] horizontal;
        private final Point[][][] vertical;

        Graph(Mat board, Mat foreground, PlacedPieceOutliner.Result initial) {
            width = board.cols();
            height = board.rows();
            columns = initial.columns();
            rows = initial.rows();
            pitch = Math.min((double) width / columns, (double) height / rows);
            mask = new byte[width * height];
            foreground.get(0, 0, mask);
            gray = new byte[width * height];
            lab = new byte[width * height * 3];
            Mat grayImage = new Mat();
            Mat labImage = new Mat();
            Mat seam = Mat.zeros(height, width, CvType.CV_8UC1);
            Mat binary = new Mat();
            Mat boundary = new Mat();
            Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3));
            try {
                Imgproc.cvtColor(board, grayImage, Imgproc.COLOR_BGR2GRAY);
                Imgproc.cvtColor(board, labImage, Imgproc.COLOR_BGR2Lab);
                grayImage.get(0, 0, gray);
                labImage.get(0, 0, lab);
                for (Point[] line : initial.seams()) {
                    for (int i = 1; i < line.length; i++) {
                        Imgproc.line(seam, line[i - 1], line[i], new Scalar(255), 1);
                    }
                }
                Imgproc.threshold(foreground, binary, 127, 255, Imgproc.THRESH_BINARY);
                Imgproc.morphologyEx(binary, boundary, Imgproc.MORPH_GRADIENT, kernel);
                seamDistance = distance(seam);
                boundaryDistance = distance(boundary);
            } finally {
                grayImage.release();
                labImage.release();
                seam.release();
                binary.release();
                boundary.release();
                kernel.release();
            }
            occupied = new int[rows][columns];
            horizontal = new Point[rows + 1][columns][];
            vertical = new Point[rows][columns + 1][];
        }

        private float[] distance(Mat observed) {
            float[] values = new float[width * height];
            if (Core.countNonZero(observed) == 0) {
                Arrays.fill(values, Math.max(width, height));
                return values;
            }
            Mat inverted = new Mat();
            Mat distances = new Mat();
            try {
                Core.bitwise_not(observed, inverted);
                Imgproc.distanceTransform(inverted, distances, Imgproc.DIST_L2, Imgproc.DIST_MASK_PRECISE);
                distances.get(0, 0, values);
                return values;
            } finally {
                inverted.release();
                distances.release();
            }
        }

        Result trace() {
            int uncertain = classify();
            buildEdges();
            List<Outline> outlines = new ArrayList<>();
            int incomplete = 0;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < columns; c++) {
                    if (occupied[r][c] != 1) {
                        continue;
                    }
                    Point[][] edges = {horizontal[r][c], vertical[r][c + 1], horizontal[r + 1][c], vertical[r][c]};
                    if (Arrays.stream(edges).anyMatch(edge -> edge.length == 0)) {
                        incomplete++;
                        continue;
                    }
                    List<Point> polygon = polygon(edges);
                    if (crosses(polygon)) {
                        incomplete++;
                        continue;
                    }
                    outlines.add(new Outline(r, c, pixelPoints(polygon)));
                }
            }
            return new Result(columns, rows, incomplete, uncertain, outlines, sharedSeams());
        }

        private void buildEdges() {
            for (int r = 0; r <= rows; r++) {
                for (int c = 0; c < columns; c++) {
                    int above = r == 0 ? 0 : occupied[r - 1][c];
                    int below = r == rows ? 0 : occupied[r][c];
                    horizontal[r][c] = edge(point(r, c), point(r, c + 1), above, below, r == 0 || r == rows);
                }
            }
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c <= columns; c++) {
                    int left = c == 0 ? 0 : occupied[r][c - 1];
                    int right = c == columns ? 0 : occupied[r][c];
                    vertical[r][c] = edge(point(r, c), point(r + 1, c), left, right, c == 0 || c == columns);
                }
            }
        }

        private List<List<PixelPoint>> sharedSeams() {
            List<List<PixelPoint>> seams = new ArrayList<>();
            for (int r = 1; r < rows; r++) {
                for (int c = 0; c < columns; c++) {
                    if (horizontal[r][c].length != 0 && occupied[r - 1][c] == 1 && occupied[r][c] == 1) {
                        seams.add(pixelPoints(Arrays.asList(horizontal[r][c])));
                    }
                }
            }
            for (int r = 0; r < rows; r++) {
                for (int c = 1; c < columns; c++) {
                    if (vertical[r][c].length != 0 && occupied[r][c - 1] == 1 && occupied[r][c] == 1) {
                        seams.add(pixelPoints(Arrays.asList(vertical[r][c])));
                    }
                }
            }
            return seams;
        }

        private int classify() {
            int uncertain = 0;
            for (int r = 0; r < rows; r++) {
                for (int c = 0; c < columns; c++) {
                    int x0 = (int) Math.round((c + .25) * width / columns);
                    int x1 = Math.max(x0 + 1, (int) Math.round((c + .75) * width / columns));
                    int y0 = (int) Math.round((r + .25) * height / rows);
                    int y1 = Math.max(y0 + 1, (int) Math.round((r + .75) * height / rows));
                    x0 = Math.min(width - 1, x0);
                    x1 = Math.min(width, x1);
                    y0 = Math.min(height - 1, y0);
                    y1 = Math.min(height, y1);
                    int count = 0;
                    for (int y = y0; y < y1; y++) {
                        for (int x = x0; x < x1; x++) {
                            count += Byte.toUnsignedInt(mask[y * width + x]) > 127 ? 1 : 0;
                        }
                    }
                    double coverage = (double) count / ((x1 - x0) * (y1 - y0));
                    occupied[r][c] = coverage >= .75 ? 1 : coverage <= .15 ? 0 : -1;
                    uncertain += occupied[r][c] < 0 ? 1 : 0;
                }
            }
            return uncertain;
        }

        private Point point(int row, int column) {
            return new Point(Math.round((double) column * (width - 1) / columns),
                    Math.round((double) row * (height - 1) / rows));
        }

        private Point[] edge(Point start, Point end, int first, int second, boolean outer) {
            if (first < 0 || second < 0 || (first == 0 && second == 0)) {
                return new Point[0];
            }
            if (outer) {
                return new Point[]{start, end};
            }
            boolean internal = first == 1 && second == 1;
            float[] observed = internal ? seamDistance : boundaryDistance;
            Point[][] candidates = new Point[TEMPLATES.length][];
            double[] support = new double[TEMPLATES.length];
            int best = 0;
            for (int i = 0; i < candidates.length; i++) {
                candidates[i] = transform(TEMPLATES[i], start, end);
                support[i] = Arrays.stream(candidates[i])
                        .anyMatch(point -> point.x < 0 || point.x > width - 1 || point.y < 0 || point.y > height - 1)
                                ? Double.POSITIVE_INFINITY
                                : support(candidates[i], observed);
                if (support[i] < support[best]) {
                    best = i;
                }
            }
            if (support[best] > Math.max(1.5, .10 * pitch)) {
                return new Point[0];
            }
            double sameScore = Double.NEGATIVE_INFINITY;
            double otherScore = Double.NEGATIVE_INFINITY;
            int other = -1;
            for (int i = 0; i < candidates.length; i++) {
                if (support[i] > Math.max(2, .22 * pitch)) {
                    continue;
                }
                double photo = photoScore(candidates[i], internal);
                if ((i < 27) == (best < 27)) {
                    sameScore = Math.max(sameScore, photo);
                } else if (photo > otherScore) {
                    otherScore = photo;
                    other = i;
                }
            }
            return other >= 0 && otherScore > sameScore + 3 ? candidates[other] : candidates[best];
        }

        private double support(Point[] edge, float[] distances) {
            double sum = 0;
            for (int i = 8; i < edge.length - 8; i++) {
                int x = clamp((int) Math.rint(edge[i].x), width);
                int y = clamp((int) Math.rint(edge[i].y), height);
                sum += Math.min(distances[y * width + x], .30 * pitch);
            }
            return sum / (edge.length - 16);
        }

        private double photoScore(Point[] edge, boolean internal) {
            double total = 0;
            for (int i = 20; i < 45; i++) {
                double dx = edge[i + 1].x - edge[i - 1].x;
                double dy = edge[i + 1].y - edge[i - 1].y;
                double length = Math.max(Math.hypot(dx, dy), 1e-6);
                double nx = -2 * dy / length;
                double ny = 2 * dx / length;
                double center = sample(gray, 1, edge[i].x, edge[i].y, 0);
                double left = sample(gray, 1, edge[i].x - nx, edge[i].y - ny, 0);
                double right = sample(gray, 1, edge[i].x + nx, edge[i].y + ny, 0);
                total += (left + right) / 2 - center;
                if (!internal) {
                    double sum = 0;
                    for (int channel = 0; channel < 3; channel++) {
                        double difference = sample(lab, 3, edge[i].x - nx, edge[i].y - ny, channel)
                                - sample(lab, 3, edge[i].x + nx, edge[i].y + ny, channel);
                        sum += difference * difference;
                    }
                    total += .25 * Math.sqrt(sum);
                }
            }
            return total / 25;
        }

        private double sample(byte[] image, int channels, double x, double y, int channel) {
            x = Math.max(0, Math.min(width - 1, x));
            y = Math.max(0, Math.min(height - 1, y));
            int x0 = (int) Math.floor(x);
            int y0 = (int) Math.floor(y);
            int x1 = Math.min(width - 1, x0 + 1);
            int y1 = Math.min(height - 1, y0 + 1);
            double fx = x - x0;
            double fy = y - y0;
            return (1 - fy) * ((1 - fx) * value(image, channels, x0, y0, channel)
                    + fx * value(image, channels, x1, y0, channel))
                    + fy * ((1 - fx) * value(image, channels, x0, y1, channel)
                            + fx * value(image, channels, x1, y1, channel));
        }

        private int value(byte[] image, int channels, int x, int y, int channel) {
            return Byte.toUnsignedInt(image[(y * width + x) * channels + channel]);
        }
    }

    private static int clamp(int value, int size) {
        return Math.max(0, Math.min(size - 1, value));
    }

    private static Point[] transform(double[][] template, Point start, Point end) {
        double dx = end.x - start.x;
        double dy = end.y - start.y;
        Point[] result = new Point[template.length];
        for (int i = 0; i < template.length; i++) {
            result[i] = new Point(start.x + template[i][0] * dx - template[i][1] * dy,
                    start.y + template[i][0] * dy + template[i][1] * dx);
        }
        return result;
    }

    private static double[][][] templates() {
        List<double[][]> values = new ArrayList<>();
        for (int side : new int[]{-1, 1}) {
            for (double center : new double[]{.42, .50, .58}) {
                for (double height : new double[]{.16, .24, .28}) {
                    for (double width : new double[]{.85, 1.05, 1.25}) {
                        values.add(template(side, center, height, width));
                    }
                }
            }
        }
        return values.toArray(double[][][]::new);
    }

    private static double[][] template(int side, double center, double height, double width) {
        double[][] control = Arrays.stream(TAB).map(double[]::clone).toArray(double[][]::new);
        for (int i = 2; i < control.length - 2; i++) {
            control[i][0] = center + (control[i][0] - .5) * width;
        }
        control[1][0] += center - .5;
        control[control.length - 2][0] += center - .5;
        for (double[] point : control) {
            point[1] *= side * height / .24;
        }
        double[][] curve = new double[65][2];
        for (int segment = 0; segment < 4; segment++) {
            for (int sample = 0; sample < 16; sample++) {
                double t = sample / 16.0;
                double u = 1 - t;
                double[] weights = {u * u * u, 3 * u * u * t, 3 * u * t * t, t * t * t};
                for (int k = 0; k < weights.length; k++) {
                    for (int axis = 0; axis < 2; axis++) {
                        curve[segment * 16 + sample][axis] += weights[k] * control[segment * 3 + k][axis];
                    }
                }
            }
        }
        curve[64] = control[12].clone();
        return curve;
    }

    private static List<Point> polygon(Point[][] edges) {
        List<Point> points = new ArrayList<>();
        for (int side = 0; side < edges.length; side++) {
            Point[] edge = edges[side];
            for (int i = 0; i < edge.length - 1; i++) {
                points.add(side < 2 ? edge[i] : edge[edge.length - 1 - i]);
            }
        }
        return points;
    }

    private static boolean crosses(List<Point> points) {
        for (int i = 0; i < points.size(); i++) {
            Point a = points.get(i);
            Point b = points.get((i + 1) % points.size());
            for (int j = i + 1; j < points.size(); j++) {
                Point c = points.get(j);
                Point d = points.get((j + 1) % points.size());
                if (cross(a, b, c) * cross(a, b, d) < -1e-8
                        && cross(c, d, a) * cross(c, d, b) < -1e-8) {
                    return true;
                }
            }
        }
        return false;
    }

    private static double cross(Point a, Point b, Point c) {
        return (b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x);
    }

    private static List<PixelPoint> pixelPoints(List<Point> points) {
        return points.stream().map(point -> new PixelPoint((int) Math.round(point.x), (int) Math.round(point.y)))
                .toList();
    }
}
