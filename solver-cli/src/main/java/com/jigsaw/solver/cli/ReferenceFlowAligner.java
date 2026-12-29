package com.jigsaw.solver.cli;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.opencv.video.DISOpticalFlow;

import java.util.List;

/**
 * Removes the local distortion a single homography cannot (such as bends in the printed reference) using
 * DIS optical flow, smoothed over foreground board pixels so it can only express gentle warps.
 */
final class ReferenceFlowAligner {
    private ReferenceFlowAligner() {
    }

    /**
     * @param boardSample color board, downscaled for flow estimation
     * @param foregroundSample mask of visible puzzle pixels, same size as {@code boardSample}
     * @param reference homography-aligned reference at full board resolution
     * @return the warped reference at full resolution
     */
    static Mat align(Mat boardSample, Mat foregroundSample, Mat reference) {
        Mat flow = estimateFlow(boardSample, foregroundSample, reference);
        try {
            toFullResolutionMap(flow, reference.size());
            Mat warped = new Mat();
            Imgproc.remap(reference, warped, flow, new Mat(), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE);
            return warped;
        } finally {
            flow.release();
        }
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
            DISOpticalFlow.create(DISOpticalFlow.PRESET_MEDIUM).calc(filled, referenceGray, flow);

            foregroundSample.convertTo(weight, CvType.CV_32F, 1.0 / 255);
            Core.merge(List.of(weight, weight), weights);
            Core.multiply(flow, weights, flow);
            double sigma = boardSample.cols() / 100.0;
            Imgproc.GaussianBlur(flow, flow, new Size(), sigma);
            Imgproc.GaussianBlur(weights, weights, new Size(), sigma);
            Core.add(weights, new Scalar(1e-3, 1e-3), weights);
            Core.divide(flow, weights, flow);
            return flow;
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
        Imgproc.createCLAHE(2, new Size(8, 8)).apply(destination, destination);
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
        Core.MinMaxLocResult range = Core.minMaxLoc(flow.reshape(1));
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
