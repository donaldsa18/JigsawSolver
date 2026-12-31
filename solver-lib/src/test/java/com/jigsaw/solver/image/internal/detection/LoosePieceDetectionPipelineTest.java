package com.jigsaw.solver.image.internal.detection;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoosePieceDetectionPipelineTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void estimatesPieceSizeThenSplitsTouchingForegroundPieces() {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Imgproc.circle(photo, new Point(80, 90), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(300, 210), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(180, 200), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(220, 200), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Point[] region = {
                new Point(10, 10),
                new Point(390, 10),
                new Point(390, 290),
                new Point(10, 290)
        };
        try (LoosePieceDetectionPipeline.DetectionResult result =
                     new LoosePieceDetectionPipeline().detect(photo, null, region)) {
            assertTrue(result.pieceSize() != null);
            assertTrue(Math.abs(result.pieceSize().width() - 44) <= 4);
            assertEquals(4, result.candidates().size());
            assertTrue(result.candidates().stream()
                    .allMatch(candidate -> candidate.contour().toArray().length >= 4));
            assertTrue(result.foregroundMask().get(90, 80)[0] > 0);
            assertTrue(result.foregroundMask().get(20, 20)[0] == 0);
        } finally {
            photo.release();
        }
    }

    @Test
    void excludesReferenceFromSamplingAndCandidatesWithoutAffectingOtherPieces() {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Imgproc.circle(photo, new Point(80, 90), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(300, 210), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Point[] region = {new Point(0, 0), new Point(399, 0), new Point(399, 299), new Point(0, 299)};
        Point[] reference = {new Point(50, 60), new Point(110, 60), new Point(110, 120), new Point(50, 120)};
        Point[] away = {new Point(410, 10), new Point(450, 10), new Point(450, 50), new Point(410, 50)};
        try (LoosePieceDetectionPipeline.DetectionResult baseline =
                     new LoosePieceDetectionPipeline().detect(photo, null, region);
             LoosePieceDetectionPipeline.DetectionResult excluded =
                     new LoosePieceDetectionPipeline().detect(photo, null, region, null, reference);
             LoosePieceDetectionPipeline.DetectionResult outside =
                     new LoosePieceDetectionPipeline().detect(photo, null, region, null, away)) {
            assertEquals(2, baseline.candidates().size());
            assertEquals(1, excluded.candidates().size());
            assertEquals(0, excluded.foregroundMask().get(90, 80)[0]);
            assertTrue(excluded.foregroundMask().get(210, 300)[0] > 0);
            assertEquals(baseline.candidates().size(), outside.candidates().size());
        } finally {
            photo.release();
        }
    }

    @Test
    void referencePixelsDoNotInfluenceBorderSaturationEstimate() {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(70, 70, 100));
        Imgproc.circle(photo, new Point(200, 200), 22, new Scalar(140, 140, 200), Imgproc.FILLED);
        Mat changed = photo.clone();
        Imgproc.rectangle(changed, new Point(0, 0), new Point(399, 60),
                new Scalar(0, 0, 255), Imgproc.FILLED);
        Point[] region = {new Point(0, 0), new Point(399, 0), new Point(399, 299), new Point(0, 299)};
        Point[] reference = {new Point(0, 0), new Point(399, 0), new Point(399, 60), new Point(0, 60)};
        try (LoosePieceDetectionPipeline.DetectionResult clean =
                     new LoosePieceDetectionPipeline().detect(photo, null, region, null, reference);
             LoosePieceDetectionPipeline.DetectionResult masked =
                     new LoosePieceDetectionPipeline().detect(changed, null, region, null, reference);
             LoosePieceDetectionPipeline.DetectionResult unmasked =
                     new LoosePieceDetectionPipeline().detect(changed, null, region)) {
            assertEquals(clean.foregroundMask().get(200, 200)[0], masked.foregroundMask().get(200, 200)[0]);
            assertEquals(0, masked.foregroundMask().get(200, 200)[0]);
            assertTrue(unmasked.foregroundMask().get(200, 200)[0] > 0);
        } finally {
            photo.release();
            changed.release();
        }
    }

    @Test
    void reportsCandidatesOmittedByTheDetectorLimit() {
        Mat photo = new Mat(1240, 1240, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Point[] region = {
                new Point(1, 1), new Point(1238, 1), new Point(1238, 1238), new Point(1, 1238)
        };
        try {
            for (int row = 0; row < 40; row++) {
                for (int column = 0; column < 40; column++) {
                    Imgproc.circle(photo, new Point(25 + column * 30, 25 + row * 30),
                            8, new Scalar(245, 245, 245), Imgproc.FILLED);
                }
            }
            try (LoosePieceDetectionPipeline.DetectionResult result =
                         new LoosePieceDetectionPipeline().detect(photo, null, region,
                                 new LoosePieceDetectionPipeline.PieceSizeEstimate(17, 17))) {
                assertEquals(1500, result.candidates().size());
                assertEquals(100, result.discardedCandidates());
            }
        } finally {
            photo.release();
        }
    }
}
