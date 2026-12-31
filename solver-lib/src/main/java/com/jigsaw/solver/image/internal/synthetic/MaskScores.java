package com.jigsaw.solver.image.internal.synthetic;

import java.util.LinkedHashMap;
import java.util.Map;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/** Pixel-weighted mask metrics; zero denominators remain unavailable. */
final class MaskScores {
    private MaskScores() {
    }

    static Map<String, Double> compare(Mat expected, Mat actual) {
        if (expected.empty() || actual.empty() || expected.channels() != 1 || actual.channels() != 1
                || expected.cols() != actual.cols() || expected.rows() != actual.rows()) {
            throw new IllegalArgumentException("Mask scoring requires matching nonempty single-channel images.");
        }
        Mat truth = new Mat();
        Mat prediction = new Mat();
        Mat intersection = new Mat();
        Mat truthBoundary = new Mat();
        Mat actualBoundary = new Mat();
        Mat nearTruth = new Mat();
        Mat nearActual = new Mat();
        Mat boundaryKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3));
        Mat tolerance = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(5, 5));
        try {
            Imgproc.threshold(expected, truth, 127, 255, Imgproc.THRESH_BINARY);
            Imgproc.threshold(actual, prediction, 127, 255, Imgproc.THRESH_BINARY);
            Core.bitwise_and(truth, prediction, intersection);
            double positives = Core.countNonZero(truth);
            double predicted = Core.countNonZero(prediction);
            double common = Core.countNonZero(intersection);
            Map<String, Double> metrics = new LinkedHashMap<>();
            metrics.put("expectedPixels", positives);
            metrics.put("actualPixels", predicted);
            metrics.put("falsePositivePixels", predicted - common);
            metrics.put("falseNegativePixels", positives - common);
            ratio(metrics, "iou", common, positives + predicted - common);
            ratio(metrics, "precision", common, predicted);
            ratio(metrics, "recall", common, positives);
            Imgproc.morphologyEx(truth, truthBoundary, Imgproc.MORPH_GRADIENT, boundaryKernel);
            Imgproc.morphologyEx(prediction, actualBoundary, Imgproc.MORPH_GRADIENT, boundaryKernel);
            Imgproc.dilate(truthBoundary, nearTruth, tolerance);
            Imgproc.dilate(actualBoundary, nearActual, tolerance);
            Core.bitwise_and(actualBoundary, nearTruth, intersection);
            ratio(metrics, "boundaryPrecision", Core.countNonZero(intersection), Core.countNonZero(actualBoundary));
            Core.bitwise_and(truthBoundary, nearActual, intersection);
            ratio(metrics, "boundaryRecall", Core.countNonZero(intersection), Core.countNonZero(truthBoundary));
            Double precision = metrics.get("boundaryPrecision");
            Double recall = metrics.get("boundaryRecall");
            if (precision != null && recall != null) {
                metrics.put("boundaryF1", precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall));
            }
            metrics.put("boundaryTolerancePixels", 2.0);
            return metrics;
        } finally {
            truth.release();
            prediction.release();
            intersection.release();
            truthBoundary.release();
            actualBoundary.release();
            nearTruth.release();
            nearActual.release();
            boundaryKernel.release();
            tolerance.release();
        }
    }

    private static void ratio(Map<String, Double> metrics, String name, double numerator, double denominator) {
        if (denominator > 0) {
            metrics.put(name, numerator / denominator);
        }
    }
}
