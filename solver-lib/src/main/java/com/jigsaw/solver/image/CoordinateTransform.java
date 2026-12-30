package com.jigsaw.solver.image;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * An immutable projective mapping between named pixel coordinate spaces. Matrix values are row-major
 * homogeneous coordinates; mapped points are obtained by dividing the first two rows by the third.
 * The units field is always {@code "pixel"} for both spaces.
 */
public record CoordinateTransform(
        String sourceSpace,
        String targetSpace,
        String units,
        int sourceWidth,
        int sourceHeight,
        int targetWidth,
        int targetHeight,
        List<Double> matrix) {
    public CoordinateTransform {
        if (sourceSpace == null || sourceSpace.isBlank() || targetSpace == null || targetSpace.isBlank()
                || !"pixel".equals(units)
                || sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0
                || matrix == null || matrix.size() != 9
                || matrix.stream().anyMatch(value -> value == null || !Double.isFinite(value))) {
            throw new IllegalArgumentException("Coordinate transform requires named pixel spaces, dimensions, "
                    + "and a finite invertible 3x3 matrix.");
        }
        double determinant = determinant(matrix);
        if (!Double.isFinite(determinant) || determinant == 0) {
            throw new IllegalArgumentException("Coordinate transform matrix must be finite and invertible.");
        }
        matrix = List.copyOf(matrix);
    }

    public CoordinatePoint map(double x, double y) {
        double denominator = matrix.get(6) * x + matrix.get(7) * y + matrix.get(8);
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(denominator)
                || denominator == 0) {
            throw new IllegalArgumentException("Point cannot be projected by this coordinate transform.");
        }
        double targetX = (matrix.get(0) * x + matrix.get(1) * y + matrix.get(2)) / denominator;
        double targetY = (matrix.get(3) * x + matrix.get(4) * y + matrix.get(5)) / denominator;
        if (!Double.isFinite(targetX) || !Double.isFinite(targetY)) {
            throw new IllegalArgumentException("Point projects to non-finite coordinates.");
        }
        return new CoordinatePoint(targetX, targetY);
    }

    /** Local geometric-mean scale in target pixels per source pixel. */
    public double scaleAt(double x, double y) {
        map(x, y);
        double denominator = matrix.get(6) * x + matrix.get(7) * y + matrix.get(8);
        double dxNumerator = matrix.get(0) * denominator
                - (matrix.get(0) * x + matrix.get(1) * y + matrix.get(2)) * matrix.get(6);
        double dyNumerator = matrix.get(1) * denominator
                - (matrix.get(0) * x + matrix.get(1) * y + matrix.get(2)) * matrix.get(7);
        double dxOtherNumerator = matrix.get(3) * denominator
                - (matrix.get(3) * x + matrix.get(4) * y + matrix.get(5)) * matrix.get(6);
        double dyOtherNumerator = matrix.get(4) * denominator
                - (matrix.get(3) * x + matrix.get(4) * y + matrix.get(5)) * matrix.get(7);
        double determinant = (dxNumerator * dyOtherNumerator - dyNumerator * dxOtherNumerator)
                / Math.pow(denominator, 4);
        double scale = Math.sqrt(Math.abs(determinant));
        if (!Double.isFinite(scale) || scale <= 0) {
            throw new IllegalArgumentException("Coordinate transform has no finite local scale.");
        }
        return scale;
    }

    /** Constant scale for an affine similarity; rejects projective, anisotropic, or sheared mappings. */
    public double similarityScale() {
        double denominator = matrix.get(8);
        if (denominator == 0
                || Math.abs(matrix.get(6) / denominator) > 1e-10
                || Math.abs(matrix.get(7) / denominator) > 1e-10) {
            throw new IllegalArgumentException("Coordinate mapping is projective, not a uniform scale.");
        }
        double a = matrix.get(0) / denominator;
        double b = matrix.get(1) / denominator;
        double d = matrix.get(3) / denominator;
        double e = matrix.get(4) / denominator;
        double xScaleSquared = a * a + d * d;
        double yScaleSquared = b * b + e * e;
        double dot = a * b + d * e;
        double tolerance = 1e-9 * Math.max(xScaleSquared, yScaleSquared);
        if (Math.abs(xScaleSquared - yScaleSquared) > tolerance || Math.abs(dot) > tolerance) {
            throw new IllegalArgumentException(
                    "Coordinate mapping is anisotropic or sheared, not a uniform scale.");
        }
        double scale = Math.sqrt((xScaleSquared + yScaleSquared) / 2);
        if (!Double.isFinite(scale) || scale <= 0) {
            throw new IllegalArgumentException("Coordinate scale must be finite and positive.");
        }
        return scale;
    }

    public CoordinateTransform inverse() {
        double[] inverse = invert(matrix);
        return new CoordinateTransform(targetSpace, sourceSpace, units,
                targetWidth, targetHeight, sourceWidth, sourceHeight, boxed(inverse));
    }

    /** Compose this mapping followed by {@code next}. */
    public CoordinateTransform then(CoordinateTransform next) {
        Objects.requireNonNull(next, "next");
        if (!targetSpace.equals(next.sourceSpace) || !units.equals(next.units)
                || targetWidth != next.sourceWidth || targetHeight != next.sourceHeight) {
            throw new IllegalArgumentException("Coordinate transforms do not share a compatible space.");
        }
        return new CoordinateTransform(sourceSpace, next.targetSpace, units,
                sourceWidth, sourceHeight, next.targetWidth, next.targetHeight,
                boxed(multiply(next.matrix, matrix)));
    }

    public CoordinateTransform withSpaces(String source, String target) {
        return new CoordinateTransform(source, target, units, sourceWidth, sourceHeight,
                targetWidth, targetHeight, matrix);
    }

    public static CoordinateTransform affine(
            String sourceSpace, String targetSpace, int sourceWidth, int sourceHeight,
            int targetWidth, int targetHeight, double a, double b, double c,
            double d, double e, double f) {
        return new CoordinateTransform(sourceSpace, targetSpace, "pixel", sourceWidth, sourceHeight,
                targetWidth, targetHeight, List.of(a, b, c, d, e, f, 0.0, 0.0, 1.0));
    }

    private static double determinant(List<Double> m) {
        return m.get(0) * (m.get(4) * m.get(8) - m.get(5) * m.get(7))
                - m.get(1) * (m.get(3) * m.get(8) - m.get(5) * m.get(6))
                + m.get(2) * (m.get(3) * m.get(7) - m.get(4) * m.get(6));
    }

    private static double[] invert(List<Double> matrix) {
        double determinant = determinant(matrix);
        double[] result = new double[9];
        result[0] = (matrix.get(4) * matrix.get(8) - matrix.get(5) * matrix.get(7)) / determinant;
        result[1] = (matrix.get(2) * matrix.get(7) - matrix.get(1) * matrix.get(8)) / determinant;
        result[2] = (matrix.get(1) * matrix.get(5) - matrix.get(2) * matrix.get(4)) / determinant;
        result[3] = (matrix.get(5) * matrix.get(6) - matrix.get(3) * matrix.get(8)) / determinant;
        result[4] = (matrix.get(0) * matrix.get(8) - matrix.get(2) * matrix.get(6)) / determinant;
        result[5] = (matrix.get(2) * matrix.get(3) - matrix.get(0) * matrix.get(5)) / determinant;
        result[6] = (matrix.get(3) * matrix.get(7) - matrix.get(4) * matrix.get(6)) / determinant;
        result[7] = (matrix.get(1) * matrix.get(6) - matrix.get(0) * matrix.get(7)) / determinant;
        result[8] = (matrix.get(0) * matrix.get(4) - matrix.get(1) * matrix.get(3)) / determinant;
        return result;
    }

    private static double[] multiply(List<Double> left, List<Double> right) {
        double[] result = new double[9];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                for (int index = 0; index < 3; index++) {
                    result[row * 3 + column] += left.get(row * 3 + index) * right.get(index * 3 + column);
                }
            }
        }
        return result;
    }

    private static List<Double> boxed(double[] values) {
        List<Double> result = new ArrayList<>(values.length);
        for (double value : values) {
            result.add(value);
        }
        return result;
    }
}
