package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

public final class TrimapPieceBoundaryRefiner {
    private static final int MINIMUM_SEED_PIXELS = 5;
    private static final double MINIMUM_COLOR_DISTANCE = 12;
    private static final int MINIMUM_SIGNIFICANT_COMPONENT_AREA = 5;

    private TrimapPieceBoundaryRefiner() {
    }

    public static Mat refine(Mat bgr, Mat alpha, int bandRadius, int iterations) {
        return refine(bgr, alpha, bandRadius, iterations, 1);
    }

    public static Mat refine(Mat bgr, Mat alpha, int bandRadius, int iterations, double maximumRemovedFraction) {
        if (bgr == null || alpha == null || bgr.empty() || alpha.empty()
                || bgr.type() != CvType.CV_8UC3 || alpha.type() != CvType.CV_8UC1
                || bgr.rows() != alpha.rows() || bgr.cols() != alpha.cols()) {
            throw new IllegalArgumentException("Expected same-sized CV_8UC3 BGR and CV_8UC1 alpha images");
        }
        if (bandRadius < 1 || bandRadius > 4 || iterations < 1 || iterations > 3) {
            throw new IllegalArgumentException("Band radius must be 1-4 and iterations must be 1-3");
        }
        if (!Double.isFinite(maximumRemovedFraction) || maximumRemovedFraction < 0 || maximumRemovedFraction > 1) {
            throw new IllegalArgumentException("Maximum removed fraction must be between 0 and 1");
        }

        List<Mat> owned = new ArrayList<>();
        try {
            Mat support = track(owned, new Mat());
            Core.compare(alpha, new Scalar(0), support, Core.CMP_GT);

            Mat distance = track(owned, new Mat());
            Imgproc.distanceTransform(support, distance, Imgproc.DIST_L2, 3);

            Mat core = track(owned, new Mat());
            Core.compare(distance, new Scalar(bandRadius), core, Core.CMP_GT);

            Mat edge = track(owned, new Mat());
            Mat notCore = track(owned, new Mat());
            Core.bitwise_not(core, notCore);
            Core.bitwise_and(support, notCore, edge);

            Mat kernel = track(owned, Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(2 * bandRadius + 1, 2 * bandRadius + 1)));
            Mat expandedSupport = track(owned, new Mat());
            Imgproc.dilate(support, expandedSupport, kernel);

            Mat notSupport = track(owned, new Mat());
            Core.bitwise_not(support, notSupport);
            Mat probableBackground = track(owned, new Mat());
            Core.bitwise_and(expandedSupport, notSupport, probableBackground);

            Mat certainBackground = track(owned, new Mat());
            Core.bitwise_not(expandedSupport, certainBackground);
            if (Core.countNonZero(core) < MINIMUM_SEED_PIXELS
                    || Core.countNonZero(edge) == 0
                    || Core.countNonZero(certainBackground) < MINIMUM_SEED_PIXELS) {
                return alpha.clone();
            }

            Scalar foregroundMean = Core.mean(bgr, core);
            Scalar backgroundMean = Core.mean(bgr, certainBackground);
            double colorDistance = 0;
            for (int channel = 0; channel < 3; channel++) {
                double difference = foregroundMean.val[channel] - backgroundMean.val[channel];
                colorDistance += difference * difference;
            }
            if (Math.sqrt(colorDistance) < MINIMUM_COLOR_DISTANCE) {
                return alpha.clone();
            }

            Mat labels = track(owned, Mat.zeros(alpha.rows(), alpha.cols(), CvType.CV_8UC1));
            labels.setTo(new Scalar(Imgproc.GC_FGD), core);
            labels.setTo(new Scalar(Imgproc.GC_PR_FGD), edge);
            labels.setTo(new Scalar(Imgproc.GC_PR_BGD), probableBackground);

            Mat backgroundModel = track(owned, Mat.zeros(1, 65, CvType.CV_64FC1));
            Mat foregroundModel = track(owned, Mat.zeros(1, 65, CvType.CV_64FC1));
            Imgproc.grabCut(
                    bgr, labels, new Rect(), backgroundModel, foregroundModel, iterations, Imgproc.GC_INIT_WITH_MASK);

            Mat definiteForeground = track(owned, new Mat());
            Core.compare(labels, new Scalar(Imgproc.GC_FGD), definiteForeground, Core.CMP_EQ);
            Mat probableForeground = track(owned, new Mat());
            Core.compare(labels, new Scalar(Imgproc.GC_PR_FGD), probableForeground, Core.CMP_EQ);
            Mat retained = track(owned, new Mat());
            Core.bitwise_or(definiteForeground, probableForeground, retained);
            Core.bitwise_or(retained, core, retained);
            Mat constrainedRetained = track(owned, new Mat());
            Core.bitwise_and(retained, support, constrainedRetained);
            Mat result = track(owned, new Mat());
            Core.bitwise_and(alpha, constrainedRetained, result);

            double originalMass = Core.sumElems(alpha).val[0];
            double removedFraction = (originalMass - Core.sumElems(result).val[0]) / originalMass;
            if (removedFraction > maximumRemovedFraction) {
                return alpha.clone();
            }

            Mat refinedSupport = track(owned, new Mat());
            Core.compare(result, new Scalar(0), refinedSupport, Core.CMP_GT);
            int significantArea = Math.max(
                    MINIMUM_SIGNIFICANT_COMPONENT_AREA,
                    (int) Math.ceil(Core.countNonZero(support) * 0.01));
            if (significantComponentCount(refinedSupport, significantArea, owned) > significantComponentCount(support,
                    significantArea, owned)) {
                return alpha.clone();
            }

            owned.remove(result);
            return result;
        } finally {
            owned.forEach(Mat::release);
        }
    }

    private static int significantComponentCount(Mat binary, int minimumArea, List<Mat> owned) {
        Mat labels = track(owned, new Mat());
        Mat stats = track(owned, new Mat());
        Mat centroids = track(owned, new Mat());
        int labelCount = Imgproc.connectedComponentsWithStats(
                binary, labels, stats, centroids, 8, CvType.CV_32S);
        int significantCount = 0;
        for (int label = 1; label < labelCount; label++) {
            if (stats.get(label, Imgproc.CC_STAT_AREA)[0] >= minimumArea) {
                significantCount++;
            }
        }
        return significantCount;
    }

    private static Mat track(List<Mat> owned, Mat mat) {
        owned.add(mat);
        return mat;
    }
}
