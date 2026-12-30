package com.jigsaw.solver.image;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.util.List;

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
