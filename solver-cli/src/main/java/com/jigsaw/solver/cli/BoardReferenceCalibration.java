package com.jigsaw.solver.cli;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.Arrays;

final class BoardReferenceCalibration {
    private static final int COLOR_SAMPLE_MAXIMUM_DIMENSION = 1200;
    private static final int MINIMUM_COLOR_SAMPLES = 100;
    private static final int MAXIMUM_COLOR_SHIFT = 45;
    private static final int MAXIMUM_MEDIAN_COLOR_ERROR = 40;

    private BoardReferenceCalibration() {
    }

    static Result correct(Mat board, Mat foregroundRgba, Mat reference) {
        validate(board, foregroundRgba, reference);
        BoardSlotMatcher.Registration registration = BoardSlotMatcher.registerReference(board, reference);
        Mat alignedReference = registration.alignedReference();
        if (!registration.colorAvailable()) {
            alignedReference.release();
            return new Result(false, null, registration.note(), new int[0]);
        }

        Mat alpha = new Mat();
        try {
            Core.extractChannel(foregroundRgba, alpha, 3);
            ColorEstimate estimate = estimateColorShift(board, alignedReference, alpha);
            if (!estimate.reliable()) {
                return new Result(false, null, estimate.note(), estimate.shift());
            }

            Core.add(alignedReference, new Scalar(
                    estimate.shift()[0], estimate.shift()[1], estimate.shift()[2]), alignedReference);
            Mat transferredReference = alignedReference;
            alignedReference = null;
            return new Result(
                    true,
                    transferredReference,
                    registration.note() + " Applied board color shifts " + Arrays.toString(estimate.shift())
                            + ".",
                    estimate.shift());
        } finally {
            if (alignedReference != null) {
                alignedReference.release();
            }
            alpha.release();
        }
    }

    private static ColorEstimate estimateColorShift(Mat board, Mat alignedReference, Mat alpha) {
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
            boardSmall.get(0, 0, boardBytes);
            referenceSmall.get(0, 0, referenceBytes);
            alphaSmall.get(0, 0, alphaBytes);

            int[] shifts = new int[3];
            int[][] channelDifferences = {new int[pixels], new int[pixels], new int[pixels]};
            int sampleCount = 0;
            for (int pixel = 0; pixel < pixels; pixel++) {
                if ((alphaBytes[pixel] & 0xff) < 200) {
                    continue;
                }
                int offset = pixel * 3;
                if (isEmptyReference(referenceBytes, offset)) {
                    continue;
                }
                for (int channel = 0; channel < 3; channel++) {
                    channelDifferences[channel][sampleCount] =
                            (boardBytes[offset + channel] & 0xff) - (referenceBytes[offset + channel] & 0xff);
                }
                sampleCount++;
            }
            if (sampleCount < MINIMUM_COLOR_SAMPLES) {
                return ColorEstimate.failure("Too few overlapping puzzle pixels for color correction.");
            }
            for (int channel = 0; channel < 3; channel++) {
                int[] sortedDifferences = Arrays.copyOf(channelDifferences[channel], sampleCount);
                Arrays.sort(sortedDifferences);
                shifts[channel] = median(sortedDifferences, sampleCount);
                if (Math.abs(shifts[channel]) > MAXIMUM_COLOR_SHIFT) {
                    return ColorEstimate.failure("Board/reference color difference is too large to correct safely.");
                }
            }

            int[] errors = new int[sampleCount];
            for (int sample = 0; sample < sampleCount; sample++) {
                errors[sample] = (Math.abs(channelDifferences[0][sample] - shifts[0])
                        + Math.abs(channelDifferences[1][sample] - shifts[1])
                        + Math.abs(channelDifferences[2][sample] - shifts[2])) / 3;
            }
            Arrays.sort(errors);
            int medianError = median(errors, sampleCount);
            if (medianError > MAXIMUM_MEDIAN_COLOR_ERROR) {
                return ColorEstimate.failure("Board/reference pixels do not align closely enough for correction.");
            }
            return new ColorEstimate(true, shifts, medianError, "");
        } finally {
            boardSmall.release();
            referenceSmall.release();
            alphaSmall.release();
        }
    }

    private static boolean isEmptyReference(byte[] image, int offset) {
        return (image[offset] & 0xff) <= 3
                && (image[offset + 1] & 0xff) <= 3
                && (image[offset + 2] & 0xff) <= 3;
    }

    private static int median(int[] sorted, int count) {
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

    private record ColorEstimate(boolean reliable, int[] shift, int medianError, String note) {
        static ColorEstimate failure(String note) {
            return new ColorEstimate(false, new int[0], Integer.MAX_VALUE, note);
        }
    }

    record Result(
            boolean reliable,
            Mat correctedReference,
            String note,
            int[] colorShift) {
    }
}
