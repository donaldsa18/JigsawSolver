package com.jigsaw.solver.image.internal.solve.contour;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Contour normalization and compare2 distance ported from Joe Zeimen's PuzzleSolver. */
public final class ContourEdge {
    public enum Type {
        FLAT, TAB, HOLE
    }

    public record Sample(double x, double y) {
    }

    private final Type type;
    private final Sample[] normalized;
    private final double length;
    private final NearestPoint reversed;
    private final double[][] colors;

    public ContourEdge(List<Sample> contour) {
        this(contour, null);
    }

    public ContourEdge(List<Sample> contour, double[][] colors) {
        if (contour == null || contour.size() < 2 || contour.stream()
                .anyMatch(point -> point == null || !Double.isFinite(point.x()) || !Double.isFinite(point.y()))) {
            throw new IllegalArgumentException("A puzzle edge needs at least two finite contour points.");
        }
        if (colors != null && (colors.length < 2 || Arrays.stream(colors).anyMatch(
                color -> color == null || color.length != 3
                        || Arrays.stream(color).anyMatch(v -> !Double.isFinite(v))))) {
            throw new IllegalArgumentException("Invalid edge artwork samples.");
        }
        this.colors = colors == null ? null : Arrays.stream(colors).map(double[]::clone).toArray(double[][]::new);
        normalized = normalize(contour.toArray(Sample[]::new));
        length = arcLength(normalized);
        Sample[] backward = new Sample[contour.size()];
        for (int index = 0; index < backward.length; index++) {
            backward[index] = contour.get(backward.length - 1 - index);
        }
        reversed = new NearestPoint(normalize(backward), 0);
        double endpointDistance = Math.hypot(normalized[normalized.length - 1].x(),
                normalized[normalized.length - 1].y());
        double minimum = 0;
        double maximum = 0;
        for (Sample point : normalized) {
            minimum = Math.min(minimum, point.x());
            maximum = Math.max(maximum, point.x());
        }
        // Arc/chord alone misclassifies shallow generated tabs; also require near-collinearity.
        if (length < endpointDistance * 1.3
                && Math.max(Math.abs(minimum), Math.abs(maximum)) < endpointDistance * 0.045) {
            type = Type.FLAT;
        } else {
            type = Math.abs(minimum) > Math.abs(maximum) ? Type.TAB : Type.HOLE;
        }
    }

    public Type type() {
        return type;
    }

    @Override
    public String toString() {
        Sample endpoint = normalized[normalized.length - 1];
        double chord = Math.hypot(endpoint.x(), endpoint.y());
        double deviation = Arrays.stream(normalized).mapToDouble(point -> Math.abs(point.x())).max().orElseThrow();
        return type + "(arc/chord=" + length / chord + ", deviation/chord=" + deviation / chord + ")";
    }

    public boolean compatible(ContourEdge other) {
        return type != Type.FLAT && other.type != Type.FLAT && type != other.type;
    }

    public double distance(ContourEdge other) {
        if (!compatible(other)) {
            return Double.POSITIVE_INFINITY;
        }
        double cost = 0;
        for (Sample point : normalized) {
            cost += Math.sqrt(other.reversed.distanceSquared(point, Double.POSITIVE_INFINITY));
        }
        return cost / (length + other.length)
                + (colors == null || other.colors == null ? 0 : EdgeArtwork.distance(colors, other.colors));
    }

    private static Sample[] normalize(Sample[] contour) {
        Sample start = contour[0];
        Sample end = contour[contour.length - 1];
        double dx = end.x() - start.x();
        double dy = end.y() - start.y();
        double distance = Math.hypot(dx, dy);
        if (distance == 0) {
            throw new IllegalArgumentException("A puzzle edge must have distinct endpoints.");
        }
        double cosine = dy / distance;
        double sine = dx / distance;
        Sample[] result = new Sample[contour.length];
        for (int index = 0; index < contour.length; index++) {
            double x = contour[index].x() - start.x();
            double y = contour[index].y() - start.y();
            result[index] = new Sample(cosine * x - sine * y, sine * x + cosine * y);
        }
        return result;
    }

    private static double arcLength(Sample[] points) {
        double result = 0;
        for (int index = 1; index < points.length; index++) {
            result += Math.hypot(points[index].x() - points[index - 1].x(),
                    points[index].y() - points[index - 1].y());
        }
        return result;
    }

    // A balanced spatial index preserves the original all-points distance without quadratic point searches.
    private static final class NearestPoint {
        private final Sample point;
        private final int axis;
        private final NearestPoint left;
        private final NearestPoint right;

        NearestPoint(Sample[] points, int depth) {
            axis = depth & 1;
            Arrays.sort(points, Comparator.comparingDouble(sample -> axis == 0 ? sample.x() : sample.y()));
            int middle = points.length / 2;
            point = points[middle];
            left = middle == 0 ? null : new NearestPoint(Arrays.copyOfRange(points, 0, middle), depth + 1);
            right = middle + 1 == points.length
                    ? null
                    : new NearestPoint(Arrays.copyOfRange(points, middle + 1, points.length), depth + 1);
        }

        double distanceSquared(Sample query, double best) {
            double dx = query.x() - point.x();
            double dy = query.y() - point.y();
            best = Math.min(best, dx * dx + dy * dy);
            double delta = axis == 0 ? dx : dy;
            NearestPoint near = delta < 0 ? left : right;
            NearestPoint far = delta < 0 ? right : left;
            if (near != null) {
                best = near.distanceSquared(query, best);
            }
            if (far != null && delta * delta < best) {
                best = far.distanceSquared(query, best);
            }
            return best;
        }
    }
}
