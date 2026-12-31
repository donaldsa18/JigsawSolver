package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MaskScoresTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void missesAndExtrasAffectMaskScoresAndEmptyDenominatorsStayUnavailable() {
        Mat truth = Mat.zeros(50, 50, CvType.CV_8UC1);
        Mat actual = Mat.zeros(50, 50, CvType.CV_8UC1);
        try {
            assertFalse(MaskScores.compare(truth, actual).containsKey("iou"));
            Imgproc.rectangle(truth, new Rect(10, 10, 10, 10), new Scalar(255), Imgproc.FILLED);
            var missing = MaskScores.compare(truth, actual);
            assertEquals(0.0, missing.get("recall"));
            assertFalse(missing.containsKey("precision"));
            truth.copyTo(actual);
            assertEquals(1.0, MaskScores.compare(truth, actual).get("iou"));
            Imgproc.rectangle(actual, new Rect(30, 30, 10, 10), new Scalar(255), Imgproc.FILLED);
            var extra = MaskScores.compare(truth, actual);
            assertEquals(0.5, extra.get("precision"));
            assertEquals(1.0, extra.get("recall"));
            assertTrue(extra.get("boundaryF1") < 1);
        } finally {
            truth.release();
            actual.release();
        }
    }
}
