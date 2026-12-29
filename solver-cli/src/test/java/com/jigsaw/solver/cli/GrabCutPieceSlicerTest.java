package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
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

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrabCutPieceSlicerTest {
    private static final Scalar WOOD = new Scalar(80, 145, 200);
    private static final Scalar PALE = new Scalar(205, 195, 200);
    private static final Point[] REGION = corners(5, 5, 895, 495);
    private static final Point[] BOARD = corners(700, 300, 880, 480);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void slicesSeparateAndTouchingPiecesWithTheirTabs() {
        Mat photo = table(WOOD);
        try {
            drawPiece(photo, 80, 100);
            drawPiece(photo, 350, 100);
            drawPiece(photo, 456, 108);
            // a small contact point joins it to its neighbour
            Imgproc.rectangle(photo, new Point(449, 140), new Point(456, 147), PALE, Imgproc.FILLED);

            List<Rect> pieces = slice(photo).orElseThrow().stream()
                    .map(Imgproc::boundingRect)
                    .sorted(Comparator.comparingInt(bounds -> bounds.x))
                    .toList();

            assertEquals(3, pieces.size(), pieces.toString());
            Rect first = pieces.get(0);
            assertTrue(Math.abs(first.x - 80) <= 6, first.toString());
            assertTrue(Math.abs(first.y - 75) <= 8, "the top tab should be kept: " + first);
            assertTrue(Math.abs(first.height - 115) <= 10, first.toString());
        } finally {
            photo.release();
        }
    }

    @Test
    void correctsAPieceSizeEstimateThatIsTooLarge() {
        Mat photo = table(WOOD);
        try {
            for (int column = 0; column < 5; column++) {
                drawPiece(photo, 30 + 140 * column, 50);
                drawPiece(photo, 30 + 140 * column, 200);
            }
            drawPiece(photo, 200, 370);
            drawPiece(photo, 306, 378);
            Imgproc.rectangle(photo, new Point(299, 410), new Point(306, 417), PALE, Imgproc.FILLED);

            List<MatOfPoint> pieces = GrabCutPieceSlicer.slice(
                    photo, REGION, BOARD, new LoosePieceDetectionPipeline.PieceSizeEstimate(170, 170)).orElseThrow();

            assertEquals(12, pieces.size(), "the touching pair should be split");
        } finally {
            photo.release();
        }
    }

    @Test
    void declinesTablesThatAreNotWarmColoured() {
        Mat photo = table(new Scalar(180, 90, 40));
        try {
            drawPiece(photo, 80, 100);

            assertTrue(slice(photo).isEmpty());
        } finally {
            photo.release();
        }
    }

    private static Optional<List<MatOfPoint>> slice(Mat photo) {
        return GrabCutPieceSlicer.slice(
                photo, REGION, BOARD, new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100));
    }

    private static Mat table(Scalar color) {
        Mat photo = new Mat(500, 900, CvType.CV_8UC3, color);
        addNoise(photo);
        return photo;
    }

    private static void addNoise(Mat image) {
        Mat noise = new Mat(image.size(), image.type());
        Core.setRNGSeed(7);
        Core.randu(noise, 0, 9);
        Core.add(image, noise, image);
        noise.release();
    }

    private static void drawPiece(Mat photo, int x, int y) {
        Imgproc.rectangle(photo, new Point(x, y), new Point(x + 99, y + 89), PALE, Imgproc.FILLED);
        Imgproc.circle(photo, new Point(x + 50, y - 8), 17, PALE, Imgproc.FILLED);
    }

    private static Point[] corners(int left, int top, int right, int bottom) {
        return new Point[] {
            new Point(left, top), new Point(right, top), new Point(right, bottom), new Point(left, bottom)
        };
    }
}
