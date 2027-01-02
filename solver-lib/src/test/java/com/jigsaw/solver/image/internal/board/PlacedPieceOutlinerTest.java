package com.jigsaw.solver.image.internal.board;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlacedPieceOutlinerTest {
    private static final int PIECE_WIDTH = 100;
    private static final int PIECE_HEIGHT = 90;

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void followsTabbedSeamsOnTheEstimatedGridButNotAcrossGaps() {
        Mat board = puzzle(8, 6);
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        Rect hole = new Rect(3 * PIECE_WIDTH, 2 * PIECE_HEIGHT, 2 * PIECE_WIDTH, 2 * PIECE_HEIGHT);
        Imgproc.rectangle(mask, hole, new Scalar(0), Imgproc.FILLED);
        try {
            PlacedPieceOutliner.Result result = PlacedPieceOutliner.outline(board, mask);

            assertEquals(8, result.columns());
            assertEquals(6, result.rows());
            assertEquals(44, result.placedPieces());
            // Tab tips of the seams under piece (1, 0) and right of piece (6, 1).
            assertNearSeam(result, new Point(150, PIECE_HEIGHT + 22));
            assertNearSeam(result, new Point(700 + 22, 135));
            Point middle = new Point(4 * PIECE_WIDTH, 3 * PIECE_HEIGHT);
            assertTrue(distanceToSeam(result, middle) > 40, "No seam should be traced inside the opening");
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void leavesEdgesNextToAnEmptyCellToTheGapOutline() {
        Mat board = puzzle(8, 6);
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        // Slightly inside cell (3, 2), so the grid edges around it still lie on puzzle pixels.
        Imgproc.rectangle(mask, new Rect(3 * PIECE_WIDTH + 8, 2 * PIECE_HEIGHT + 8,
                PIECE_WIDTH - 16, PIECE_HEIGHT - 16), new Scalar(0), Imgproc.FILLED);
        try {
            PlacedPieceOutliner.Result result = PlacedPieceOutliner.outline(board, mask);

            Point leftEdge = new Point(3 * PIECE_WIDTH, 2.5 * PIECE_HEIGHT);
            assertTrue(distanceToSeam(result, leftEdge) > 15, "An edge of the empty cell was traced");
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void countsManyMorePiecesWithoutBeingToldHowMany() {
        Mat board = puzzle(17, 12);
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            PlacedPieceOutliner.Result result = PlacedPieceOutliner.outline(board, mask);

            assertEquals(17, result.columns());
            assertEquals(12, result.rows());
            assertEquals(204, result.placedPieces());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void tracesNothingWhenTheBoardHasNoSeams() {
        Mat board = new Mat(540, 800, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat mask = new Mat(540, 800, CvType.CV_8UC1, new Scalar(255));
        try {
            assertTrue(PlacedPieceOutliner.outline(board, mask).seams().isEmpty());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void knownCountSelectsGridByBoardAspectEvenWithoutVisibleSeams() {
        for (int[] example : new int[][]{{800, 600, 48, 8, 6}, {600, 800, 48, 6, 8},
                {1250, 500, 1000, 50, 20}, {500, 1250, 1000, 20, 50},
                {1200, 400, 1000, 50, 20},
                {500, 500, 100, 10, 10}, {600, 400, 24, 6, 4},
                {400, 600, 24, 4, 6}, {900, 600, 150, 15, 10},
                {900, 600, 600, 30, 20}, {600, 600, 16, 4, 4}}) {
            Mat board = new Mat(example[1], example[0], CvType.CV_8UC3, new Scalar(150, 130, 110));
            Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(0));
            try {
                var result = PlacedPieceOutliner.outline(board, mask, null, example[2]);
                assertEquals(example[3], result.columns());
                assertEquals(example[4], result.rows());
                assertEquals(example[2], result.totalPieces());
            } finally {
                board.release();
                mask.release();
            }
        }
    }

    @Test
    void knownCountWithoutFeasibleRectangularGridDoesNotInventOne() {
        Mat board = new Mat(100, 100, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            var result = PlacedPieceOutliner.outline(board, mask, null, 37);
            assertEquals(0, result.columns());
            assertEquals(0, result.rows());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void nominalCountAllowsNearbyGridWithoutSeams() {
        Mat board = new Mat(600, 840, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(0));
        try {
            var result = PlacedPieceOutliner.outline(board, mask, null, null, 1000);
            assertEquals(38, result.columns());
            assertEquals(27, result.rows());
            assertEquals(1026, result.totalPieces());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void nominalCountUsesVisibleSeamsWhenActualCountDiffers() {
        Mat board = puzzle(8, 6);
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            var result = PlacedPieceOutliner.outline(board, mask, null, null, 50);
            assertEquals(8, result.columns());
            assertEquals(6, result.rows());
            assertEquals(48, result.totalPieces());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void nominalThousandCanUseNonSquarePieceSeams() {
        Mat board = new Mat(994, 1398, CvType.CV_8UC3, new Scalar(190, 180, 170));
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        try {
            for (int x = 1; x < 36; x++) {
                int position = (int) Math.round(x * board.cols() / 36.0);
                Imgproc.line(board, new Point(position, 0), new Point(position, board.rows() - 1),
                        new Scalar(30, 30, 30), 2);
            }
            for (int y = 1; y < 28; y++) {
                int position = (int) Math.round(y * board.rows() / 28.0);
                Imgproc.line(board, new Point(0, position), new Point(board.cols() - 1, position),
                        new Scalar(30, 30, 30), 2);
            }
            var result = PlacedPieceOutliner.outline(board, mask, null, null, 1000);
            assertEquals(36, result.columns());
            assertEquals(28, result.rows());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void nominalEstimatesSupportBothOrientationsAndRejectImpossibleCounts() {
        Mat board = new Mat(840, 600, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat mask = new Mat(board.size(), CvType.CV_8UC1, new Scalar(0));
        try {
            var portrait = PlacedPieceOutliner.outline(board, mask, null, null, 1000);
            assertEquals(27, portrait.columns());
            assertEquals(38, portrait.rows());
            var impossible = PlacedPieceOutliner.outline(board, mask, null, null, Integer.MAX_VALUE);
            assertEquals(0, impossible.totalPieces());
            assertThrows(IllegalArgumentException.class,
                    () -> PlacedPieceOutliner.outline(board, mask, null, 1000, 1000));
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void countsSmallBoardsInsteadOfDiscardingEveryGridCandidate() {
        Mat original = puzzle(4, 4);
        Mat board = new Mat();
        Mat mask = new Mat(62, 78, CvType.CV_8UC1, new Scalar(255));
        try {
            Imgproc.resize(original, board, new org.opencv.core.Size(78, 62), 0, 0, Imgproc.INTER_AREA);
            var result = PlacedPieceOutliner.outline(board, mask);
            assertEquals(4, result.columns());
            assertEquals(4, result.rows());
        } finally {
            original.release();
            board.release();
            mask.release();
        }
    }

    @Test
    void countsEightByEightGridAtLowResolution() {
        Mat original = puzzle(8, 8);
        Mat board = new Mat();
        Mat mask = new Mat(173, 204, CvType.CV_8UC1, new Scalar(255));
        try {
            Imgproc.resize(original, board, new org.opencv.core.Size(204, 173), 0, 0, Imgproc.INTER_AREA);
            var result = PlacedPieceOutliner.outline(board, mask);
            assertEquals(8, result.columns());
            assertEquals(8, result.rows());
            assertTrue(distanceToSeam(result, new Point(150.0 * 204 / 800, 112.0 * 173 / 720)) < 4);
            double distance = 0;
            int tabs = 0;
            double scaleX = (double) board.cols() / original.cols();
            double scaleY = (double) board.rows() / original.rows();
            for (int row = 0; row < 8; row++) {
                for (int column = 0; column < 8; column++) {
                    int left = column * PIECE_WIDTH;
                    int top = row * PIECE_HEIGHT;
                    if (row < 7) {
                        distance += distanceToSeam(result,
                                new Point((left + PIECE_WIDTH / 2.0) * scaleX, (top + PIECE_HEIGHT + 22) * scaleY));
                        tabs++;
                    }
                    if (column < 7) {
                        distance += distanceToSeam(result,
                                new Point((left + PIECE_WIDTH + 22) * scaleX, (top + PIECE_HEIGHT / 2.0) * scaleY));
                        tabs++;
                    }
                }
            }
            double meanDistance = distance / tabs;
            assertTrue(meanDistance < 1.25, "Mean tab-tip distance: " + meanDistance);
        } finally {
            original.release();
            board.release();
            mask.release();
        }
    }

    @ParameterizedTest
    @CsvSource({"8,104,81", "12,127,100"})
    void countsSmallPiecePitchOnLowResolutionBoard(int count, int width, int height) {
        Mat original = puzzle(count, count);
        Mat board = new Mat();
        Mat mask = new Mat(height, width, CvType.CV_8UC1, new Scalar(255));
        try {
            Imgproc.resize(original, board, new org.opencv.core.Size(width, height), 0, 0, Imgproc.INTER_AREA);
            var result = PlacedPieceOutliner.outline(board, mask);
            assertEquals(count, result.columns());
            assertEquals(count, result.rows());
        } finally {
            original.release();
            board.release();
            mask.release();
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 30008, 30019})
    void doesNotInferGridFromTexturedArtworkWithoutSeams(int seed) {
        Mat board = new Mat(173, 204, CvType.CV_8UC3);
        Mat mask = new Mat(173, 204, CvType.CV_8UC1, new Scalar(255));
        try {
            byte[] pixels = new byte[173 * 204 * 3];
            new Random(seed).nextBytes(pixels);
            board.put(0, 0, pixels);
            Imgproc.GaussianBlur(board, board, new org.opencv.core.Size(0, 0), 2);
            board.convertTo(board, CvType.CV_8UC3, 2, -128);
            var result = PlacedPieceOutliner.outline(board, mask);
            assertEquals(0, result.columns());
            assertEquals(0, result.rows());
        } finally {
            board.release();
            mask.release();
        }
    }

    private static Mat puzzle(int columns, int rows) {
        Mat board = new Mat(rows * PIECE_HEIGHT, columns * PIECE_WIDTH, CvType.CV_8UC3, new Scalar(190, 180, 170));
        Scalar seam = new Scalar(30, 30, 30);
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                int left = column * PIECE_WIDTH;
                int top = row * PIECE_HEIGHT;
                int right = left + PIECE_WIDTH;
                int bottom = top + PIECE_HEIGHT;
                if (row < rows - 1) {
                    line(board, seam, left, bottom, left + 38, bottom, left + 34, bottom + 22,
                            left + 66, bottom + 22, left + 62, bottom, right, bottom);
                }
                if (column < columns - 1) {
                    line(board, seam, right, top, right, top + 33, right + 22, top + 29,
                            right + 22, top + 61, right, top + 57, right, bottom);
                }
            }
        }
        return board;
    }

    private static void line(Mat board, Scalar color, int... coordinates) {
        for (int i = 2; i < coordinates.length; i += 2) {
            Imgproc.line(board, new Point(coordinates[i - 2], coordinates[i - 1]),
                    new Point(coordinates[i], coordinates[i + 1]), color, 3, Imgproc.LINE_AA);
        }
    }

    private static void assertNearSeam(PlacedPieceOutliner.Result result, Point expected) {
        double distance = distanceToSeam(result, expected);
        assertTrue(distance < 8, "Nearest seam is " + distance + " px from " + expected);
    }

    private static double distanceToSeam(PlacedPieceOutliner.Result result, Point point) {
        return result.seams().stream()
                .flatMap(Arrays::stream)
                .mapToDouble(candidate -> Math.hypot(candidate.x - point.x, candidate.y - point.y))
                .min()
                .orElse(Double.MAX_VALUE);
    }
}
