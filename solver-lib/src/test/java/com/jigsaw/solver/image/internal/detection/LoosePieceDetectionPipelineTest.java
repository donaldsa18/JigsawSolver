package com.jigsaw.solver.image.internal.detection;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
        try (LoosePieceDetectionPipeline.DetectionResult result = new LoosePieceDetectionPipeline().detect(photo, null,
                region)) {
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
    void concaveRegionExcludesObjectsInItsBoundingBoxButOutsideTheBoundary() {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Imgproc.circle(photo, new Point(80, 90), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(photo, new Point(300, 210), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Point[] region = {new Point(0, 0), new Point(399, 0), new Point(399, 150),
                new Point(200, 150), new Point(200, 299), new Point(0, 299)};
        try (LoosePieceDetectionPipeline.DetectionResult result = new LoosePieceDetectionPipeline().detect(photo, null,
                region)) {
            assertEquals(1, result.candidates().size());
            assertTrue(result.foregroundMask().get(90, 80)[0] > 0);
            assertEquals(0, result.foregroundMask().get(210, 300)[0]);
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
        try (LoosePieceDetectionPipeline.DetectionResult baseline = new LoosePieceDetectionPipeline().detect(photo,
                null, region);
                LoosePieceDetectionPipeline.DetectionResult excluded = new LoosePieceDetectionPipeline().detect(photo,
                        null, region, null, reference);
                LoosePieceDetectionPipeline.DetectionResult outside = new LoosePieceDetectionPipeline().detect(photo,
                        null, region, null, away)) {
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
        try (LoosePieceDetectionPipeline.DetectionResult clean = new LoosePieceDetectionPipeline().detect(photo, null,
                region, null, reference);
                LoosePieceDetectionPipeline.DetectionResult masked = new LoosePieceDetectionPipeline().detect(changed,
                        null, region, null, reference);
                LoosePieceDetectionPipeline.DetectionResult unmasked = new LoosePieceDetectionPipeline().detect(changed,
                        null, region)) {
            assertEquals(clean.foregroundMask().get(200, 200)[0], masked.foregroundMask().get(200, 200)[0]);
            assertEquals(0, masked.foregroundMask().get(200, 200)[0]);
            assertTrue(unmasked.foregroundMask().get(200, 200)[0] > 0);
        } finally {
            photo.release();
            changed.release();
        }
    }

    @Test
    void separatesWhiteAndColoredPiecesFromANeutralTable() {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(110, 112, 115));
        for (int y = 4; y < photo.rows(); y += 8) {
            Imgproc.line(photo, new Point(0, y), new Point(399, y), new Scalar(90, 92, 95), 2);
        }
        Imgproc.rectangle(photo, new Point(60, 60), new Point(103, 103), new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.rectangle(photo, new Point(260, 60), new Point(303, 103), new Scalar(40, 60, 200), Imgproc.FILLED);
        Imgproc.rectangle(photo, new Point(160, 180), new Point(203, 223), new Scalar(245, 245, 245),
                Imgproc.FILLED);
        try (LoosePieceDetectionPipeline.DetectionResult result = new LoosePieceDetectionPipeline().detect(photo, null,
                fullImageRegion(photo))) {
            assertEquals(3, result.candidates().size());
            assertTrue(Math.abs(result.pieceSize().width() - 44) <= 4);
            assertTrue(Math.abs(result.pieceSize().height() - 44) <= 4);
        } finally {
            photo.release();
        }
    }

    @Test
    void reportsNoPiecesOnAnEmptyNeutralTable() {
        Mat photo = new Mat(300, 400, CvType.CV_8UC3, new Scalar(110, 112, 115));
        Mat noise = new Mat(photo.size(), photo.type());
        Core.randn(noise, 4, 3);
        Core.add(photo, noise, photo);
        try (LoosePieceDetectionPipeline.DetectionResult result = new LoosePieceDetectionPipeline().detect(photo, null,
                fullImageRegion(photo))) {
            assertTrue(result.candidates().isEmpty());
        } finally {
            photo.release();
            noise.release();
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
            try (LoosePieceDetectionPipeline.DetectionResult result = new LoosePieceDetectionPipeline().detect(photo,
                    null, region,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(17, 17))) {
                assertEquals(1500, result.candidates().size());
                assertEquals(100, result.discardedCandidates());
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void findContoursLeavesSourceMaskUnchanged() {
        Mat mask = Mat.zeros(80, 100, CvType.CV_8UC1);
        Imgproc.circle(mask, new Point(25, 35), 12, new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(mask, new Point(60, 20), new Point(85, 55), new Scalar(255), Imgproc.FILLED);
        Mat original = mask.clone();
        Mat hierarchy = new Mat();
        java.util.List<MatOfPoint> contours = new java.util.ArrayList<>();
        try {
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            assertMatricesEqual(original, mask);
            assertEquals(2, contours.size());
        } finally {
            contours.forEach(MatOfPoint::release);
            hierarchy.release();
            original.release();
            mask.release();
        }
    }

    @Test
    void detectionPreservesInputAndProducesEquivalentSplitAndUnsplitResults() {
        Mat separatePieces = new Mat(300, 400, CvType.CV_8UC3, new Scalar(35, 90, 150));
        Imgproc.circle(separatePieces, new Point(80, 90), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(separatePieces, new Point(300, 210), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Mat touchingPieces = separatePieces.clone();
        Imgproc.circle(touchingPieces, new Point(180, 200), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Imgproc.circle(touchingPieces, new Point(220, 200), 22, new Scalar(245, 245, 245), Imgproc.FILLED);
        Point[] region = {new Point(10, 10), new Point(390, 10), new Point(390, 290), new Point(10, 290)};
        try {
            assertRepeatDetectionIsEquivalent(separatePieces, region,
                    "0973351220c768713a55452f27052f2c071db65a57be59721c55793bbba2417e");
            assertRepeatDetectionIsEquivalent(touchingPieces, region,
                    "f97f1bf4a3c29b27c7e8b0728fd015c3aa3e6f9724d799436640cfc0835b81f4");
        } finally {
            separatePieces.release();
            touchingPieces.release();
        }
    }

    @Test
    void detectionFailureLeavesInputUsable() {
        Mat invalidImage = new Mat(80, 100, CvType.CV_8UC1, new Scalar(64));
        Mat original = invalidImage.clone();
        try {
            assertThrows(RuntimeException.class,
                    () -> new LoosePieceDetectionPipeline().detect(invalidImage, null, fullImageRegion(invalidImage)));
            assertMatricesEqual(original, invalidImage);
        } finally {
            original.release();
            invalidImage.release();
        }
    }

    private static void assertRepeatDetectionIsEquivalent(Mat image, Point[] region, String expectedSnapshot) {
        Mat original = image.clone();
        try (LoosePieceDetectionPipeline.DetectionResult first = new LoosePieceDetectionPipeline().detect(image, null,
                region);
                LoosePieceDetectionPipeline.DetectionResult second = new LoosePieceDetectionPipeline().detect(image,
                        null, region)) {
            assertMatricesEqual(original, image);
            assertMatricesEqual(first.foregroundMask(), second.foregroundMask());
            assertEquals(expectedSnapshot, detectionSnapshot(first));
            assertEquals(expectedSnapshot, detectionSnapshot(second));
            assertEquals(first.pieceSize(), second.pieceSize());
            assertEquals(first.discardedCandidates(), second.discardedCandidates());
            assertEquals(first.candidates().size(), second.candidates().size());
            for (int index = 0; index < first.candidates().size(); index++) {
                PieceCandidate left = first.candidates().get(index);
                PieceCandidate right = second.candidates().get(index);
                assertEquals(left.piece(), right.piece());
                assertEquals(left.pixelBounds().x, right.pixelBounds().x);
                assertEquals(left.pixelBounds().y, right.pixelBounds().y);
                assertEquals(left.pixelBounds().width, right.pixelBounds().width);
                assertEquals(left.pixelBounds().height, right.pixelBounds().height);
                assertArrayEquals(left.contour().toArray(), right.contour().toArray());
            }
            first.close();
            assertTrue(first.candidates().stream().allMatch(candidate -> candidate.contour().empty()));
            assertTrue(first.foregroundMask().empty());
        } finally {
            original.release();
        }
    }

    private static String detectionSnapshot(LoosePieceDetectionPipeline.DetectionResult result) {
        Mat mask = result.foregroundMask();
        byte[] maskPixels = new byte[(int) (mask.total() * mask.channels())];
        mask.get(0, 0, maskPixels);
        StringBuilder candidateData = new StringBuilder();
        for (PieceCandidate candidate : result.candidates()) {
            Rect bounds = candidate.pixelBounds();
            candidateData.append(candidate.piece()).append(':')
                    .append(bounds.x).append(',').append(bounds.y).append(',')
                    .append(bounds.width).append(',').append(bounds.height).append(':')
                    .append(java.util.Arrays.toString(candidate.contour().toArray()));
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(maskPixels);
            digest.update(candidateData.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new AssertionError(exception);
        }
    }

    private static void assertMatricesEqual(Mat expected, Mat actual) {
        Mat difference = new Mat();
        try {
            Core.absdiff(expected, actual, difference);
            assertEquals(0, Core.norm(difference, Core.NORM_INF));
        } finally {
            difference.release();
        }
    }

    private static Point[] fullImageRegion(Mat image) {
        return new Point[]{
                new Point(0, 0),
                new Point(image.cols() - 1, 0),
                new Point(image.cols() - 1, image.rows() - 1),
                new Point(0, image.rows() - 1)
        };
    }
}
