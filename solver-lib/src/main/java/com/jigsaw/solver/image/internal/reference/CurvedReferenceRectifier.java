package com.jigsaw.solver.image.internal.reference;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.imgproc.Imgproc;

public final class CurvedReferenceRectifier {
    private static final double MAXIMUM_ARTWORK_INSET_FRACTION = 0.2;
    private static final int MAXIMUM_ARTWORK_INSET_PIXELS = 600;
    private static final int EDGE_SAMPLE_COUNT = 80;
    private static final int EDGE_SCAN_STEP = 2;
    private static final int MINIMUM_ARTWORK_COLOR_DISTANCE = 28;
    private static final int SUSTAINED_ARTWORK_SAMPLES = 3;
    private static final int MINIMUM_RELIABLE_EDGE_SAMPLES = 40;
    private static final int TANGENT_SMOOTHING_RADIUS = 2;

    private CurvedReferenceRectifier() {
    }

    public static Result rectify(Mat source, Point[] corners) {
        Mat perspective = PerspectiveCropper.rectify(source, corners);
        try {
            ArtworkBoundary boundary = detectArtworkBoundary(perspective);
            if (!boundary.reliable()) {
                return new Result(perspective, false, boundary.reliableEdges());
            }
            Mat aligned = remapArtwork(perspective, boundary);
            perspective.release();
            return new Result(aligned, true, boundary.reliableEdges());
        } catch (RuntimeException | Error exception) {
            perspective.release();
            throw exception;
        }
    }

    private static ArtworkBoundary detectArtworkBoundary(Mat image) {
        int maximumInset = Math.max(12, Math.min(
                MAXIMUM_ARTWORK_INSET_PIXELS,
                (int) Math.round(Math.min(image.cols(), image.rows()) * MAXIMUM_ARTWORK_INSET_FRACTION)));
        double[] paperColor = estimatePaperColor(image);
        return detectArtworkBoundary(image, paperColor, maximumInset);
    }

    private static ArtworkBoundary detectArtworkBoundary(
            Mat image, double[] paperColor, int maximumInset) {
        if (paperColor.length == 0) {
            EdgeBoundary missing = new EdgeBoundary(null, false, image.cols(), image.rows(), maximumInset);
            return new ArtworkBoundary(missing, missing, missing, missing, null, null, null, null, false, 0);
        }
        EdgeBoundary top = estimateBoundary(image, Side.TOP, maximumInset, paperColor);
        EdgeBoundary right = estimateBoundary(image, Side.RIGHT, maximumInset, paperColor);
        EdgeBoundary bottom = estimateBoundary(image, Side.BOTTOM, maximumInset, paperColor);
        EdgeBoundary left = estimateBoundary(image, Side.LEFT, maximumInset, paperColor);
        int reliableEdges = countReliable(top, right, bottom, left);
        if (reliableEdges < 4) {
            return new ArtworkBoundary(
                    top, right, bottom, left, null, null, null, null, false, reliableEdges);
        }

        Point topLeft = intersection(left, top, image.cols(), image.rows(), true, true);
        Point topRight = intersection(right, top, image.cols(), image.rows(), false, true);
        Point bottomRight = intersection(right, bottom, image.cols(), image.rows(), false, false);
        Point bottomLeft = intersection(left, bottom, image.cols(), image.rows(), true, false);
        boolean valid = isValidQuadrilateral(topLeft, topRight, bottomRight, bottomLeft, image.cols(), image.rows());
        return new ArtworkBoundary(
                top, right, bottom, left,
                topLeft, topRight, bottomRight, bottomLeft,
                valid, reliableEdges);
    }

    private static EdgeBoundary estimateBoundary(
            Mat image, Side side, int maximumInset, double[] globalPaperColor) {
        double[] offsets = new double[EDGE_SAMPLE_COUNT];
        boolean[] supported = new boolean[EDGE_SAMPLE_COUNT];
        int supportedCount = 0;
        for (int index = 0; index < EDGE_SAMPLE_COUNT; index++) {
            double parameter = (double) index / (EDGE_SAMPLE_COUNT - 1);
            if (parameter < 0.08 || parameter > 0.92) {
                continue;
            }
            double[] localPaperColor = averageColor(image, side, parameter, 4);
            double[] paperColor = localPaperColor.length > 0
                            && colorDistance(localPaperColor, globalPaperColor) < 50
                    ? localPaperColor
                    : globalPaperColor;
            int offset = findArtworkOffset(image, side, parameter, paperColor, maximumInset);
            if (offset >= 0) {
                offsets[index] = offset;
                supported[index] = true;
                supportedCount++;
            }
        }
        Polynomial fit = fitBoundary(offsets, supported);
        boolean reliable = supportedCount >= MINIMUM_RELIABLE_EDGE_SAMPLES
                && fit != null
                && fit.medianResidual() <= Math.max(12, maximumInset * 0.06)
                && fit.isBounded(maximumInset, 0.08, 0.92);
        return new EdgeBoundary(fit, reliable, image.cols(), image.rows(), maximumInset);
    }

    private static double[] estimatePaperColor(Mat image) {
        double[][] samples = new double[EDGE_SAMPLE_COUNT * 12][3];
        int sampleCount = 0;
        for (Side side : Side.values()) {
            for (int index = 8; index < EDGE_SAMPLE_COUNT - 8; index += 2) {
                double parameter = (double) index / (EDGE_SAMPLE_COUNT - 1);
                for (int inwardOffset : new int[] {2, 6, 10}) {
                    double[] color = averageColor(image, side, parameter, inwardOffset);
                    if (color.length > 0 && isPaperLike(color)) {
                        samples[sampleCount++] = color;
                    }
                }
            }
        }
        if (sampleCount == 0) {
            return new double[0];
        }
        double[] channels = new double[sampleCount];
        double[] paperColor = new double[3];
        for (int channel = 0; channel < 3; channel++) {
            for (int index = 0; index < sampleCount; index++) {
                channels[index] = samples[index][channel];
            }
            paperColor[channel] = median(channels, sampleCount);
        }
        return paperColor;
    }

    private static boolean isPaperLike(double[] color) {
        double minimum = Math.min(color[0], Math.min(color[1], color[2]));
        double maximum = Math.max(color[0], Math.max(color[1], color[2]));
        double brightness = (color[0] + color[1] + color[2]) / 3;
        return brightness >= 120 && maximum - minimum <= 65;
    }

    private static int findArtworkOffset(
            Mat image, Side side, double parameter, double[] paperColor, int maximumInset) {
        if (paperColor.length == 0) {
            return -1;
        }
        int runLength = 0;
        int runStart = -1;
        for (int offset = 0; offset <= maximumInset; offset += EDGE_SCAN_STEP) {
            double[] color = averageColor(image, side, parameter, offset);
            if (color.length == 0 || colorDistance(color, paperColor) < MINIMUM_ARTWORK_COLOR_DISTANCE) {
                runLength = 0;
                runStart = -1;
                continue;
            }
            if (runLength == 0) {
                runStart = offset;
            }
            runLength++;
            if (runLength >= SUSTAINED_ARTWORK_SAMPLES) {
                return runStart;
            }
        }
        return -1;
    }

    private static double[] averageColor(Mat image, Side side, double parameter, int inwardOffset) {
        double[] total = new double[3];
        int sampleCount = 0;
        for (int tangentOffset = -TANGENT_SMOOTHING_RADIUS;
                tangentOffset <= TANGENT_SMOOTHING_RADIUS;
                tangentOffset += TANGENT_SMOOTHING_RADIUS) {
            Point point = samplePoint(image, side, parameter, inwardOffset, tangentOffset);
            int x = (int) Math.round(point.x);
            int y = (int) Math.round(point.y);
            if (x < 0 || x >= image.cols() || y < 0 || y >= image.rows()) {
                return new double[0];
            }
            double[] color = image.get(y, x);
            for (int channel = 0; channel < 3; channel++) {
                total[channel] += color[channel];
            }
            sampleCount++;
        }
        for (int channel = 0; channel < 3; channel++) {
            total[channel] /= sampleCount;
        }
        return total;
    }

    private static Point samplePoint(
            Mat image, Side side, double parameter, int inwardOffset, int tangentOffset) {
        return switch (side) {
            case TOP -> new Point(parameter * (image.cols() - 1) + tangentOffset, inwardOffset);
            case RIGHT -> new Point(
                    image.cols() - 1 - inwardOffset,
                    parameter * (image.rows() - 1) + tangentOffset);
            case BOTTOM -> new Point(
                    parameter * (image.cols() - 1) + tangentOffset,
                    image.rows() - 1 - inwardOffset);
            case LEFT -> new Point(inwardOffset, parameter * (image.rows() - 1) + tangentOffset);
        };
    }

    private static double colorDistance(double[] first, double[] second) {
        return (Math.abs(first[0] - second[0])
                + Math.abs(first[1] - second[1])
                + Math.abs(first[2] - second[2])) / 3;
    }

    private static Polynomial fitBoundary(double[] values, boolean[] supported) {
        double[] coefficients = fitQuadratic(values, supported);
        if (coefficients.length == 0) {
            return null;
        }
        double[] residuals = new double[values.length];
        int residualCount = 0;
        for (int index = 0; index < values.length; index++) {
            if (supported[index]) {
                double parameter = (double) index / (values.length - 1);
                residuals[residualCount++] = Math.abs(values[index] - evaluate(coefficients, parameter));
            }
        }
        double medianResidual = median(residuals, residualCount);
        boolean[] inliers = new boolean[supported.length];
        double maximumResidual = Math.max(12, medianResidual * 2.5);
        for (int index = 0; index < supported.length; index++) {
            if (supported[index]) {
                double parameter = (double) index / (values.length - 1);
                inliers[index] = Math.abs(values[index] - evaluate(coefficients, parameter)) <= maximumResidual;
            }
        }
        double[] refined = fitQuadratic(values, inliers);
        if (refined.length == 0) {
            return null;
        }
        residualCount = 0;
        for (int index = 0; index < values.length; index++) {
            if (inliers[index]) {
                double parameter = (double) index / (values.length - 1);
                residuals[residualCount++] = Math.abs(values[index] - evaluate(refined, parameter));
            }
        }
        return new Polynomial(refined, median(residuals, residualCount));
    }

    private static double[] fitQuadratic(double[] values, boolean[] supported) {
        double[][] matrix = new double[3][4];
        int count = 0;
        for (int index = 0; index < values.length; index++) {
            if (!supported[index]) {
                continue;
            }
            double parameter = (double) index / (values.length - 1);
            double[] basis = {1, parameter, parameter * parameter};
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 3; column++) {
                    matrix[row][column] += basis[row] * basis[column];
                }
                matrix[row][3] += basis[row] * values[index];
            }
            count++;
        }
        if (count < MINIMUM_RELIABLE_EDGE_SAMPLES) {
            return new double[0];
        }
        for (int pivot = 0; pivot < 3; pivot++) {
            int bestRow = pivot;
            for (int row = pivot + 1; row < 3; row++) {
                if (Math.abs(matrix[row][pivot]) > Math.abs(matrix[bestRow][pivot])) {
                    bestRow = row;
                }
            }
            if (Math.abs(matrix[bestRow][pivot]) < 1e-9) {
                return new double[0];
            }
            double[] swap = matrix[pivot];
            matrix[pivot] = matrix[bestRow];
            matrix[bestRow] = swap;
            double divisor = matrix[pivot][pivot];
            for (int column = pivot; column < 4; column++) {
                matrix[pivot][column] /= divisor;
            }
            for (int row = 0; row < 3; row++) {
                if (row == pivot) {
                    continue;
                }
                double factor = matrix[row][pivot];
                for (int column = pivot; column < 4; column++) {
                    matrix[row][column] -= factor * matrix[pivot][column];
                }
            }
        }
        return new double[] {matrix[0][3], matrix[1][3], matrix[2][3]};
    }

    private static double evaluate(double[] coefficients, double parameter) {
        return coefficients[0] + coefficients[1] * parameter + coefficients[2] * parameter * parameter;
    }

    private static double median(double[] values, int count) {
        if (count == 0) {
            return Double.POSITIVE_INFINITY;
        }
        java.util.Arrays.sort(values, 0, count);
        int middle = count / 2;
        return count % 2 == 0 ? (values[middle - 1] + values[middle]) / 2.0 : values[middle];
    }

    private static Point intersection(
            EdgeBoundary side, EdgeBoundary horizontal, int width, int height,
            boolean left, boolean top) {
        double x = left ? side.evaluate(0.5) : width - 1 - side.evaluate(0.5);
        double y = top ? horizontal.evaluate(0.5) : height - 1 - horizontal.evaluate(0.5);
        for (int iteration = 0; iteration < 20; iteration++) {
            double normalizedY = clamp(y / (height - 1));
            double normalizedX = clamp(x / (width - 1));
            x = left ? side.evaluate(normalizedY) : width - 1 - side.evaluate(normalizedY);
            y = top ? horizontal.evaluate(normalizedX) : height - 1 - horizontal.evaluate(normalizedX);
        }
        return new Point(x, y);
    }

    private static boolean isValidQuadrilateral(
            Point topLeft, Point topRight, Point bottomRight, Point bottomLeft, int width, int height) {
        Point[] corners = {topLeft, topRight, bottomRight, bottomLeft};
        for (Point corner : corners) {
            if (corner.x < 0 || corner.x >= width || corner.y < 0 || corner.y >= height) {
                return false;
            }
        }
        return topLeft.x < topRight.x
                && bottomLeft.x < bottomRight.x
                && topLeft.y < bottomLeft.y
                && topRight.y < bottomRight.y;
    }

    private static Mat remapArtwork(Mat source, ArtworkBoundary boundary) {
        Point[] corners = {
            boundary.topLeft(), boundary.topRight(), boundary.bottomRight(), boundary.bottomLeft()
        };
        int outputWidth = Math.max(
                1, (int) Math.round(Math.max(distance(corners[0], corners[1]), distance(corners[3], corners[2]))));
        int outputHeight = Math.max(
                1, (int) Math.round(Math.max(distance(corners[0], corners[3]), distance(corners[1], corners[2]))));
        Point[] top = sampleHorizontal(boundary.top(), corners[0], corners[1], outputWidth, source.cols(), true);
        Point[] right = sampleVertical(boundary.right(), corners[1], corners[2], outputHeight, source.rows(), false);
        Point[] bottom = sampleHorizontal(boundary.bottom(), corners[3], corners[2], outputWidth, source.cols(), false);
        Point[] left = sampleVertical(boundary.left(), corners[0], corners[3], outputHeight, source.rows(), true);
        Mat mapX = new Mat(outputHeight, outputWidth, CvType.CV_32FC1);
        Mat mapY = new Mat(outputHeight, outputWidth, CvType.CV_32FC1);
        Mat result = new Mat();
        boolean transferred = false;
        float[] mapXRow = new float[outputWidth];
        float[] mapYRow = new float[outputWidth];
        try {
            for (int row = 0; row < outputHeight; row++) {
                double v = (double) row / Math.max(1, outputHeight - 1);
                for (int column = 0; column < outputWidth; column++) {
                    double u = (double) column / Math.max(1, outputWidth - 1);
                    Point topPoint = top[column];
                    Point bottomPoint = bottom[column];
                    Point leftPoint = left[row];
                    Point rightPoint = right[row];
                    double bilinearX = (1 - u) * (1 - v) * corners[0].x
                            + u * (1 - v) * corners[1].x
                            + u * v * corners[2].x
                            + (1 - u) * v * corners[3].x;
                    double bilinearY = (1 - u) * (1 - v) * corners[0].y
                            + u * (1 - v) * corners[1].y
                            + u * v * corners[2].y
                            + (1 - u) * v * corners[3].y;
                    mapXRow[column] = (float) ((1 - v) * topPoint.x + v * bottomPoint.x
                            + (1 - u) * leftPoint.x + u * rightPoint.x - bilinearX);
                    mapYRow[column] = (float) ((1 - v) * topPoint.y + v * bottomPoint.y
                            + (1 - u) * leftPoint.y + u * rightPoint.y - bilinearY);
                }
                mapX.put(row, 0, mapXRow);
                mapY.put(row, 0, mapYRow);
            }
            Imgproc.remap(
                    source, result, mapX, mapY, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE,
                    new org.opencv.core.Scalar(0, 0, 0));
            transferred = true;
            return result;
        } finally {
            mapX.release();
            mapY.release();
            if (!transferred) {
                result.release();
            }
        }
    }

    private static Point[] sampleHorizontal(
            EdgeBoundary edge, Point start, Point end, int count, int sourceWidth, boolean top) {
        Point[] points = new Point[count];
        for (int index = 0; index < count; index++) {
            double parameter = (double) index / Math.max(1, count - 1);
            double x = start.x + (end.x - start.x) * parameter;
            double offset = edge.evaluate(clamp(x / (sourceWidth - 1)));
            double y = top ? offset : edge.sourceHeight() - 1 - offset;
            points[index] = new Point(x, y);
        }
        return points;
    }

    private static Point[] sampleVertical(
            EdgeBoundary edge, Point start, Point end, int count, int sourceHeight, boolean left) {
        Point[] points = new Point[count];
        for (int index = 0; index < count; index++) {
            double parameter = (double) index / Math.max(1, count - 1);
            double y = start.y + (end.y - start.y) * parameter;
            double offset = edge.evaluate(clamp(y / (sourceHeight - 1)));
            double x = left ? offset : edge.sourceWidth() - 1 - offset;
            points[index] = new Point(x, y);
        }
        return points;
    }

    private static int countReliable(EdgeBoundary... edges) {
        int count = 0;
        for (EdgeBoundary edge : edges) {
            if (edge.reliable()) {
                count++;
            }
        }
        return count;
    }

    private static double clamp(double value) {
        return Math.max(0, Math.min(1, value));
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }

    private enum Side {
        TOP,
        RIGHT,
        BOTTOM,
        LEFT
    }

    private record Polynomial(double[] coefficients, double medianResidual) {
        double evaluate(double parameter) {
            return CurvedReferenceRectifier.evaluate(coefficients, clamp(parameter));
        }

        boolean isBounded(int maximum, double start, double end) {
            for (int index = 0; index <= 20; index++) {
                double parameter = start + (end - start) * index / 20.0;
                double value = evaluate(parameter);
                if (value < -20 || value > maximum + 20) {
                    return false;
                }
            }
            return true;
        }
    }

    private record EdgeBoundary(
            Polynomial fit, boolean reliable, int sourceWidth, int sourceHeight, int maximumInset) {
        double evaluate(double parameter) {
            return fit == null ? 0 : Math.max(0, Math.min(maximumInset, fit.evaluate(parameter)));
        }
    }

    private record ArtworkBoundary(
            EdgeBoundary top,
            EdgeBoundary right,
            EdgeBoundary bottom,
            EdgeBoundary left,
            Point topLeft,
            Point topRight,
            Point bottomRight,
            Point bottomLeft,
            boolean reliable,
            int reliableEdges) {
    }

    public record Result(Mat image, boolean dewarped, int reliableEdges) {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2",
                justification = "The rectified native Mat is transferred to the result's caller, which owns and releases it.")
        public Result {
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP",
                justification = "The rectified native Mat is transferred to the result's caller, which must release it.")
        public Mat image() {
            return image;
        }
    }
}
