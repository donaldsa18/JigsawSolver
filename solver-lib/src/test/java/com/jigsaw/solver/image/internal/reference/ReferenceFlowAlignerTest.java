package com.jigsaw.solver.image.internal.reference;

import java.util.LinkedHashMap;
import java.util.Random;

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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceFlowAlignerTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void smoothFallbackImprovesHeldOutPixelsForShiftedArtwork() {
        Mat reference = new Mat(320, 400, CvType.CV_8UC3, new Scalar(90, 90, 90));
        Mat board = new Mat();
        Mat translation = Mat.zeros(2, 3, CvType.CV_64F);
        Mat mask = new Mat(reference.size(), CvType.CV_8UC1, new Scalar(255));
        Random random = new Random(42);
        try {
            for (int i = 0; i < 500; i++) {
                Imgproc.circle(reference, new Point(random.nextInt(400), random.nextInt(320)),
                        2 + random.nextInt(8),
                        new Scalar(random.nextInt(256), random.nextInt(256), random.nextInt(256)), -1);
            }
            translation.put(0, 0, 1, 0, 5);
            translation.put(1, 0, 0, 1, 3);
            Imgproc.warpAffine(reference, board, translation, reference.size());
            var metrics = new LinkedHashMap<String, Object>();
            Mat flow = ReferenceFlowAligner.estimateFallbackFlow(board, mask, reference, metrics);
            try {
                assertNotNull(flow, metrics.toString());
                assertTrue(((Number) metrics.get("fallbackHeldOutAfter"))
                        .doubleValue() < ((Number) metrics.get("fallbackHeldOutBefore")).doubleValue());
            } finally {
                if (flow != null) {
                    flow.release();
                }
            }
        } finally {
            mask.release();
            translation.release();
            board.release();
            reference.release();
        }
    }

    @Test
    void smoothFallbackRejectsUninformativeImages() {
        Mat reference = new Mat(200, 240, CvType.CV_8UC3, new Scalar(100, 100, 100));
        Mat mask = new Mat(reference.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            assertNull(ReferenceFlowAligner.estimateFallbackFlow(reference, mask, reference, new LinkedHashMap<>()));
        } finally {
            mask.release();
            reference.release();
        }
    }

    @Test
    void smoothFallbackRejectsUnknownReferenceCoverage() {
        Mat reference = Mat.zeros(200, 240, CvType.CV_8UC3);
        Mat board = new Mat(reference.size(), CvType.CV_8UC3, new Scalar(150, 100, 50));
        Mat mask = new Mat(reference.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            var metrics = new LinkedHashMap<String, Object>();
            assertNull(ReferenceFlowAligner.estimateFallbackFlow(board, mask, reference, metrics));
            assertEquals(0, metrics.get("trainingPixels"));
            assertEquals(0, metrics.get("validationPixels"));
        } finally {
            mask.release();
            board.release();
            reference.release();
        }
    }

    @Test
    void trainingFlowDoesNotUseMaskedBoardPixels() {
        Mat reference = new Mat(128, 160, CvType.CV_8UC3, new Scalar(100, 120, 140));
        Random random = new Random(7);
        for (int i = 0; i < 250; i++) {
            Imgproc.circle(reference, new Point(random.nextInt(160), random.nextInt(128)),
                    2 + random.nextInt(5), new Scalar(random.nextInt(256), random.nextInt(256),
                            random.nextInt(256)),
                    -1);
        }
        Mat board = reference.clone();
        Mat changed = reference.clone();
        Mat mask = new Mat(reference.size(), CvType.CV_8UC1, new Scalar(255));
        Mat maskedArea = mask.submat(32, 96, 40, 120);
        Mat changedArea = changed.submat(32, 96, 40, 120);
        try {
            maskedArea.setTo(new Scalar(0));
            changedArea.setTo(new Scalar(230, 25, 50));
            Mat originalFlow = ReferenceFlowAligner.estimateTrainingFlow(board, mask, reference);
            Mat changedFlow = ReferenceFlowAligner.estimateTrainingFlow(changed, mask, reference);
            try {
                assertEquals(0.0, Core.norm(originalFlow, changedFlow, Core.NORM_INF), 1e-6);
            } finally {
                changedFlow.release();
                originalFlow.release();
            }
        } finally {
            changedArea.release();
            maskedArea.release();
            mask.release();
            changed.release();
            board.release();
            reference.release();
        }
    }
}
