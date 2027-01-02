package com.jigsaw.solver.image.internal.detection;

import java.util.List;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardTableColorPieceDetectorTest {
    private static final Point[] BOARD = quad(200, 200, 600, 600);
    private static final Point[] REGION = quad(0, 0, 999, 999);
    private static final Scalar PIECE = new Scalar(40, 60, 190);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void acceptsConcaveLooseRegionAndExcludesBoardPiecesOutsideIt() {
        Mat photo = scene();
        Point[] region = {new Point(0, 0), new Point(999, 0), new Point(999, 420),
                new Point(430, 420), new Point(430, 999), new Point(0, 999)};
        try {
            piece(photo, 340, 300);
            piece(photo, 450, 450);
            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, region, null).orElseThrow();
            try {
                assertEquals(1, found.size());
                assertTrue(near(found.get(0), 370, 330));
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void findsPiecesInsideTheAssembledFrameOnly() {
        Mat photo = scene();
        try {
            piece(photo, 340, 340);
            piece(photo, 450, 450);
            // Attached to the frame, so it is placed rather than loose.
            Imgproc.rectangle(photo, new Rect(260, 400, 60, 60), PIECE, Imgproc.FILLED);

            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).orElseThrow();
            try {
                assertEquals(2, found.size());
                assertTrue(found.stream().anyMatch(contour -> near(contour, 370, 370)));
                assertTrue(found.stream().anyMatch(contour -> near(contour, 480, 480)));
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void doesNotTreatPlacedPieceSeparatedByThinSeamAsLoose() {
        Mat photo = scene();
        try {
            piece(photo, 263, 400);
            piece(photo, 335, 400);

            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).orElseThrow();
            try {
                assertEquals(1, found.size());
                assertTrue(near(found.get(0), 365, 430));
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void retainsLoosePieceNearOnlyTheCornerOfTheAssembledPuzzle() {
        Mat photo = scene();
        try {
            Imgproc.rectangle(photo, new Rect(260, 260, 70, 40), PIECE, Imgproc.FILLED);
            piece(photo, 330, 300);

            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).orElseThrow();
            try {
                assertEquals(1, found.size());
                assertTrue(near(found.get(0), 360, 330));
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void doesNotCreateAPieceFromSeparateSmallForegroundIslands() {
        Mat photo = scene();
        try {
            Imgproc.rectangle(photo, new Rect(350, 370, 26, 60), PIECE, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Rect(379, 370, 26, 60), PIECE, Imgproc.FILLED);

            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).orElseThrow();
            try {
                assertTrue(found.isEmpty());
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void retainsTwoLoosePiecesSeparatedByAThinGap() {
        Mat photo = scene();
        try {
            piece(photo, 350, 370);
            piece(photo, 413, 370);

            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).orElseThrow();
            try {
                assertEquals(2, found.size());
                assertTrue(found.stream().anyMatch(contour -> near(contour, 380, 400)));
                assertTrue(found.stream().anyMatch(contour -> near(contour, 443, 400)));
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void reportsNothingForAnEmptyTexturedMiddle() {
        Mat photo = scene();
        try {
            Optional<List<MatOfPoint>> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null);

            assertTrue(found.orElseThrow().isEmpty());
        } finally {
            photo.release();
        }
    }

    @Test
    void ignoresTheExcludedReferenceWhenMeasuringPieces() {
        Mat photo = table();
        try {
            for (int x = 60; x < 700; x += 180) {
                piece(photo, x, 60);
            }
            // Artwork details larger than a piece would dominate the size estimate.
            for (int x = 700; x < 900; x += 120) {
                for (int y = 200; y < 680; y += 120) {
                    Imgproc.rectangle(photo, new Rect(x, y, 100, 100), PIECE, Imgproc.FILLED);
                }
            }
            piece(photo, 370, 370);

            List<MatOfPoint> found = BoardTableColorPieceDetector
                    .detect(photo, BOARD, REGION, quad(690, 190, 930, 670)).orElseThrow();
            try {
                assertEquals(1, found.size());
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void measuresPiecesEvenWhenTableSpecksFarOutnumberThem() {
        Mat photo = scene();
        try {
            for (int x = 20; x < 980; x += 20) {
                for (int y : new int[]{20, 150, 680, 760, 930}) {
                    Imgproc.rectangle(photo, new Rect(x, y, 9, 9), PIECE, Imgproc.FILLED);
                }
            }
            piece(photo, 370, 370);

            List<MatOfPoint> found = BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).orElseThrow();
            try {
                assertEquals(1, found.size());
                assertTrue(near(found.get(0), 400, 400));
            } finally {
                found.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void isUnavailableWithoutEnoughOutsidePiecesToMeasure() {
        Mat photo = table();
        try {
            piece(photo, 370, 370);

            assertTrue(BoardTableColorPieceDetector.detect(photo, BOARD, REGION, null).isEmpty());
        } finally {
            photo.release();
        }
    }

    @Test
    void rejectsInvalidInputs() {
        Mat empty = new Mat();
        Mat photo = table();
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> BoardTableColorPieceDetector.detect(empty, BOARD, REGION, null));
            assertThrows(IllegalArgumentException.class,
                    () -> BoardTableColorPieceDetector.detect(photo, new Point[3], REGION, null));
            assertThrows(IllegalArgumentException.class,
                    () -> BoardTableColorPieceDetector.detect(photo, BOARD, null, null));
        } finally {
            empty.release();
            photo.release();
        }
    }

    /** Wood-like table, a completed frame around the board and loose pieces outside it. */
    private static Mat scene() {
        Mat photo = table();
        Imgproc.rectangle(photo, new Rect(200, 200, 400, 400), new Scalar(200, 150, 60), Imgproc.FILLED);
        Mat middle = photo.submat(new Rect(260, 260, 280, 280));
        Mat clean = table();
        Mat source = clean.submat(new Rect(260, 260, 280, 280));
        source.copyTo(middle);
        source.release();
        clean.release();
        middle.release();
        for (int x = 60; x < 900; x += 180) {
            piece(photo, x, 60);
            piece(photo, x, 820);
        }
        return photo;
    }

    private static Mat table() {
        Mat table = new Mat(1000, 1000, CvType.CV_8UC3);
        Random random = new Random(7);
        byte[] pixels = new byte[1000 * 1000 * 3];
        for (int y = 0; y < 1000; y++) {
            int grain = random.nextInt(17) - 8;
            for (int x = 0; x < 1000; x++) {
                int i = (y * 1000 + x) * 3;
                int noise = grain + random.nextInt(7) - 3;
                pixels[i] = (byte) (110 + noise);
                pixels[i + 1] = (byte) (150 + noise);
                pixels[i + 2] = (byte) (180 + noise);
            }
        }
        table.put(0, 0, pixels);
        return table;
    }

    private static void piece(Mat photo, int x, int y) {
        Imgproc.rectangle(photo, new Rect(x, y, 60, 60), PIECE, Imgproc.FILLED);
    }

    private static boolean near(MatOfPoint contour, int x, int y) {
        Rect bounds = Imgproc.boundingRect(contour);
        return Math.abs(bounds.x + bounds.width / 2 - x) <= 3 && Math.abs(bounds.y + bounds.height / 2 - y) <= 3;
    }

    private static Point[] quad(int left, int top, int right, int bottom) {
        return new Point[]{new Point(left, top), new Point(right, top), new Point(right, bottom),
                new Point(left, bottom)};
    }
}
