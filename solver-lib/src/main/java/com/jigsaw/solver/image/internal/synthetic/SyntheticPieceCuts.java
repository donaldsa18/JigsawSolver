package com.jigsaw.solver.image.internal.synthetic;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;

/** Shared cut boundaries; Bezier tab control points adapt Draradech/jigsaw's CC0 geometry. */
final class SyntheticPieceCuts {
    private static final int TILE = 64;

    private record Edge(List<Point> points) {
    }

    private SyntheticPieceCuts() {
    }

    // All current cut styles are listed; an unrecognized future value previously did nothing.
    @SuppressWarnings("PMD.NonExhaustiveSwitch")
    static Mat labels(int rows, int columns, CutStyle style, Random random) {
        Mat labels = Mat.zeros(rows * TILE, columns * TILE, CvType.CV_32SC1);
        boolean complete = false;
        try {
            switch (style) {
                case ROUNDED -> rounded(labels, rows, columns, random);
                case CLASSIC, JITTERED_GRID -> grid(labels, rows, columns, random, style == CutStyle.JITTERED_GRID);
                case RANDOM -> throw new IllegalArgumentException("Resolve random cuts before creating geometry.");
            }
            complete = true;
            return labels;
        } finally {
            if (!complete) {
                labels.release();
            }
        }
    }

    private static void rounded(Mat labels, int rows, int columns, Random random) {
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                Imgproc.rectangle(labels, new Rect(column * TILE, row * TILE, TILE, TILE),
                        new Scalar(row * columns + column + 1), Imgproc.FILLED);
            }
        }
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns - 1; column++) {
                int owner = row * columns + column + 1 + (random.nextBoolean() ? 0 : 1);
                int center = row * TILE + TILE / 2 + random.nextInt(13) - 6;
                Imgproc.circle(labels, new Point((column + 1) * TILE, center),
                        8 + random.nextInt(4), new Scalar(owner), Imgproc.FILLED);
            }
        }
        for (int row = 0; row < rows - 1; row++) {
            for (int column = 0; column < columns; column++) {
                int owner = row * columns + column + 1 + (random.nextBoolean() ? 0 : columns);
                int center = column * TILE + TILE / 2 + random.nextInt(13) - 6;
                Imgproc.circle(labels, new Point(center, (row + 1) * TILE),
                        8 + random.nextInt(4), new Scalar(owner), Imgproc.FILLED);
            }
        }
    }

    private static void grid(Mat labels, int rows, int columns, Random random, boolean jittered) {
        Point[][] vertices = new Point[rows + 1][columns + 1];
        for (int row = 0; row <= rows; row++) {
            for (int column = 0; column <= columns; column++) {
                double x = column == columns ? labels.cols() - 1 : column * TILE;
                double y = row == rows ? labels.rows() - 1 : row * TILE;
                if (jittered) {
                    if (column > 0 && column < columns) {
                        x += random.nextInt(9) - 4;
                    }
                    if (row > 0 && row < rows) {
                        y += random.nextInt(9) - 4;
                    }
                }
                vertices[row][column] = new Point(x, y);
            }
        }
        Edge[][] horizontal = new Edge[rows + 1][columns];
        Edge[][] vertical = new Edge[rows][columns + 1];
        for (int row = 0; row <= rows; row++) {
            for (int column = 0; column < columns; column++) {
                Point a = vertices[row][column];
                Point b = vertices[row][column + 1];
                horizontal[row][column] = new Edge(row == 0 || row == rows
                        ? List.of(a, b)
                        : tabbedEdge(a, b, random, jittered));
            }
        }
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column <= columns; column++) {
                Point a = vertices[row][column];
                Point b = vertices[row + 1][column];
                vertical[row][column] = new Edge(column == 0 || column == columns
                        ? List.of(a, b)
                        : tabbedEdge(a, b, random, jittered));
            }
        }
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                List<Point> polygon = new ArrayList<>();
                append(polygon, horizontal[row][column].points(), false);
                append(polygon, vertical[row][column + 1].points(), false);
                append(polygon, horizontal[row + 1][column].points(), true);
                append(polygon, vertical[row][column].points(), true);
                fill(labels, polygon, row * columns + column + 1);
            }
        }
    }

    static List<Point> tabbedEdge(Point start, Point end, Random random, boolean jittered) {
        double flip = random.nextBoolean() ? 1 : -1;
        double t = uniform(random, 0.066, 0.080);
        double b = uniform(random, -0.09, 0.09);
        double c = uniform(random, -0.006, 0.006);
        double d = uniform(random, -0.015, 0.015);
        double slope = jittered ? 0.065 : 0.045;
        double a = uniform(random, -slope, slope);
        double e = uniform(random, -slope, slope);
        Point[] controls = {
                new Point(0, 0), new Point(0.2, a), new Point(0.5 + b + d, -t + c),
                new Point(0.5 - t + b, t + c), new Point(0.5 - 2 * t + b - d, 3 * t + c),
                new Point(0.5 + 2 * t + b - d, 3 * t + c), new Point(0.5 + t + b, t + c),
                new Point(0.5 + b + d, -t + c), new Point(0.8, e), new Point(1, 0)
        };
        List<Point> points = new ArrayList<>();
        double dx = end.x - start.x;
        double dy = end.y - start.y;
        for (int segment = 0; segment < 3; segment++) {
            for (int step = segment == 0 ? 0 : 1; step <= 32; step++) {
                double s = step / 32.0;
                double u = 1 - s;
                Point p = controls[segment * 3];
                Point q = controls[segment * 3 + 1];
                Point r = controls[segment * 3 + 2];
                Point v = controls[segment * 3 + 3];
                double x = u * u * u * p.x + 3 * u * u * s * q.x + 3 * u * s * s * r.x + s * s * s * v.x;
                double y = flip * (u * u * u * p.y + 3 * u * u * s * q.y
                        + 3 * u * s * s * r.y + s * s * s * v.y);
                points.add(new Point(start.x + dx * x - dy * y, start.y + dy * x + dx * y));
            }
        }
        return List.copyOf(points);
    }

    private static double uniform(Random random, double min, double max) {
        return min + random.nextDouble() * (max - min);
    }

    private static void append(List<Point> polygon, List<Point> edge, boolean reverse) {
        if (reverse) {
            for (int index = edge.size() - 1; index >= 0; index--) {
                polygon.add(edge.get(index));
            }
        } else {
            polygon.addAll(edge);
        }
    }

    private static void fill(Mat labels, List<Point> points, int id) {
        if (points.size() < 3) {
            throw new IllegalStateException("Generated cut has no valid polygon: " + id);
        }
        MatOfPoint polygon = new MatOfPoint(points.stream()
                .map(point -> new Point(Math.round(point.x), Math.round(point.y))).toArray(Point[]::new));
        try {
            Imgproc.fillPoly(labels, List.of(polygon), new Scalar(id));
        } finally {
            polygon.release();
        }
    }
}
