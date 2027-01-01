package com.jigsaw.solver.image.internal.detection;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TrimapPieceBoundaryRefinerTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void removesTableColoredBoundaryContaminationButKeepsTabAndInterior() {
        Mat alpha = Mat.zeros(76, 76, CvType.CV_8UC1);
        Mat bgr = new Mat(76, 76, CvType.CV_8UC3, new Scalar(205, 180, 150));
        Mat refined = null;
        try {
            Imgproc.rectangle(alpha, new Point(18, 20), new Point(57, 57), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(alpha, new Point(33, 10), new Point(42, 20), new Scalar(255), Imgproc.FILLED);
            bgr.setTo(new Scalar(35, 55, 205), alpha);
            Imgproc.rectangle(bgr, new Point(53, 20), new Point(57, 57), new Scalar(205, 180, 150), Imgproc.FILLED);

            refined = TrimapPieceBoundaryRefiner.refine(bgr, alpha, 3, 2);

            assertEquals(0, refined.get(38, 55)[0], "table-colored contamination should be rejected");
            assertEquals(255, refined.get(38, 45)[0], "protected interior should be preserved");
            assertEquals(255, refined.get(15, 37)[0], "the narrow tab should not be blindly eroded");
            assertNeverExpands(refined, alpha);
        } finally {
            if (refined != null) {
                refined.release();
            }
            bgr.release();
            alpha.release();
        }
    }

    @Test
    void declinesAmbiguousColorEvidenceWithoutChangingAlpha() {
        Mat alpha = Mat.zeros(48, 48, CvType.CV_8UC1);
        Mat bgr = new Mat(48, 48, CvType.CV_8UC3, new Scalar(110, 120, 130));
        Mat refined = null;
        try {
            Imgproc.rectangle(alpha, new Point(10, 10), new Point(37, 37), new Scalar(255), Imgproc.FILLED);

            refined = TrimapPieceBoundaryRefiner.refine(bgr, alpha, 3, 2);

            assertEquals(0.0, Core.norm(alpha, refined, Core.NORM_INF));
        } finally {
            if (refined != null) {
                refined.release();
            }
            bgr.release();
            alpha.release();
        }
    }

    @Test
    void declinesSeedsWithoutAProtectedInterior() {
        Mat alpha = Mat.zeros(48, 48, CvType.CV_8UC1);
        Mat bgr = new Mat(48, 48, CvType.CV_8UC3, new Scalar(205, 180, 150));
        Mat refined = null;
        try {
            Imgproc.rectangle(alpha, new Point(12, 22), new Point(35, 24), new Scalar(255), Imgproc.FILLED);
            bgr.setTo(new Scalar(35, 55, 205), alpha);

            refined = TrimapPieceBoundaryRefiner.refine(bgr, alpha, 3, 2);

            assertEquals(0.0, Core.norm(alpha, refined, Core.NORM_INF));
        } finally {
            if (refined != null) {
                refined.release();
            }
            bgr.release();
            alpha.release();
        }
    }

    @Test
    void rejectsRemovalAboveTheConfiguredMassBudget() {
        Mat alpha = Mat.zeros(76, 76, CvType.CV_8UC1);
        Mat bgr = new Mat(76, 76, CvType.CV_8UC3, new Scalar(205, 180, 150));
        Mat refined = null;
        try {
            Imgproc.rectangle(alpha, new Point(18, 20), new Point(57, 57), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(alpha, new Point(33, 10), new Point(42, 20), new Scalar(255), Imgproc.FILLED);
            bgr.setTo(new Scalar(35, 55, 205), alpha);
            Imgproc.rectangle(bgr, new Point(53, 20), new Point(57, 57), new Scalar(205, 180, 150), Imgproc.FILLED);

            refined = TrimapPieceBoundaryRefiner.refine(bgr, alpha, 2, 1, 0.015);

            assertEquals(0.0, Core.norm(alpha, refined, Core.NORM_INF));
        } finally {
            if (refined != null) {
                refined.release();
            }
            bgr.release();
            alpha.release();
        }
    }

    @Test
    void rejectsAResultThatSplitsOneSignificantPieceIntoTwo() {
        Mat alpha = Mat.zeros(76, 76, CvType.CV_8UC1);
        Mat bgr = new Mat(76, 76, CvType.CV_8UC3, new Scalar(205, 180, 150));
        Mat refined = null;
        try {
            Imgproc.rectangle(alpha, new Point(12, 19), new Point(30, 45), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(alpha, new Point(36, 19), new Point(54, 45), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(alpha, new Point(30, 30), new Point(36, 33), new Scalar(255), Imgproc.FILLED);
            bgr.setTo(new Scalar(35, 55, 205), alpha);
            Imgproc.rectangle(bgr, new Point(30, 30), new Point(36, 33), new Scalar(205, 180, 150), Imgproc.FILLED);

            refined = TrimapPieceBoundaryRefiner.refine(bgr, alpha, 2, 1, 1.0);

            assertEquals(0.0, Core.norm(alpha, refined, Core.NORM_INF));
        } finally {
            if (refined != null) {
                refined.release();
            }
            bgr.release();
            alpha.release();
        }
    }

    private static void assertNeverExpands(Mat result, Mat original) {
        for (int y = 0; y < original.rows(); y++) {
            for (int x = 0; x < original.cols(); x++) {
                assertEquals(0, result.get(y, x)[0] > original.get(y, x)[0] ? 1 : 0,
                        "support expanded at (" + x + ", " + y + ")");
            }
        }
    }
}
