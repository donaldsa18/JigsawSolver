package com.jigsaw.solver.image.internal.reference;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.IntStream;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.ImmutableJsonValues;
import com.jigsaw.solver.image.internal.opencv.ParallelBlur;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/**
 * Aligns the reference artwork to the board (homography, then optical flow), matches its Lab color distribution
 * to the visible board pixels and follows uneven board lighting.
 * Quantile matching is used instead of a per-pixel regression because the reference is softer than the board and
 * not perfectly aligned, which makes regression fits pull colors toward a muted average.
 */
public final class BoardReferenceCalibration {
    private static final int COLOR_SAMPLE_MAXIMUM_DIMENSION = 1200;
    private static final int MINIMUM_COLOR_SAMPLES = 100;
    private static final int MAXIMUM_MEDIAN_COLOR_ERROR = 40;
    private static final int LAB_CORRECTION_ROW_CHUNK_SIZE = 64;
    private static final int LAB_CORRECTION_PIXEL_CHUNK_SIZE = 8192;
    private static final float MAXIMUM_LIGHTNESS_RESIDUAL = 20;

    private BoardReferenceCalibration() {
    }

    public static Result correct(Mat board, Mat foregroundRgba, Mat reference) {
        return correct(board, foregroundRgba, reference, null);
    }

    public static Result correct(Mat board, Mat foregroundRgba, Mat reference, Mat occlusionMask) {
        validate(board, foregroundRgba, reference);
        if (occlusionMask != null && (occlusionMask.empty() || occlusionMask.type() != CvType.CV_8UC1
                || occlusionMask.rows() != board.rows() || occlusionMask.cols() != board.cols())) {
            throw new IllegalArgumentException("Reference calibration requires a board-sized 8-bit occlusion mask.");
        }
        ReferenceRegistration.Registration registration = ReferenceRegistration.registerReference(
                board, reference, occlusionMask);
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("registration", registration.metrics());
        metrics.put("validationProtocol", "8x8 spatial tiles; one quarter held out from color and lightness fitting; "
                + "pre-flow validation is independent of optical flow, which uses all foreground pixels");
        metrics.put("referenceCoverageRule",
                "Reference pixels with all BGR channels at most 3 are conservatively excluded as unknown, "
                        + "including legitimate near-black artwork; this is not an exact warp-validity mask.");
        metrics.put("limits", Map.of("minimumOverlapFraction", 0.05, "minimumOccupiedGridCells", 8,
                "minimumOccupiedRowsAndColumns", 3, "minimumSamplesPerSplit", MINIMUM_COLOR_SAMPLES,
                "maximumHeldOutMedianLabError", MAXIMUM_MEDIAN_COLOR_ERROR));
        Mat alignedReference = registration.alignedReference();
        if (!registration.colorAvailable()) {
            alignedReference.release();
            return new Result(false, null, registration.note(), metrics);
        }

        Mat alpha = new Mat();
        Mat boardSample = new Mat();
        Mat foregroundSample = new Mat();
        Mat referenceSample = new Mat();
        Mat flowAligned = null;
        Mat lightness = null;
        boolean transferred = false;
        try {
            Core.extractChannel(foregroundRgba, alpha, 3);
            double scale = Math.min(1,
                    (double) COLOR_SAMPLE_MAXIMUM_DIMENSION / Math.max(board.cols(), board.rows()));
            Size sampleSize = new Size(
                    Math.max(1, Math.round(board.cols() * scale)),
                    Math.max(1, Math.round(board.rows() * scale)));
            Imgproc.resize(board, boardSample, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(alpha, foregroundSample, sampleSize, 0, 0, Imgproc.INTER_NEAREST);
            Imgproc.threshold(foregroundSample, foregroundSample, 254, 255, Imgproc.THRESH_BINARY);

            Imgproc.resize(alignedReference, referenceSample, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Samples alignmentSamples = collectSamples(boardSample, referenceSample, foregroundSample);
            Samples alignmentTraining = split(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height, false);
            Samples alignmentValidation = split(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height,
                    true);
            metrics.put("preFlowOverlapPixels", alignmentSamples.count());
            metrics.put("preFlowOverlapFraction", alignmentSamples.count() / sampleSize.area());
            metrics.put("preFlowOccupiedGridCells",
                    spatialCoverage(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height));
            metrics.put("preFlowOccupiedGridRows",
                    occupiedAxes(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height, false));
            metrics.put("preFlowOccupiedGridColumns",
                    occupiedAxes(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height, true));
            metrics.put("trainingPixels", alignmentTraining.count());
            metrics.put("validationPixels", alignmentValidation.count());
            if (alignmentTraining.count() < MINIMUM_COLOR_SAMPLES || alignmentValidation.count() < MINIMUM_COLOR_SAMPLES
                    || alignmentSamples.count() / sampleSize.area() < 0.05
                    || spatialCoverage(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height) < 8
                    || occupiedAxes(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height, false) < 3
                    || occupiedAxes(alignmentSamples, (int) sampleSize.width, (int) sampleSize.height, true) < 3) {
                return new Result(false, null,
                        "Reference refinement rejected: insufficient spatially distributed overlapping puzzle pixels.",
                        metrics);
            }
            ColorMapping alignmentMapping = ColorMapping.fit(alignmentTraining);
            lightness = localLightnessCorrection(alignmentTraining, alignmentMapping, sampleSize);
            double alignmentError = medianError(alignmentValidation, alignmentMapping, lightness);
            metrics.put("heldOutPreFlowMedianLabError", alignmentError);
            if (alignmentError > MAXIMUM_MEDIAN_COLOR_ERROR) {
                return new Result(false, null,
                        "Reference refinement rejected: held-out pre-flow alignment error exceeds 40 Lab units.",
                        metrics);
            }
            lightness.release();
            lightness = null;
            Map<String, Object> flowMetrics = new LinkedHashMap<>();
            metrics.put("flow", flowMetrics);
            flowAligned = ReferenceFlowAligner.align(boardSample, foregroundSample, alignedReference, flowMetrics);
            boolean flowApplied = flowAligned != null;
            metrics.put("flowApplied", flowApplied);
            metrics.put("flowFallbackApplied", flowApplied && flowMetrics.containsKey("smoothFallback"));
            if (flowApplied && flowMetrics.containsKey("smoothFallback")) {
                metrics.put("validationProtocol",
                        "8x8 spatial tiles; one quarter held out from flow and color fitting; "
                                + "fallback flow is selected using those tiles, so final validation is not independent");
            }
            if (flowAligned == null) {
                flowAligned = alignedReference.clone();
            }
            Imgproc.resize(flowAligned, referenceSample, sampleSize, 0, 0, Imgproc.INTER_AREA);
            Samples samples = collectSamples(boardSample, referenceSample, foregroundSample);
            Samples training = split(samples, (int) sampleSize.width, (int) sampleSize.height, false);
            Samples validation = split(samples, (int) sampleSize.width, (int) sampleSize.height, true);
            int coverage = spatialCoverage(samples, (int) sampleSize.width, (int) sampleSize.height);
            metrics.put("overlapPixels", samples.count());
            metrics.put("overlapFraction", samples.count() / sampleSize.area());
            metrics.put("occupiedGridCells", coverage);
            metrics.put("occupiedGridRows",
                    occupiedAxes(samples, (int) sampleSize.width, (int) sampleSize.height, false));
            metrics.put("occupiedGridColumns",
                    occupiedAxes(samples, (int) sampleSize.width, (int) sampleSize.height, true));
            metrics.put("trainingPixels", training.count());
            metrics.put("validationPixels", validation.count());
            if (training.count() < MINIMUM_COLOR_SAMPLES || validation.count() < MINIMUM_COLOR_SAMPLES
                    || samples.count() / sampleSize.area() < 0.05 || coverage < 8
                    || occupiedAxes(samples, (int) sampleSize.width, (int) sampleSize.height, false) < 3
                    || occupiedAxes(samples, (int) sampleSize.width, (int) sampleSize.height, true) < 3) {
                return new Result(false, null,
                        "Reference refinement rejected: insufficient spatially distributed overlapping puzzle pixels.",
                        metrics);
            }
            ColorMapping mapping = ColorMapping.fit(training);
            lightness = localLightnessCorrection(training, mapping, sampleSize);
            double validationError = medianError(validation, mapping, lightness);
            metrics.put("heldOutMedianLabError", validationError);
            metrics.put("heldOutClosenessScore", 100.0 / (1.0 + validationError / 10.0));
            if (validationError > MAXIMUM_MEDIAN_COLOR_ERROR) {
                return new Result(false, null,
                        "Reference refinement rejected: held-out board/reference color error exceeds 40 Lab units.",
                        metrics);
            }
            Imgproc.resize(lightness, lightness, board.size(), 0, 0, Imgproc.INTER_LINEAR);
            apply(flowAligned, mapping, lightness);
            transferred = true;
            return new Result(true, flowAligned, registration.note()
                    + (flowApplied
                            ? " Flow safety and spatially held-out color validation passed; matched Lab color and lightness."
                            : " Unsafe optical flow was discarded; retained the validated homography and "
                                    + "spatially held-out color correction."),
                    metrics);
        } finally {
            if (!transferred && flowAligned != null) {
                flowAligned.release();
            }

            if (lightness != null) {
                lightness.release();
            }
            referenceSample.release();
            foregroundSample.release();
            boardSample.release();
            alpha.release();
            alignedReference.release();
        }
    }

    private static Samples split(Samples samples, int width, int height, boolean heldOut) {
        float[] board = new float[samples.count() * 3];
        float[] reference = new float[samples.count() * 3];
        int[] positions = new int[samples.count()];
        int count = 0;
        for (int i = 0; i < samples.count(); i++) {
            int position = samples.positions()[i];
            int x = (int) ((long) (position % width) * 8 / width);
            int y = (int) ((long) (position / width) * 8 / height);
            if (((x + 2 * y) % 4 == 0) != heldOut) {
                continue;
            }
            System.arraycopy(samples.board(), i * 3, board, count * 3, 3);
            System.arraycopy(samples.reference(), i * 3, reference, count * 3, 3);
            positions[count++] = position;
        }
        return new Samples(board, reference, positions, count);
    }

    private static int spatialCoverage(Samples samples, int width, int height) {
        boolean[] occupied = new boolean[64];
        for (int i = 0; i < samples.count(); i++) {
            int position = samples.positions()[i];
            int row = (int) ((long) (position / width) * 8 / height);
            int column = (int) ((long) (position % width) * 8 / width);
            occupied[row * 8 + column] = true;
        }
        int count = 0;
        for (boolean cell : occupied) {
            if (cell) {
                count++;
            }
        }
        return count;
    }

    private static int occupiedAxes(Samples samples, int width, int height, boolean columns) {
        boolean[] occupied = new boolean[8];
        for (int i = 0; i < samples.count(); i++) {
            int position = samples.positions()[i];
            occupied[columns
                    ? (int) ((long) (position % width) * 8 / width)
                    : (int) ((long) (position / width) * 8 / height)] = true;
        }
        int count = 0;
        for (boolean value : occupied) {
            if (value) {
                count++;
            }
        }
        return count;
    }

    private static Samples collectSamples(Mat board, Mat reference, Mat foreground) {
        int pixels = Math.toIntExact(board.total());
        byte[] referenceBytes = new byte[pixels * 3];
        byte[] foregroundBytes = new byte[pixels];
        reference.get(0, 0, referenceBytes);
        foreground.get(0, 0, foregroundBytes);
        float[] boardLab = toLab(board);
        float[] referenceLab = toLab(reference);

        float[] boardSamples = new float[pixels * 3];
        float[] referenceSamples = new float[pixels * 3];
        int[] positions = new int[pixels];
        int count = 0;
        for (int pixel = 0; pixel < pixels; pixel++) {
            if (foregroundBytes[pixel] == 0 || isEmptyReference(referenceBytes, pixel * 3)) {
                continue;
            }
            System.arraycopy(boardLab, pixel * 3, boardSamples, count * 3, 3);
            System.arraycopy(referenceLab, pixel * 3, referenceSamples, count * 3, 3);
            positions[count] = pixel;
            count++;
        }
        return new Samples(boardSamples, referenceSamples, positions, count);
    }

    /** Heavily blurred board-minus-reference lightness, which follows uneven lighting but not artwork detail. */
    private static Mat localLightnessCorrection(Samples samples, ColorMapping mapping, Size size) {
        int width = (int) size.width;
        float[] residual = new float[width * (int) size.height];
        float[] weight = new float[residual.length];
        for (int sample = 0; sample < samples.count(); sample++) {
            float difference = samples.board()[sample * 3] - mapping.map(0, samples.reference()[sample * 3]);
            residual[samples.positions()[sample]] = Math.max(-MAXIMUM_LIGHTNESS_RESIDUAL,
                    Math.min(MAXIMUM_LIGHTNESS_RESIDUAL, difference));
            weight[samples.positions()[sample]] = 1;
        }
        Mat residuals = new Mat(size, CvType.CV_32F);
        Mat weights = new Mat(size, CvType.CV_32F);
        try {
            residuals.put(0, 0, residual);
            weights.put(0, 0, weight);
            double sigma = size.width / 24.0;
            ParallelBlur.gaussian(residuals, residuals, sigma);
            ParallelBlur.gaussian(weights, weights, sigma);
            Core.add(weights, new Scalar(1e-3), weights);
            Core.divide(residuals, weights, residuals);
            return residuals;
        } catch (RuntimeException | Error exception) {
            residuals.release();
            throw exception;
        } finally {
            weights.release();
        }
    }

    /** Median mean-absolute Lab difference after correction; rejects references that show different content. */
    private static double medianError(Samples samples, ColorMapping mapping, Mat lightness) {
        float[] correction = new float[Math.toIntExact(lightness.total())];
        lightness.get(0, 0, correction);
        double[] errors = new double[samples.count()];
        for (int sample = 0; sample < errors.length; sample++) {
            for (int channel = 0; channel < 3; channel++) {
                int offset = sample * 3 + channel;
                float corrected = mapping.map(channel, samples.reference()[offset])
                        + (channel == 0 ? correction[samples.positions()[sample]] : 0);
                errors[sample] += Math.abs(samples.board()[offset] - corrected) / 3.0;
            }
        }
        Arrays.sort(errors);
        return errors[errors.length / 2];
    }

    private static void apply(Mat image, ColorMapping mapping, Mat lightness) {
        int columns = image.cols();
        for (int firstRow = 0; firstRow < image.rows(); firstRow += LAB_CORRECTION_ROW_CHUNK_SIZE) {
            Mat imageRows = image.rowRange(
                    firstRow, Math.min(image.rows(), firstRow + LAB_CORRECTION_ROW_CHUNK_SIZE));
            Mat lab = new Mat(imageRows.rows(), columns, CvType.CV_32FC3);
            Mat correctedBgrFloat = new Mat();
            Mat correctedBgr = new Mat();
            try {
                float[] values = toLab(imageRows);
                byte[] original = new byte[values.length];
                imageRows.get(0, 0, original);
                float[] correction = new float[values.length / 3];
                Mat lightnessRows = lightness.rowRange(firstRow, firstRow + imageRows.rows());
                try {
                    lightnessRows.get(0, 0, correction);
                } finally {
                    lightnessRows.release();
                }
                applyLabMapping(values, correction, mapping);
                lab.put(0, 0, values);
                Imgproc.cvtColor(lab, correctedBgrFloat, Imgproc.COLOR_Lab2BGR);
                correctedBgrFloat.convertTo(correctedBgr, CvType.CV_8UC3, 255);
                byte[] corrected = new byte[values.length];
                correctedBgr.get(0, 0, corrected);
                // Pixels outside the warped reference stay black.
                for (int offset = 0; offset < corrected.length; offset += 3) {
                    if (isEmptyReference(original, offset)) {
                        System.arraycopy(original, offset, corrected, offset, 3);
                    }
                }
                imageRows.put(0, 0, corrected);
            } finally {
                correctedBgr.release();
                correctedBgrFloat.release();
                lab.release();
                imageRows.release();
            }
        }
    }

    static void applyLabMapping(float[] values, float[] correction, ColorMapping mapping) {
        int pixels = values.length / 3;
        int chunks = (pixels + LAB_CORRECTION_PIXEL_CHUNK_SIZE - 1) / LAB_CORRECTION_PIXEL_CHUNK_SIZE;
        // Only Java arrays are accessed by workers; all OpenCV operations stay on the calling thread.
        IntStream.range(0, chunks).parallel().forEach(chunk -> {
            int firstPixel = chunk * LAB_CORRECTION_PIXEL_CHUNK_SIZE;
            int start = firstPixel * 3;
            int end = Math.min(pixels, firstPixel + LAB_CORRECTION_PIXEL_CHUNK_SIZE) * 3;
            for (int offset = start; offset < end; offset++) {
                values[offset] = mapping.map(offset % 3, values[offset])
                        + (offset % 3 == 0 ? correction[offset / 3] : 0);
            }
        });
    }

    private static float[] toLab(Mat bgr) {
        Mat bgrFloat = new Mat();
        Mat lab = new Mat();
        try {
            bgr.convertTo(bgrFloat, CvType.CV_32FC3, 1.0 / 255.0);
            Imgproc.cvtColor(bgrFloat, lab, Imgproc.COLOR_BGR2Lab);
            float[] result = new float[Math.toIntExact(lab.total()) * 3];
            lab.get(0, 0, result);
            return result;
        } finally {
            lab.release();
            bgrFloat.release();
        }
    }

    private static boolean isEmptyReference(byte[] image, int offset) {
        return (image[offset] & 0xff) <= 3
                && (image[offset + 1] & 0xff) <= 3
                && (image[offset + 2] & 0xff) <= 3;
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

    private record Samples(float[] board, float[] reference, int[] positions, int count) {
    }

    /** Per-channel quantile lookup from reference Lab values to board Lab values. */
    record ColorMapping(ChannelLookup[] channels) {
        static ColorMapping fit(Samples samples) {
            ChannelLookup[] channels = new ChannelLookup[3];
            for (int channel = 0; channel < 3; channel++) {
                float[] source = new float[samples.count()];
                float[] target = new float[samples.count()];
                for (int sample = 0; sample < samples.count(); sample++) {
                    source[sample] = samples.reference()[sample * 3 + channel];
                    target[sample] = samples.board()[sample * 3 + channel];
                }
                Arrays.sort(source);
                Arrays.sort(target);
                channels[channel] = ChannelLookup.of(source, target);
            }
            return new ColorMapping(channels);
        }

        float map(int channel, float value) {
            return channels[channel].map(value);
        }
    }

    /**
     * Quantile lookup with the answers precomputed per distinct source value. A value maps to the target at the
     * middle rank of its run of equal source values, which keeps flat areas from snapping to one end of the run,
     * or, if absent from the source, to the target at the rank where it would be inserted.
     */
    static final class ChannelLookup {
        private final float[] values;
        private final float[] atValue;
        /** Entry i answers queries between values[i - 1] and values[i]. */
        private final float[] between;
        /** Index of the first distinct value in each equal-width bucket of the value range. */
        private final int[] bucketStarts;
        private final float scale;

        private ChannelLookup(float[] values, float[] atValue, float[] between) {
            this.values = values;
            this.atValue = atValue;
            this.between = between;
            int buckets = Math.max(1, values.length);
            float range = values.length == 0 ? 0 : values[values.length - 1] - values[0];
            scale = range > 0 ? buckets / range : 0;
            bucketStarts = new int[buckets + 1];
            for (float value : values) {
                bucketStarts[bucket(value) + 1]++;
            }
            for (int bucket = 0; bucket < buckets; bucket++) {
                bucketStarts[bucket + 1] += bucketStarts[bucket];
            }
        }

        /** Both arrays must be non-empty, equally long and ordered by {@link Arrays#sort(float[])}. */
        static ChannelLookup of(float[] source, float[] target) {
            // NaNs sort last and never compare below or equal to a query.
            int numbers = source.length;
            while (numbers > 0 && Float.isNaN(source[numbers - 1])) {
                numbers--;
            }
            int distinct = 0;
            for (int index = 0; index < numbers; index++) {
                if (index == 0 || !sameFloat(source[index], source[index - 1])) {
                    distinct++;
                }
            }
            float[] values = new float[distinct];
            float[] atValue = new float[distinct];
            float[] between = new float[distinct + 1];
            int start = 0;
            for (int index = 0; index < distinct; index++) {
                int end = start + 1;
                while (end < numbers && sameFloat(source[end], source[start])) {
                    end++;
                }
                values[index] = source[start];
                atValue[index] = target[(start + end) >>> 1];
                between[index] = target[start];
                start = end;
            }
            between[distinct] = target[Math.min(target.length - 1, numbers)];
            return new ChannelLookup(values, atValue, between);
        }

        // The negated comparison also sends NaN to the lowest rank.
        @SuppressWarnings("PMD.LogicInversion")
        float map(float value) {
            if (values.length == 0 || !(value >= values[0])) {
                return between[0];
            }
            if (value > values[values.length - 1]) {
                return between[values.length];
            }
            // bucket() is monotonic, so the insertion point can only lie within the query's own bucket.
            int bucket = bucket(value);
            int low = bucketStarts[bucket];
            int high = bucketStarts[bucket + 1];
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (values[middle] < value) {
                    low = middle + 1;
                } else {
                    high = middle;
                }
            }
            return sameFloat(values[low], value) ? atValue[low] : between[low];
        }

        private static boolean sameFloat(float first, float second) {
            int firstBits = Float.floatToIntBits(first);
            int secondBits = Float.floatToIntBits(second);
            return firstBits == secondBits
                    || ((firstBits & 0x7fffffff) == 0 && (secondBits & 0x7fffffff) == 0);
        }

        private int bucket(float value) {
            return Math.min(bucketStarts.length - 2, (int) ((value - values[0]) * scale));
        }
    }

    public record Result(boolean reliable, Mat correctedReference, String note, Map<String, Object> metrics) {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "The corrected native Mat is transferred to the result's caller, which owns and releases it.")
        public Result {
            metrics = ImmutableJsonValues.copyMap(metrics);
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The corrected native Mat is transferred to the result's caller, which must release it.")
        public Mat correctedReference() {
            return correctedReference;
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The constructor recursively copies metric maps and lists into immutable values.")
        public Map<String, Object> metrics() {
            return metrics;
        }
    }
}
