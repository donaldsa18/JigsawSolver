package com.jigsaw.solver.image.internal.reference;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.CLAHE;
import org.opencv.imgproc.Imgproc;
import org.opencv.video.DISOpticalFlow;

import com.jigsaw.solver.image.internal.opencv.ParallelBlur;

/**
 * Removes the local distortion a single homography cannot (such as bends in the printed reference) using
 * DIS optical flow, smoothed over foreground board pixels so it can only express gentle warps.
 */
final class ReferenceFlowAligner {
    private ReferenceFlowAligner() {
    }

    /**
     * Warps the reference to follow the board.
     *
     * @param boardSample color board, downscaled for flow estimation
     * @param foregroundSample mask of visible puzzle pixels, same size as {@code boardSample}
     * @param reference homography-aligned reference at full board resolution
     * @return the warped reference at full resolution
     */
    static Mat align(Mat boardSample, Mat foregroundSample, Mat reference, Map<String, Object> metrics) {
        Mat flow = estimateFlow(boardSample, foregroundSample, reference, 0.01, false);
        try {
            if (!safeFlow(flow, metrics)) {
                flow.release();
                flow = null;
                Map<String, Object> fallbackMetrics = new LinkedHashMap<>();
                metrics.put("smoothFallback", fallbackMetrics);
                flow = estimateFallbackFlow(boardSample, foregroundSample, reference, fallbackMetrics);
                if (flow == null) {
                    return null;
                }
            }
            toFullResolutionMap(flow, reference.size());
            if (!safeMap(flow, metrics)) {
                return null;
            }
            Mat warped = new Mat();
            Mat emptyMap = new Mat();
            try {
                Imgproc.remap(reference, warped, flow, emptyMap, Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE);
                return warped;
            } catch (RuntimeException | Error exception) {
                warped.release();
                throw exception;
            } finally {
                emptyMap.release();
            }

        } finally {
            if (flow != null) {
                flow.release();
            }
        }
    }

    static Mat estimateFallbackFlow(Mat board, Mat foreground, Mat reference, Map<String, Object> metrics) {
        int width = board.cols();
        int height = board.rows();
        byte[] sourceMask = new byte[width * height];
        byte[] trainingPixels = new byte[sourceMask.length];
        byte[] validationPixels = new byte[sourceMask.length];
        byte[] referencePixels = new byte[sourceMask.length * 3];
        Mat coverageSample = new Mat();
        try {
            Imgproc.resize(reference, coverageSample, board.size(), 0, 0, Imgproc.INTER_AREA);
            coverageSample.get(0, 0, referencePixels);
        } finally {
            coverageSample.release();
        }
        foreground.get(0, 0, sourceMask);
        int trainingCount = 0;
        int validationCount = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int index = y * width + x;
                int pixel = index * 3;
                if ((sourceMask[index] & 0xff) == 0
                        || ((referencePixels[pixel] & 0xff) <= 3 && (referencePixels[pixel + 1] & 0xff) <= 3
                                && (referencePixels[pixel + 2] & 0xff) <= 3)) {
                    continue;
                }
                if (((x * 8L / width + 2 * (y * 8L / height)) % 4) == 0) {
                    validationPixels[index] = (byte) 255;
                    validationCount++;
                } else {
                    trainingPixels[index] = (byte) 255;
                    trainingCount++;
                }
            }
        }
        metrics.put("trainingPixels", trainingCount);
        metrics.put("validationPixels", validationCount);
        if (trainingCount < 100 || validationCount < 100) {
            metrics.put("rejection", "Insufficient foreground for held-out flow validation.");
            return null;
        }

        Mat training = new Mat(board.size(), CvType.CV_8UC1);
        Mat validation = new Mat(board.size(), CvType.CV_8UC1);
        Mat flow = null;
        Mat sample = new Mat();
        Mat map = null;
        Mat emptyMap = new Mat();
        Mat warped = new Mat();
        Mat boardGray = new Mat();
        Mat referenceGray = new Mat();
        Mat warpedGray = new Mat();
        Mat difference = new Mat();
        Mat coverage = new Mat();
        boolean transferred = false;
        try {
            training.put(0, 0, trainingPixels);
            validation.put(0, 0, validationPixels);
            flow = estimateTrainingFlow(board, training, reference);
            if (!safeFlow(flow, metrics)) {
                metrics.put("rejection", "Smooth flow did not meet deformation limits.");
                return null;
            }
            Imgproc.resize(reference, sample, board.size(), 0, 0, Imgproc.INTER_AREA);
            map = flow.clone();
            toFullResolutionMap(map, board.size());
            if (!safeMap(map, metrics)) {
                metrics.put("rejection", "Smooth remap did not meet deformation limits.");
                return null;
            }
            Imgproc.remap(sample, warped, map, emptyMap, Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE);
            Core.inRange(warped, new Scalar(0, 0, 0), new Scalar(3, 3, 3), coverage);
            Core.bitwise_not(coverage, coverage);
            Core.bitwise_and(validation, coverage, validation);
            int validCount = Core.countNonZero(validation);
            metrics.put("validationPixelsAfterWarp", validCount);
            if (validCount < 100) {
                metrics.put("rejection", "Insufficient valid reference coverage after smooth flow.");
                return null;
            }
            equalizedGray(board, boardGray);
            equalizedGray(sample, referenceGray);
            equalizedGray(warped, warpedGray);
            Core.absdiff(boardGray, referenceGray, difference);
            double before = Core.mean(difference, validation).val[0];
            Core.absdiff(boardGray, warpedGray, difference);
            double after = Core.mean(difference, validation).val[0];
            metrics.put("fallbackHeldOutBefore", before);
            metrics.put("fallbackHeldOutAfter", after);
            if (!(before > 0 && after <= before * 0.97)) {
                metrics.put("rejection", "Smooth flow did not improve held-out grayscale error by 3%.");
                return null;
            }
            transferred = true;
            return flow;
        } finally {
            coverage.release();
            difference.release();
            warpedGray.release();
            referenceGray.release();
            boardGray.release();
            warped.release();
            emptyMap.release();
            if (map != null) {
                map.release();
            }
            sample.release();
            if (!transferred && flow != null) {
                flow.release();
            }
            validation.release();
            training.release();
        }
    }

    static boolean safeFlow(Mat flow, Map<String, Object> metrics) {
        metrics.put("limits", Map.of("maximumDisplacementFraction", 0.1, "maximumNeighborGradient", 0.5,
                "minimumJacobian", 0.35, "maximumJacobian", 2.5));
        int width = flow.cols();
        int height = flow.rows();
        float[] values = new float[width * height * 2];
        flow.get(0, 0, values);
        double maximum = 0;
        double maxGradient = 0;
        double minJacobian = Double.POSITIVE_INFINITY;
        double maxJacobian = Double.NEGATIVE_INFINITY;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = 2 * (y * width + x);
                double dx = values[i];
                double dy = values[i + 1];
                if (!Double.isFinite(dx) || !Double.isFinite(dy)) {
                    metrics.put("flowFailure", "non-finite displacement");
                    return false;
                }
                maximum = Math.max(maximum, Math.hypot(dx, dy));
                if (x + 1 < width && y + 1 < height) {
                    double dxx = values[i + 2] - dx;
                    double dyx = values[i + 3] - dy;
                    double dxy = values[i + width * 2] - dx;
                    double dyy = values[i + width * 2 + 1] - dy;
                    maxGradient = Math.max(maxGradient, Math.max(Math.hypot(dxx, dyx), Math.hypot(dxy, dyy)));
                    double jacobian = (1 + dxx) * (1 + dyy) - dxy * dyx;
                    minJacobian = Math.min(minJacobian, jacobian);
                    maxJacobian = Math.max(maxJacobian, jacobian);
                }
            }
        }
        metrics.put("maximumDisplacementFraction", maximum / Math.min(width, height));
        metrics.put("maximumNeighborGradient", maxGradient);
        metrics.put("minimumJacobian", minJacobian);
        metrics.put("maximumJacobian", maxJacobian);
        return maximum <= 0.1 * Math.min(width, height) && maxGradient <= 0.5
                && minJacobian >= 0.35 && maxJacobian <= 2.5;
    }

    static boolean safeMap(Mat map, Map<String, Object> metrics) {
        int width = map.cols();
        int height = map.rows();
        float[] row = new float[width * 2];
        float[] next = new float[width * 2];
        double maximum = 0;
        double gradient = 0;
        double minJacobian = Double.POSITIVE_INFINITY;
        double maxJacobian = Double.NEGATIVE_INFINITY;
        map.get(0, 0, row);
        for (int y = 0; y < height; y++) {
            if (y + 1 < height) {
                map.get(y + 1, 0, next);
            }
            for (int x = 0; x < width; x++) {
                int i = x * 2;
                double dx = row[i] - x;
                double dy = row[i + 1] - y;
                if (!Double.isFinite(dx) || !Double.isFinite(dy)) {
                    metrics.put("flowFailure", "non-finite full-resolution remap");
                    return false;
                }
                maximum = Math.max(maximum, Math.hypot(dx, dy));
                if (x + 1 < width && y + 1 < height) {
                    double dxx = row[i + 2] - row[i] - 1;
                    double dyx = row[i + 3] - row[i + 1];
                    double dxy = next[i] - row[i];
                    double dyy = next[i + 1] - row[i + 1] - 1;
                    gradient = Math.max(gradient, Math.max(Math.hypot(dxx, dyx), Math.hypot(dxy, dyy)));
                    double jacobian = (1 + dxx) * (1 + dyy) - dxy * dyx;
                    minJacobian = Math.min(minJacobian, jacobian);
                    maxJacobian = Math.max(maxJacobian, jacobian);
                }
            }
            float[] swap = row;
            row = next;
            next = swap;
        }
        metrics.put("finalMaximumDisplacementFraction", maximum / Math.min(width, height));
        metrics.put("finalMaximumNeighborGradient", gradient);
        metrics.put("finalMinimumJacobian", minJacobian);
        metrics.put("finalMaximumJacobian", maxJacobian);
        return maximum <= 0.1 * Math.min(width, height) && gradient <= 0.5
                && minJacobian >= 0.35 && maxJacobian <= 2.5;
    }

    static Mat estimateTrainingFlow(Mat board, Mat foreground, Mat reference) {
        return estimateFlow(board, foreground, reference, 0.03, true);
    }

    private static Mat estimateFlow(Mat boardSample, Mat foregroundSample, Mat reference, double smoothingFraction,
            boolean isolateTraining) {
        Mat referenceSample = new Mat();
        Mat trainingBoard = new Mat();
        Mat boardGray = new Mat();
        Mat referenceGray = new Mat();
        Mat filled = new Mat();
        Mat weight = new Mat();
        Mat weights = new Mat();
        Mat flow = new Mat();
        try {
            Imgproc.resize(reference, referenceSample, boardSample.size(), 0, 0, Imgproc.INTER_AREA);
            if (isolateTraining) {
                referenceSample.copyTo(trainingBoard);
                boardSample.copyTo(trainingBoard, foregroundSample);
                equalizedGray(trainingBoard, boardGray);
            } else {
                equalizedGray(boardSample, boardGray);
            }
            equalizedGray(referenceSample, referenceGray);
            // Gaps are filled with the reference itself so they show no motion.
            referenceGray.copyTo(filled);
            boardGray.copyTo(filled, foregroundSample);
            DISOpticalFlow opticalFlow = DISOpticalFlow.create(DISOpticalFlow.PRESET_MEDIUM);
            try {
                opticalFlow.calc(filled, referenceGray, flow);
            } finally {
                opticalFlow.clear();
            }

            foregroundSample.convertTo(weight, CvType.CV_32F, 1.0 / 255);
            Core.merge(List.of(weight, weight), weights);
            Core.multiply(flow, weights, flow);
            double sigma = boardSample.cols() * smoothingFraction;
            ParallelBlur.gaussian(flow, flow, sigma);
            ParallelBlur.gaussian(weights, weights, sigma);
            Core.add(weights, new Scalar(1e-3, 1e-3), weights);
            Core.divide(flow, weights, flow);
            return flow;
        } catch (RuntimeException | Error exception) {
            flow.release();
            throw exception;
        } finally {
            weights.release();
            weight.release();
            filled.release();
            referenceGray.release();
            boardGray.release();
            trainingBoard.release();
            referenceSample.release();
        }
    }

    private static void equalizedGray(Mat bgr, Mat destination) {
        Imgproc.cvtColor(bgr, destination, Imgproc.COLOR_BGR2GRAY);
        CLAHE clahe = Imgproc.createCLAHE(2, new Size(8, 8));
        try {
            clahe.apply(destination, destination);
        } finally {
            clahe.collectGarbage();
            clahe.clear();
        }
    }

    /**
     * Scales the sample-resolution flow to full size and turns offsets into absolute remap coordinates.
     * Offsets fade out toward the border they point at, so nothing is pulled in from outside the reference.
     */
    private static void toFullResolutionMap(Mat flow, Size size) {
        double scaleX = size.width / flow.cols();
        double scaleY = size.height / flow.rows();
        Imgproc.resize(flow, flow, size, 0, 0, Imgproc.INTER_LINEAR);
        Core.multiply(flow, new Scalar(scaleX, scaleY), flow);
        Mat channels = flow.reshape(1);
        Core.MinMaxLocResult range;
        try {
            range = Core.minMaxLoc(channels);
        } finally {
            channels.release();
        }
        float ramp = (float) Math.max(1, 4 * Math.max(-range.minVal, range.maxVal));
        float[] row = new float[flow.cols() * 2];
        for (int y = 0; y < flow.rows(); y++) {
            flow.get(y, 0, row);
            for (int x = 0; x < flow.cols(); x++) {
                row[x * 2] = x + fade(row[x * 2], x, flow.cols(), ramp);
                row[x * 2 + 1] = y + fade(row[x * 2 + 1], y, flow.rows(), ramp);
            }
            flow.put(y, 0, row);
        }
    }

    private static float fade(float offset, int position, int length, float ramp) {
        int borderDistance = offset < 0 ? position : length - 1 - position;
        return offset * Math.min(1, borderDistance / ramp);
    }
}
