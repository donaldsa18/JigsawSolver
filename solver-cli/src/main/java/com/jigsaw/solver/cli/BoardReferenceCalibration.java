package com.jigsaw.solver.cli;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.Arrays;

final class BoardReferenceCalibration {
    private static final int COLOR_SAMPLE_MAXIMUM_DIMENSION = 1200;
    private static final int MINIMUM_COLOR_SAMPLES = 100;
    private static final int MAXIMUM_MEDIAN_COLOR_ERROR = 40;
    private static final int MAXIMUM_COLOR_BIAS = 45;
    private static final double MINIMUM_COLOR_GAIN = 0.25;
    private static final double MAXIMUM_COLOR_GAIN = 2.0;
    private static final int ROBUST_FIT_ITERATIONS = 5;
    private static final double FIT_RETAINED_FRACTION = 0.8;
    private static final int SPATIAL_TILE_COUNT = 8;
    private static final int LAB_CORRECTION_ROW_CHUNK_SIZE = 64;
    private static final double MINIMUM_SPATIAL_VALIDATION_IMPROVEMENT = 0.01;

    private BoardReferenceCalibration() {
    }

    static Result correct(Mat board, Mat foregroundRgba, Mat reference) {
        validate(board, foregroundRgba, reference);
        BoardSlotMatcher.Registration registration = BoardSlotMatcher.registerReference(board, reference);
        Mat alignedReference = registration.alignedReference();
        if (!registration.colorAvailable()) {
            alignedReference.release();
            return new Result(false, null, registration.note(), new double[0], new double[0], false);
        }

        Mat alpha = new Mat();
        try {
            Core.extractChannel(foregroundRgba, alpha, 3);
            ColorEstimate estimate = estimateAffineColorTransform(board, alignedReference, alpha);
            if (!estimate.reliable()) {
                return new Result(
                        false, null, estimate.note(), estimate.gains(), estimate.biases(), false);
            }

            SpatialEstimate spatialEstimate = estimateSpatialLabResidual(
                    board, alignedReference, alpha, estimate.gains(), estimate.biases());
            applyAffineColorTransform(alignedReference, estimate.gains(), estimate.biases());
            if (spatialEstimate.applied()) {
                applySpatialLabCorrection(alignedReference, spatialEstimate.coefficients());
            }
            Mat transferredReference = alignedReference;
            alignedReference = null;
            return new Result(
                    true,
                    transferredReference,
                    registration.note() + " Applied BGR color gains " + Arrays.toString(estimate.gains())
                            + " and biases " + Arrays.toString(estimate.biases()) + ". "
                            + spatialEstimate.note(),
                    estimate.gains(),
                    estimate.biases(),
                    spatialEstimate.applied());
        } finally {
            if (alignedReference != null) {
                alignedReference.release();
            }
            alpha.release();
        }
    }

    private static ColorEstimate estimateAffineColorTransform(Mat board, Mat alignedReference, Mat alpha) {
        double scale = Math.min(1, (double) COLOR_SAMPLE_MAXIMUM_DIMENSION
                / Math.max(board.cols(), board.rows()));
        Size sampleSize = new Size(
                Math.max(1, Math.round(board.cols() * scale)),
                Math.max(1, Math.round(board.rows() * scale)));
        Mat boardSmall = new Mat();
        Mat referenceSmall = new Mat();
        Mat alphaSmall = new Mat();
        try {
            Imgproc.resize(board, boardSmall, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(alignedReference, referenceSmall, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(alpha, alphaSmall, sampleSize, 0, 0, Imgproc.INTER_NEAREST);
            int pixels = (int) (boardSmall.total());
            byte[] boardBytes = new byte[pixels * 3];
            byte[] referenceBytes = new byte[pixels * 3];
            byte[] alphaBytes = new byte[pixels];
            int[] sampleOffsets = new int[pixels];
            boardSmall.get(0, 0, boardBytes);
            referenceSmall.get(0, 0, referenceBytes);
            alphaSmall.get(0, 0, alphaBytes);

            double[] gains = new double[3];
            double[] biases = new double[3];
            int sampleCount = 0;
            for (int pixel = 0; pixel < pixels; pixel++) {
                if ((alphaBytes[pixel] & 0xff) < 200) {
                    continue;
                }
                int offset = pixel * 3;
                if (isEmptyReference(referenceBytes, offset)) {
                    continue;
                }
                sampleOffsets[sampleCount++] = offset;
            }
            if (sampleCount < MINIMUM_COLOR_SAMPLES) {
                return ColorEstimate.failure("Too few overlapping puzzle pixels for affine color correction.");
            }
            for (int channel = 0; channel < 3; channel++) {
                AffineFit fit = fitRobustAffine(
                        boardBytes, referenceBytes, sampleOffsets, sampleCount, channel);
                if (fit == null || !Double.isFinite(fit.gain()) || !Double.isFinite(fit.bias())
                        || fit.gain() < MINIMUM_COLOR_GAIN || fit.gain() > MAXIMUM_COLOR_GAIN
                        || Math.abs(fit.bias()) > MAXIMUM_COLOR_BIAS) {
                    return ColorEstimate.failure("Could not estimate a safe affine color transform.");
                }
                gains[channel] = fit.gain();
                biases[channel] = fit.bias();
            }

            double[] errors = new double[sampleCount];
            for (int sample = 0; sample < sampleCount; sample++) {
                int offset = sampleOffsets[sample];
                double pixelError = 0;
                for (int channel = 0; channel < 3; channel++) {
                    int expected = boardBytes[offset + channel] & 0xff;
                    int actual = clampToByte(Math.round(
                            gains[channel] * (referenceBytes[offset + channel] & 0xff) + biases[channel]));
                    pixelError += Math.abs(expected - actual);
                }
                errors[sample] = pixelError / 3;
            }
            Arrays.sort(errors);
            double medianError = median(errors, sampleCount);
            if (medianError > MAXIMUM_MEDIAN_COLOR_ERROR) {
                return ColorEstimate.failure("Board/reference pixels do not align closely enough for correction.");
            }
            return new ColorEstimate(true, gains, biases, medianError, "");
        } finally {
            boardSmall.release();
            referenceSmall.release();
            alphaSmall.release();
        }
    }

    private static AffineFit fitRobustAffine(
            byte[] board,
            byte[] reference,
            int[] sampleOffsets,
            int sampleCount,
            int channel) {
        AffineFit fit = fitAffine(board, reference, sampleOffsets, sampleCount, channel,
                null, Double.POSITIVE_INFINITY);
        if (fit == null) {
            return null;
        }

        for (int iteration = 0; iteration < ROBUST_FIT_ITERATIONS; iteration++) {
            double[] residuals = new double[sampleCount];
            for (int sample = 0; sample < sampleCount; sample++) {
                int offset = sampleOffsets[sample];
                double observed = board[offset + channel] & 0xff;
                double predicted = fit.gain() * (reference[offset + channel] & 0xff) + fit.bias();
                residuals[sample] = Math.abs(observed - predicted);
            }
            Arrays.sort(residuals);
            int percentileIndex = Math.min(
                    sampleCount - 1, (int) Math.floor(FIT_RETAINED_FRACTION * sampleCount));
            fit = fitAffine(
                    board,
                    reference,
                    sampleOffsets,
                    sampleCount,
                    channel,
                    fit,
                    residuals[percentileIndex]);
            if (fit == null) {
                return null;
            }
        }
        return fit;
    }

    private static AffineFit fitAffine(
            byte[] board,
            byte[] reference,
            int[] sampleOffsets,
            int sampleCount,
            int channel,
            AffineFit previousFit,
            double maximumResidual) {
        int retained = 0;
        double sumReference = 0;
        double sumBoard = 0;
        double sumReferenceSquared = 0;
        double sumReferenceBoard = 0;
        for (int sample = 0; sample < sampleCount; sample++) {
            int offset = sampleOffsets[sample];
            double source = reference[offset + channel] & 0xff;
            double target = board[offset + channel] & 0xff;
            if (previousFit != null) {
                double residual = Math.abs(
                        target - (previousFit.gain() * source + previousFit.bias()));
                if (residual > maximumResidual) {
                    continue;
                }
            }
            retained++;
            sumReference += source;
            sumBoard += target;
            sumReferenceSquared += source * source;
            sumReferenceBoard += source * target;
        }
        if (retained < MINIMUM_COLOR_SAMPLES) {
            return null;
        }

        double denominator = retained * sumReferenceSquared - sumReference * sumReference;
        if (denominator <= 0) {
            return null;
        }
        double gain = (retained * sumReferenceBoard - sumReference * sumBoard) / denominator;
        double bias = (sumBoard - gain * sumReference) / retained;
        return new AffineFit(gain, bias);
    }

    private static void applyAffineColorTransform(Mat image, double[] gains, double[] biases) {
        int pixels = Math.toIntExact(image.total());
        byte[] imageBytes = new byte[pixels * 3];
        image.get(0, 0, imageBytes);
        applyAffineColorTransform(imageBytes, gains, biases);
        image.put(0, 0, imageBytes);
    }

    private static void applyAffineColorTransform(byte[] imageBytes, double[] gains, double[] biases) {
        int pixels = imageBytes.length / 3;
        for (int pixel = 0; pixel < pixels; pixel++) {
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                int transformed = (int) Math.round(
                        gains[channel] * (imageBytes[offset + channel] & 0xff) + biases[channel]);
                imageBytes[offset + channel] = (byte) clampToByte(transformed);
            }
        }
    }

    private static SpatialEstimate estimateSpatialLabResidual(
            Mat board,
            Mat rawReference,
            Mat alpha,
            double[] gains,
            double[] biases) {
        double scale = Math.min(1, (double) COLOR_SAMPLE_MAXIMUM_DIMENSION
                / Math.max(board.cols(), board.rows()));
        Size sampleSize = new Size(
                Math.max(1, Math.round(board.cols() * scale)),
                Math.max(1, Math.round(board.rows() * scale)));
        Mat boardSmall = new Mat();
        Mat referenceSmall = new Mat();
        Mat alphaSmall = new Mat();
        try {
            Imgproc.resize(board, boardSmall, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(rawReference, referenceSmall, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(alpha, alphaSmall, sampleSize, 0, 0, Imgproc.INTER_NEAREST);
            int rows = boardSmall.rows();
            int columns = boardSmall.cols();
            int pixels = Math.toIntExact(boardSmall.total());
            byte[] boardBytes = new byte[pixels * 3];
            byte[] referenceBytes = new byte[pixels * 3];
            byte[] alphaBytes = new byte[pixels];
            boardSmall.get(0, 0, boardBytes);
            referenceSmall.get(0, 0, referenceBytes);
            alphaSmall.get(0, 0, alphaBytes);

            int[] validPixels = new int[pixels];
            int validCount = 0;
            for (int pixel = 0; pixel < pixels; pixel++) {
                int offset = pixel * 3;
                if ((alphaBytes[pixel] & 0xff) >= 200 && !isEmptyReference(referenceBytes, offset)) {
                    validPixels[validCount++] = pixel;
                }
            }
            if (validCount < MINIMUM_COLOR_SAMPLES) {
                return SpatialEstimate.notApplied(
                        "Skipped the spatial Lab residual: too few overlapping foreground pixels.");
            }
            validPixels = Arrays.copyOf(validPixels, validCount);

            applyAffineColorTransform(referenceBytes, gains, biases);
            float[] boardLab = convertBgrToLab(boardBytes, rows, columns);
            float[] referenceLab = convertBgrToLab(referenceBytes, rows, columns);
            PixelSplit split = splitSpatialPixels(validPixels, rows, columns);
            if (split.training().length < MINIMUM_COLOR_SAMPLES
                    || split.evaluation().length < MINIMUM_COLOR_SAMPLES) {
                return SpatialEstimate.notApplied(
                        "Skipped the spatial Lab residual: insufficient spatial coverage to validate it.");
            }

            double[][] validationCoefficients = fitRobustSpatialResidual(
                    boardLab, referenceLab, split.training(), rows, columns);
            if (validationCoefficients == null) {
                return SpatialEstimate.notApplied(
                        "Skipped the spatial Lab residual: the training region was not spatially stable.");
            }
            double baselineError = meanLabResidualSquared(
                    boardLab, referenceLab, split.evaluation(), rows, columns, null);
            double correctedError = meanLabResidualSquared(
                    boardLab, referenceLab, split.evaluation(), rows, columns, validationCoefficients);
            if (!Double.isFinite(correctedError)
                    || correctedError >= baselineError * (1 - MINIMUM_SPATIAL_VALIDATION_IMPROVEMENT)) {
                return SpatialEstimate.notApplied(
                        "Skipped the spatial Lab residual: it did not improve held-out foreground pixels.");
            }

            double[][] coefficients = fitRobustSpatialResidual(
                    boardLab, referenceLab, validPixels, rows, columns);
            if (coefficients == null) {
                return SpatialEstimate.notApplied(
                        "Skipped the spatial Lab residual: the full-region fit was unreliable.");
            }
            return SpatialEstimate.applied(coefficients);
        } finally {
            alphaSmall.release();
            referenceSmall.release();
            boardSmall.release();
        }
    }

    private static PixelSplit splitSpatialPixels(int[] validPixels, int rows, int columns) {
        int[] training = new int[validPixels.length];
        int[] evaluation = new int[validPixels.length];
        int trainingCount = 0;
        int evaluationCount = 0;
        for (int pixel : validPixels) {
            int x = pixel % columns;
            int y = pixel / columns;
            int tileX = Math.min(SPATIAL_TILE_COUNT - 1, x * SPATIAL_TILE_COUNT / columns);
            int tileY = Math.min(SPATIAL_TILE_COUNT - 1, y * SPATIAL_TILE_COUNT / rows);
            if ((tileX + tileY) % 2 == 0) {
                training[trainingCount++] = pixel;
            } else {
                evaluation[evaluationCount++] = pixel;
            }
        }
        return new PixelSplit(
                Arrays.copyOf(training, trainingCount),
                Arrays.copyOf(evaluation, evaluationCount));
    }

    private static double[][] fitRobustSpatialResidual(
            float[] boardLab,
            float[] referenceLab,
            int[] pixels,
            int rows,
            int columns) {
        int[] activePixels = pixels.clone();
        double[][] coefficients = null;
        for (int iteration = 0; iteration < ROBUST_FIT_ITERATIONS; iteration++) {
            coefficients = fitSpatialResidual(boardLab, referenceLab, activePixels, rows, columns);
            if (coefficients == null) {
                return null;
            }
            if (iteration == ROBUST_FIT_ITERATIONS - 1) {
                break;
            }

            double[] residuals = new double[activePixels.length];
            double[] basis = new double[6];
            for (int sample = 0; sample < activePixels.length; sample++) {
                int pixel = activePixels[sample];
                fillSpatialBasis(pixel, rows, columns, basis);
                double squaredError = 0;
                int offset = pixel * 3;
                for (int channel = 0; channel < 3; channel++) {
                    double observed = boardLab[offset + channel] - referenceLab[offset + channel];
                    double difference = observed - dot(coefficients[channel], basis);
                    squaredError += difference * difference;
                }
                residuals[sample] = Math.sqrt(squaredError);
            }
            double[] sortedResiduals = residuals.clone();
            Arrays.sort(sortedResiduals);
            double cutoff = sortedResiduals[Math.min(
                    sortedResiduals.length - 1,
                    (int) (FIT_RETAINED_FRACTION * sortedResiduals.length))];
            int retained = 0;
            for (double residual : residuals) {
                if (residual <= cutoff) {
                    retained++;
                }
            }
            if (retained < MINIMUM_COLOR_SAMPLES) {
                return null;
            }
            int[] trimmedPixels = new int[retained];
            int output = 0;
            for (int sample = 0; sample < activePixels.length; sample++) {
                if (residuals[sample] <= cutoff) {
                    trimmedPixels[output++] = activePixels[sample];
                }
            }
            activePixels = trimmedPixels;
        }
        return coefficients;
    }

    private static double[][] fitSpatialResidual(
            float[] boardLab,
            float[] referenceLab,
            int[] pixels,
            int rows,
            int columns) {
        double[][] coefficients = new double[3][6];
        double[][] normal = new double[6][6];
        double[][] right = new double[3][6];
        double[] basis = new double[6];
        for (int pixel : pixels) {
            fillSpatialBasis(pixel, rows, columns, basis);
            int offset = pixel * 3;
            for (int row = 0; row < basis.length; row++) {
                for (int channel = 0; channel < 3; channel++) {
                    right[channel][row] += basis[row]
                            * (boardLab[offset + channel] - referenceLab[offset + channel]);
                }
                for (int column = 0; column < basis.length; column++) {
                    normal[row][column] += basis[row] * basis[column];
                }
            }
        }
        for (int channel = 0; channel < 3; channel++) {
            double[] channelCoefficients = solveLinearSystem(normal, right[channel]);
            if (channelCoefficients == null) {
                return null;
            }
            coefficients[channel] = channelCoefficients;
            for (double coefficient : coefficients[channel]) {
                if (!Double.isFinite(coefficient)) {
                    return null;
                }
            }
        }
        return coefficients;
    }

    private static double meanLabResidualSquared(
            float[] boardLab,
            float[] referenceLab,
            int[] pixels,
            int rows,
            int columns,
            double[][] coefficients) {
        double sum = 0;
        double[] basis = coefficients == null ? null : new double[6];
        for (int pixel : pixels) {
            int offset = pixel * 3;
            if (coefficients != null) {
                fillSpatialBasis(pixel, rows, columns, basis);
            }
            for (int channel = 0; channel < 3; channel++) {
                double residual = boardLab[offset + channel] - referenceLab[offset + channel];
                if (coefficients != null) {
                    residual -= dot(coefficients[channel], basis);
                }
                sum += residual * residual;
            }
        }
        return sum / pixels.length;
    }

    private static float[] convertBgrToLab(byte[] bgrBytes, int rows, int columns) {
        Mat bgr = new Mat(rows, columns, CvType.CV_8UC3);
        Mat bgrFloat = new Mat();
        Mat lab = new Mat();
        try {
            bgr.put(0, 0, bgrBytes);
            bgr.convertTo(bgrFloat, CvType.CV_32FC3, 1.0 / 255.0);
            Imgproc.cvtColor(bgrFloat, lab, Imgproc.COLOR_BGR2Lab);
            float[] result = new float[rows * columns * 3];
            lab.get(0, 0, result);
            return result;
        } finally {
            lab.release();
            bgrFloat.release();
            bgr.release();
        }
    }

    private static void applySpatialLabCorrection(Mat image, double[][] coefficients) {
        int rows = image.rows();
        int columns = image.cols();
        for (int firstRow = 0; firstRow < rows; firstRow += LAB_CORRECTION_ROW_CHUNK_SIZE) {
            int lastRow = Math.min(rows, firstRow + LAB_CORRECTION_ROW_CHUNK_SIZE);
            Mat imageRows = image.rowRange(firstRow, lastRow);
            Mat bgrFloat = new Mat();
            Mat lab = new Mat();
            Mat correctedBgrFloat = new Mat();
            Mat correctedBgr = new Mat();
            try {
                imageRows.convertTo(bgrFloat, CvType.CV_32FC3, 1.0 / 255.0);
                Imgproc.cvtColor(bgrFloat, lab, Imgproc.COLOR_BGR2Lab);
                float[] labValues = new float[(lastRow - firstRow) * columns * 3];
                lab.get(0, 0, labValues);
                for (int y = firstRow; y < lastRow; y++) {
                    double normalizedY = 2.0 * y / Math.max(1, rows - 1) - 1;
                    for (int x = 0; x < columns; x++) {
                        double normalizedX = 2.0 * x / Math.max(1, columns - 1) - 1;
                        int offset = ((y - firstRow) * columns + x) * 3;
                        for (int channel = 0; channel < 3; channel++) {
                            labValues[offset + channel] += (float) evaluateSpatialCorrection(
                                    coefficients[channel], normalizedX, normalizedY);
                        }
                    }
                }
                lab.put(0, 0, labValues);
                Imgproc.cvtColor(lab, correctedBgrFloat, Imgproc.COLOR_Lab2BGR);
                correctedBgrFloat.convertTo(correctedBgr, CvType.CV_8UC3, 255);
                correctedBgr.copyTo(imageRows);
            } finally {
                correctedBgr.release();
                correctedBgrFloat.release();
                lab.release();
                bgrFloat.release();
                imageRows.release();
            }
        }
    }

    private static void fillSpatialBasis(
            int pixel,
            int rows,
            int columns,
            double[] basis) {
        double normalizedX = 2.0 * (pixel % columns) / Math.max(1, columns - 1) - 1;
        double normalizedY = 2.0 * (pixel / columns) / Math.max(1, rows - 1) - 1;
        fillSpatialBasis(normalizedX, normalizedY, basis);
    }

    private static void fillSpatialBasis(double normalizedX, double normalizedY, double[] basis) {
        basis[0] = 1;
        basis[1] = normalizedX;
        basis[2] = normalizedY;
        basis[3] = normalizedX * normalizedX;
        basis[4] = normalizedX * normalizedY;
        basis[5] = normalizedY * normalizedY;
    }

    private static double evaluateSpatialCorrection(
            double[] coefficients,
            double normalizedX,
            double normalizedY) {
        return coefficients[0]
                + coefficients[1] * normalizedX
                + coefficients[2] * normalizedY
                + coefficients[3] * normalizedX * normalizedX
                + coefficients[4] * normalizedX * normalizedY
                + coefficients[5] * normalizedY * normalizedY;
    }

    private static double[] solveLinearSystem(double[][] matrix, double[] vector) {
        int size = vector.length;
        double[][] augmented = new double[size][size + 1];
        for (int row = 0; row < size; row++) {
            System.arraycopy(matrix[row], 0, augmented[row], 0, size);
            augmented[row][size] = vector[row];
        }
        for (int column = 0; column < size; column++) {
            int pivot = column;
            for (int row = column + 1; row < size; row++) {
                if (Math.abs(augmented[row][column]) > Math.abs(augmented[pivot][column])) {
                    pivot = row;
                }
            }
            if (Math.abs(augmented[pivot][column]) < 1e-10) {
                return null;
            }
            double[] swap = augmented[column];
            augmented[column] = augmented[pivot];
            augmented[pivot] = swap;
            double divisor = augmented[column][column];
            for (int index = column; index <= size; index++) {
                augmented[column][index] /= divisor;
            }
            for (int row = 0; row < size; row++) {
                if (row == column) {
                    continue;
                }
                double factor = augmented[row][column];
                for (int index = column; index <= size; index++) {
                    augmented[row][index] -= factor * augmented[column][index];
                }
            }
        }
        double[] result = new double[size];
        for (int row = 0; row < size; row++) {
            result[row] = augmented[row][size];
        }
        return result;
    }

    private static double dot(double[] left, double[] right) {
        double result = 0;
        for (int index = 0; index < left.length; index++) {
            result += left[index] * right[index];
        }
        return result;
    }

    private static int clampToByte(long value) {
        return (int) Math.max(0, Math.min(255, value));
    }

    private static boolean isEmptyReference(byte[] image, int offset) {
        return (image[offset] & 0xff) <= 3
                && (image[offset + 1] & 0xff) <= 3
                && (image[offset + 2] & 0xff) <= 3;
    }

    private static double median(double[] sorted, int count) {
        int middle = count / 2;
        return count % 2 == 0 ? (sorted[middle - 1] + sorted[middle]) / 2 : sorted[middle];
    }

    private static void validate(Mat board, Mat foregroundRgba, Mat reference) {
        if (board == null || board.empty() || board.channels() != 3
                || foregroundRgba == null || foregroundRgba.empty() || foregroundRgba.channels() != 4
                || foregroundRgba.cols() != board.cols() || foregroundRgba.rows() != board.rows()
                || reference == null || reference.empty() || reference.channels() != 3) {
            throw new IllegalArgumentException(
                    "Board/reference correction requires a color board, matching RGBA foreground, and color reference.");
        }
    }

    private record AffineFit(double gain, double bias) {
    }

    private record PixelSplit(int[] training, int[] evaluation) {
    }

    private record SpatialEstimate(boolean applied, double[][] coefficients, String note) {
        static SpatialEstimate applied(double[][] coefficients) {
            return new SpatialEstimate(true, coefficients, "Applied robust smooth spatial Lab residual.");
        }

        static SpatialEstimate notApplied(String note) {
            return new SpatialEstimate(false, new double[0][0], note);
        }
    }

    private record ColorEstimate(
            boolean reliable,
            double[] gains,
            double[] biases,
            double medianError,
            String note) {
        static ColorEstimate failure(String note) {
            return new ColorEstimate(false, new double[0], new double[0], Double.POSITIVE_INFINITY, note);
        }
    }

    record Result(
            boolean reliable,
            Mat correctedReference,
            String note,
            double[] colorGains,
            double[] colorBiases,
            boolean spatialApplied) {
    }
}
