package com.jigsaw.solver.image.internal.detection;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GrabCutPieceSlicerTest {
    private static final Scalar WOOD = new Scalar(80, 145, 200);
    private static final Scalar PALE = new Scalar(205, 195, 200);
    private static final Scalar PALE_WOOD = new Scalar(100, 150, 195);
    private static final Scalar SHADED_WOOD = new Scalar(120, 160, 195);
    private static final Point[] REGION = corners(5, 5, 895, 495);
    private static final Point[] BOARD = corners(700, 300, 880, 480);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void fillsHolesLikeOriginalAtAreaBoundaryWithNestedIslands() {
        Mat mask = Mat.zeros(180, 240, CvType.CV_8UC1);
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        try {
            Imgproc.rectangle(mask, new Point(5, 5), new Point(230, 170), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(mask, new Point(20, 20), new Point(50, 50), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(mask, new Point(80, 20), new Point(180, 150), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(mask, new Point(100, 40), new Point(160, 130), new Scalar(255), Imgproc.FILLED);
            Imgproc.circle(mask, new Point(130, 80), 12, new Scalar(0), Imgproc.FILLED);
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_SIMPLE);
            double boundary = contours.stream()
                    .filter(contour -> Imgproc.boundingRect(contour).contains(new Point(20, 20)))
                    .mapToDouble(Imgproc::contourArea).min().orElseThrow();
            for (double threshold : new double[]{0, Math.nextDown(boundary), boundary, Math.nextUp(boundary), 1e9}) {
                assertMatchesOriginal(mask, threshold);
            }
            Mat exact = mask.clone();
            Mat above = mask.clone();
            try {
                GrabCutPieceSlicer.fillHoles(exact, boundary);
                GrabCutPieceSlicer.fillHoles(above, Math.nextUp(boundary));
                assertEquals(0, exact.get(30, 30)[0]);
                assertEquals(255, above.get(30, 30)[0]);
            } finally {
                exact.release();
                above.release();
            }
        } finally {
            contours.forEach(MatOfPoint::release);
            hierarchy.release();
            mask.release();
        }
    }

    @Test
    void fillsVariedMasksLikeOriginal() {
        Random random = new Random(9821);
        for (int sample = 0; sample < 30; sample++) {
            Mat mask = Mat.zeros(150, 200, CvType.CV_8UC1);
            try {
                for (int shape = 0; shape < 90; shape++) {
                    Point center = new Point(random.nextInt(mask.cols()), random.nextInt(mask.rows()));
                    Imgproc.circle(mask, center, 1 + random.nextInt(20),
                            new Scalar(random.nextBoolean() ? 255 : 0), Imgproc.FILLED);
                }
                for (double threshold : new double[]{0, 40, 200, 1200, 1e9}) {
                    assertMatchesOriginal(mask, threshold);
                }
            } finally {
                mask.release();
            }
        }
    }

    private static void assertMatchesOriginal(Mat input, double maximumArea) {
        Mat expected = input.clone();
        Mat actual = input.clone();
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        try {
            Imgproc.findContours(expected, contours, hierarchy, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_SIMPLE);
            for (int index = 0; index < contours.size(); index++) {
                if (hierarchy.get(0, index)[3] >= 0 && Imgproc.contourArea(contours.get(index)) < maximumArea) {
                    Imgproc.drawContours(expected, contours, index, new Scalar(255), Imgproc.FILLED);
                }
            }
            GrabCutPieceSlicer.fillHoles(actual, maximumArea);
            assertEquals(0.0, Core.norm(expected, actual, Core.NORM_INF), "threshold " + maximumArea);
        } finally {
            contours.forEach(MatOfPoint::release);
            hierarchy.release();
            expected.release();
            actual.release();
        }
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
    void preservesExactWarmTableContoursAndMask() throws NoSuchAlgorithmException {
        Mat photo = table(WOOD);
        List<MatOfPoint> pieces = List.of();
        try {
            drawPiece(photo, 80, 100);
            drawPiece(photo, 350, 100);
            pieces = slice(photo).orElseThrow();

            assertEquals(2, pieces.size());
            assertEquals(List.of(
                    "27755a0b6377a26d4b693f202ce432a134f134e08dd2214c239e3f1725e8f6df",
                    "1f8c022836b626f70b2abf0e0952c3f16ff09d112c2f9ca377eec0269ca70c29",
                    "223bdb1d15c81980342b7e875933b5f1cb70ef248dfe171b648b1629c894f4da"),
                    fingerprints(photo, pieces));
        } finally {
            pieces.forEach(MatOfPoint::release);
            photo.release();
        }
    }

    @Test
    void sharedLabProducesByteIdenticalWarmthAndRidges() {
        Mat photo = table(WOOD);
        drawPiece(photo, 80, 100);
        drawPiece(photo, 350, 100);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100);
        GrabCutPieceSlicer slicer = new GrabCutPieceSlicer(photo, size);
        Mat originalWarmth = null;
        Mat originalRidges = null;
        Mat sharedLab = new Mat();
        Mat sharedWarmth = null;
        Mat sharedRidges = null;
        try {
            originalWarmth = originalWarmth(photo);
            originalRidges = originalRidges(photo, size);
            Imgproc.cvtColor(photo, sharedLab, Imgproc.COLOR_BGR2Lab);
            sharedWarmth = GrabCutPieceSlicer.warmthFromLab(sharedLab);
            sharedRidges = slicer.ridgesFromLab(sharedLab);

            assertArrayEquals(floatBits(originalWarmth), floatBits(sharedWarmth));
            assertArrayEquals(bytes(originalRidges), bytes(sharedRidges));
        } finally {
            photo.release();
            if (originalWarmth != null) {
                originalWarmth.release();
            }
            if (originalRidges != null) {
                originalRidges.release();
            }
            sharedLab.release();
            if (sharedWarmth != null) {
                sharedWarmth.release();
            }
            if (sharedRidges != null) {
                sharedRidges.release();
            }
        }
    }

    private static Mat originalWarmth(Mat image) {
        Mat lab = new Mat();
        Mat lightness = new Mat();
        Mat yellowness = new Mat();
        Mat warmth = new Mat();
        try {
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            Core.extractChannel(lab, lightness, 0);
            Core.extractChannel(lab, yellowness, 2);
            Core.max(lightness, new Scalar(50), lightness);
            yellowness.convertTo(yellowness, CvType.CV_32F, 1, -128);
            lightness.convertTo(lightness, CvType.CV_32F);
            Core.divide(yellowness, lightness, warmth);
            return warmth;
        } catch (RuntimeException | Error exception) {
            warmth.release();
            throw exception;
        } finally {
            lab.release();
            lightness.release();
            yellowness.release();
        }
    }

    private static Mat originalRidges(
            Mat image, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        Mat lab = new Mat();
        Mat lightness = new Mat();
        Mat kernel = null;
        Mat ridges = new Mat();
        try {
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            Core.extractChannel(lab, lightness, 0);
            int radius = Math.max(1, (int) Math.round(
                    5 * Math.sqrt((double) size.width() * size.height() / (200.0 * 175))));
            int kernelSize = 2 * radius + 1;
            kernel = Imgproc.getStructuringElement(
                    Imgproc.MORPH_ELLIPSE, new Size(kernelSize, kernelSize));
            Imgproc.morphologyEx(lightness, lightness, Imgproc.MORPH_BLACKHAT, kernel);
            lightness.convertTo(ridges, CvType.CV_8U, 3);
            return ridges;
        } catch (RuntimeException | Error exception) {
            ridges.release();
            throw exception;
        } finally {
            lab.release();
            lightness.release();
            if (kernel != null) {
                kernel.release();
            }
        }
    }

    private static int[] floatBits(Mat image) {
        float[] values = new float[(int) image.total()];
        image.get(0, 0, values);
        int[] bits = new int[values.length];
        for (int index = 0; index < values.length; index++) {
            bits[index] = Float.floatToRawIntBits(values[index]);
        }
        return bits;
    }

    private static byte[] bytes(Mat image) {
        byte[] values = new byte[(int) image.total()];
        image.get(0, 0, values);
        return values;
    }

    private static List<String> fingerprints(Mat photo, List<MatOfPoint> pieces)
            throws NoSuchAlgorithmException {
        List<String> fingerprints = new ArrayList<>();
        for (MatOfPoint piece : pieces) {
            assertEquals(CvType.CV_32SC2, piece.type());
            StringBuilder coordinates = new StringBuilder();
            for (Point point : piece.toArray()) {
                coordinates.append((int) point.x).append(',').append((int) point.y).append(';');
            }
            fingerprints.add(sha256(coordinates.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }

        Mat mask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        try {
            Imgproc.fillPoly(mask, pieces, new Scalar(255));
            byte[] pixels = new byte[(int) mask.total()];
            mask.get(0, 0, pixels);
            fingerprints.add(sha256(pixels));
        } finally {
            mask.release();
        }
        return fingerprints;
    }

    private static String sha256(byte[] input) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    }

    @Test
    void removesShadedWoodFromSocketsWhereTheTableIsPalerThanElsewhere() {
        Mat photo = table(WOOD);
        try {
            Imgproc.rectangle(photo, new Point(0, 0), new Point(330, 499), PALE_WOOD, Imgproc.FILLED);
            drawPiece(photo, 80, 100);
            Imgproc.circle(photo, new Point(179, 145), 22, SHADED_WOOD, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(180, 120), new Point(205, 170), PALE_WOOD, Imgproc.FILLED);

            List<MatOfPoint> pieces = slice(photo).orElseThrow();

            assertEquals(1, pieces.size());
            MatOfPoint2f outline = new MatOfPoint2f(pieces.get(0).toArray());
            assertTrue(Imgproc.pointPolygonTest(outline, new Point(168, 145), false) < 0,
                    "the socket should not be part of the piece");
            outline.release();
        } finally {
            photo.release();
        }
    }

    @Test
    void boardOnlySlicingDoesNotReturnOutsidePieces() {
        Mat photo = table(WOOD);
        try {
            drawPiece(photo, 80, 100);
            drawPiece(photo, 730, 340);
            var pieces = GrabCutPieceSlicer.sliceOnBoard(photo, REGION, BOARD,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100), null).orElseThrow();
            try {
                assertEquals(1, pieces.size());
                assertTrue(Imgproc.boundingRect(pieces.get(0)).x >= 700);
            } finally {
                pieces.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void cutsOffShadowedTableThatLooksTooGreyToBeWood() {
        Mat photo = table(WOOD);
        try {
            drawPiece(photo, 80, 100);
            // the shadow of a socket running into a neighbour's closes off a patch of lit table below the piece
            Imgproc.rectangle(photo, new Point(100, 190), new Point(160, 222), new Scalar(105, 117, 157),
                    Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(113, 190), new Point(147, 209), WOOD, Imgproc.FILLED);

            List<MatOfPoint> pieces = GrabCutPieceSlicer.slice(
                    photo, REGION, BOARD, new LoosePieceDetectionPipeline.PieceSizeEstimate(130, 130)).orElseThrow();

            assertEquals(1, pieces.size());
            Rect bounds = Imgproc.boundingRect(pieces.get(0));
            assertTrue(bounds.y + bounds.height <= 194, "the shadow should not be part of the piece: " + bounds);
            assertTrue(bounds.y + bounds.height >= 186, "the bottom edge should be kept: " + bounds);
        } finally {
            photo.release();
        }
    }

    @Test
    void cutsOnlyPatchesThatDifferInColourFromThePieceAlongAVisibleEdge() {
        Mat photo = new Mat(200, 300, CvType.CV_8UC3, WOOD);
        Mat kept = Mat.zeros(photo.size(), CvType.CV_8UC1);
        Mat removed = Mat.zeros(photo.size(), CvType.CV_8UC1);
        try {
            Rect body = new Rect(50, 50, 100, 90);
            Rect dimPart = new Rect(50, 140, 100, 20);
            Rect table = new Rect(150, 50, 20, 80);
            Imgproc.rectangle(photo, body, new Scalar(173, 182, 215), Imgproc.FILLED);
            Imgproc.rectangle(photo, dimPart, new Scalar(112, 122, 155), Imgproc.FILLED);
            Imgproc.rectangle(kept, body, new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(removed, dimPart, new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(removed, table, new Scalar(255), Imgproc.FILLED);

            new GrabCutPieceSlicer(photo, new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 90))
                    .keepUnconvincing(photo, kept, removed);

            assertEquals(0, removed.get(150, 100)[0], "a dim part of the piece's own colour should be kept");
            assertEquals(255, removed.get(90, 160)[0], "table should still be cut off");
        } finally {
            photo.release();
            kept.release();
            removed.release();
        }
    }

    @Test
    void splitsTouchingPiecesThatPerspectiveMakesSmall() {
        Mat photo = table(WOOD);
        try {
            // pieces at the far (top) edge of this table look much smaller than at the board
            Point[] tilted = {new Point(250, 250), new Point(650, 250), new Point(750, 490), new Point(150, 490)};
            drawPiece(photo, 80, 40);
            drawPiece(photo, 186, 48);
            Imgproc.rectangle(photo, new Point(179, 80), new Point(186, 87), PALE, Imgproc.FILLED);

            List<MatOfPoint> pieces = GrabCutPieceSlicer.slice(
                    photo, REGION, tilted, new LoosePieceDetectionPipeline.PieceSizeEstimate(160, 160)).orElseThrow();

            assertEquals(2, pieces.size());
        } finally {
            photo.release();
        }
    }

    @Test
    void slicesSmallPiecesAndMapsThemBackToTheOriginalPhoto() {
        Mat photo = new Mat(240, 400, CvType.CV_8UC3, WOOD);
        try {
            Imgproc.rectangle(photo, new Point(90, 90), new Point(114, 111), PALE, Imgproc.FILLED);
            Point[] region = corners(50, 50, 350, 210);
            Point[] board = corners(260, 140, 320, 200);
            // A 22 px short side forces an enlarged crop; returned contours must map back to photo coordinates.
            List<MatOfPoint> pieces = GrabCutPieceSlicer.slice(photo, region, board,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(25, 22)).orElseThrow();
            try {
                assertEquals(1, pieces.size());
                Rect bounds = Imgproc.boundingRect(pieces.get(0));
                assertTrue(Math.abs(bounds.x - 90) <= 3, bounds.toString());
                assertTrue(Math.abs(bounds.y - 90) <= 3, bounds.toString());
                assertTrue(Math.abs(bounds.width - 25) <= 5, bounds.toString());
                assertTrue(Math.abs(bounds.height - 22) <= 5, bounds.toString());
            } finally {
                pieces.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void declinesSmallPiecesOnColdTablesAndInvalidSizes() {
        Mat photo = new Mat(240, 400, CvType.CV_8UC3, new Scalar(180, 90, 40));
        try {
            Point[] region = corners(50, 50, 350, 210);
            Point[] board = corners(260, 140, 320, 200);
            assertTrue(GrabCutPieceSlicer.slice(photo, region, board,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(25, 22)).isEmpty());
            assertTrue(GrabCutPieceSlicer.slice(photo, region, board,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(0, 22)).isEmpty());
        } finally {
            photo.release();
        }
    }

    @Test
    void acceptsDominantModeratelyWarmWood() {
        Mat photo = table(new Scalar(100, 140, 175));
        try {
            drawPiece(photo, 80, 100);
            List<MatOfPoint> pieces = slice(photo).orElseThrow();
            try {
                assertEquals(1, pieces.size());
                assertTrue(Imgproc.boundingRect(pieces.get(0)).contains(new Point(130, 145)));
            } finally {
                pieces.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void declinesNeutralTables() {
        Mat photo = table(new Scalar(120, 120, 120));
        try {
            drawPiece(photo, 80, 100);
            assertTrue(slice(photo).isEmpty());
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

    @Test
    void declinesColdTableEvenWhenWarmArtworkIsPresent() {
        Mat photo = table(new Scalar(180, 90, 40));
        try {
            Imgproc.rectangle(photo, new Point(700, 300), new Point(880, 480), WOOD, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(80, 100), new Point(180, 190), WOOD, Imgproc.FILLED);

            assertTrue(slice(photo).isEmpty());
        } finally {
            photo.release();
        }
    }

    @Test
    void excludesReferenceFromWarmSlicer() {
        Mat photo = table(WOOD);
        List<MatOfPoint> baseline = List.of();
        List<MatOfPoint> excluded = List.of();
        List<MatOfPoint> away = List.of();
        try {
            drawPiece(photo, 80, 100);
            drawPiece(photo, 350, 100);
            var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100);
            baseline = GrabCutPieceSlicer.slice(photo, REGION, BOARD, size).orElseThrow();
            excluded = GrabCutPieceSlicer.slice(photo, REGION, BOARD, size,
                    corners(55, 60, 210, 220)).orElseThrow();
            away = GrabCutPieceSlicer.slice(photo, REGION, BOARD, size,
                    corners(910, 10, 950, 60)).orElseThrow();
            assertEquals(2, baseline.size());
            assertEquals(1, excluded.size());
            assertTrue(Imgproc.boundingRect(excluded.get(0)).x > 300);
            assertEquals(baseline.size(), away.size());
        } finally {
            baseline.forEach(MatOfPoint::release);
            excluded.forEach(MatOfPoint::release);
            away.forEach(MatOfPoint::release);
            photo.release();
        }
    }

    @Test
    void ignoresNarrowBoxSideWithoutDiscardingNearbyPiece() {
        Mat photo = table(WOOD);
        List<MatOfPoint> pieces = List.of();
        try {
            Imgproc.rectangle(photo, new Point(220, 40), new Point(630, 140), PALE, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(220, 150), new Point(440, 200), PALE, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(445, 150), new Point(590, 200), PALE, Imgproc.FILLED);
            drawPiece(photo, 620, 150);
            pieces = GrabCutPieceSlicer.slice(photo, REGION, BOARD,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100),
                    corners(220, 40, 630, 140)).orElseThrow();
            assertEquals(1, pieces.size());
            assertTrue(Imgproc.boundingRect(pieces.get(0)).contains(new Point(670, 190)));
        } finally {
            pieces.forEach(MatOfPoint::release);
            photo.release();
        }
    }

    @Test
    void retainsLongPiecesWhenTheEstimatedPieceSizeIsLong() {
        Mat photo = table(WOOD);
        List<MatOfPoint> pieces = List.of();
        List<MatOfPoint> away = List.of();
        try {
            Imgproc.rectangle(photo, new Point(80, 100), new Point(229, 154), PALE, Imgproc.FILLED);
            pieces = GrabCutPieceSlicer.slice(photo, REGION, BOARD,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(150, 55),
                    corners(70, 20, 240, 90)).orElseThrow();
            assertEquals(1, pieces.size());
            assertTrue(Imgproc.boundingRect(pieces.get(0)).contains(new Point(150, 125)));
            away = GrabCutPieceSlicer.slice(photo, REGION, BOARD,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100),
                    corners(350, 20, 520, 90)).orElseThrow();
            assertEquals(1, away.size());
            assertTrue(Imgproc.boundingRect(away.get(0)).contains(new Point(150, 125)));
        } finally {
            pieces.forEach(MatOfPoint::release);
            away.forEach(MatOfPoint::release);
            photo.release();
        }
    }

    @Test
    void excludesReferenceFromWarmTableEstimate() {
        Mat photo = table(new Scalar(180, 90, 40));
        Imgproc.rectangle(photo, new Point(5, 5), new Point(895, 315), WOOD, Imgproc.FILLED);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100);
        try {
            List<MatOfPoint> unmasked = GrabCutPieceSlicer.slice(photo, REGION, BOARD, size).orElseThrow();
            unmasked.forEach(MatOfPoint::release);
            assertTrue(GrabCutPieceSlicer.slice(photo, REGION, BOARD, size,
                    corners(5, 5, 895, 315)).isEmpty());
        } finally {
            photo.release();
        }
    }

    @Test
    void declinesWhenTheBoardCoversTheSamplingRegion() {
        Mat photo = table(WOOD);
        try {
            assertTrue(GrabCutPieceSlicer.slice(photo, REGION, REGION,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100)).isEmpty());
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
        return new Point[]{
                new Point(left, top), new Point(right, top), new Point(right, bottom), new Point(left, bottom)
        };
    }
}
