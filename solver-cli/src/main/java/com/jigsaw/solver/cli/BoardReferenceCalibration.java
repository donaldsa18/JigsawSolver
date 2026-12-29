package com.jigsaw.solver.cli;

import org.opencv.core.Core;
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

    private BoardReferenceCalibration() {
    }

    static Result correct(Mat board, Mat foregroundRgba, Mat reference) {
        validate(board, foregroundRgba, reference);
        BoardSlotMatcher.Registration registration = BoardSlotMatcher.registerReference(board, reference);
        Mat alignedReference = registration.alignedReference();
        if (!registration.colorAvailable()) {
            alignedReference.release();
            return new Result(false, null, registration.note(), new double[0], new double[0]);
        }

        Mat alpha = new Mat();
        try {
            Core.extractChannel(foregroundRgba, alpha, 3);
            ColorEstimate estimate = estimateAffineColorTransform(board, alignedReference, alpha);
            if (!estimate.reliable()) {
                return new Result(
                        false, null, estimate.note(), estimate.gains(), estimate.biases());
            }

            applyAffineColorTransform(alignedReference, estimate.gains(), estimate.biases());
            Mat transferredReference = alignedReference;
            alignedReference = null;
            return new Result(
                    true,
                    transferredReference,
                    registration.note() + " Applied BGR color gains " + Arrays.toString(estimate.gains())
                            + " and biases " + Arrays.toString(estimate.biases()) + ".",
                    estimate.gains(),
                    estimate.biases());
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
        for (int pixel = 0; pixel < pixels; pixel++) {
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                int transformed = (int) Math.round(
                        gains[channel] * (imageBytes[offset + channel] & 0xff) + biases[channel]);
                imageBytes[offset + channel] = (byte) clampToByte(transformed);
            }
        }
        image.put(0, 0, imageBytes);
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
            double[] colorBiases) {
    }
}
