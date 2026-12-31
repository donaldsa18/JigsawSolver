package com.jigsaw.solver.image.internal.reference;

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
        Mat flow = estimateFlow(boardSample, foregroundSample, reference);
        try {
            if (!safeFlow(flow, metrics)) {
                return null;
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
            flow.release();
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

    private static Mat estimateFlow(Mat boardSample, Mat foregroundSample, Mat reference) {
        Mat referenceSample = new Mat();
        Mat boardGray = new Mat();
        Mat referenceGray = new Mat();
        Mat filled = new Mat();
        Mat weight = new Mat();
        Mat weights = new Mat();
        Mat flow = new Mat();
        try {
            Imgproc.resize(reference, referenceSample, boardSample.size(), 0, 0, Imgproc.INTER_AREA);
            equalizedGray(boardSample, boardGray);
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
            double sigma = boardSample.cols() / 100.0;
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
