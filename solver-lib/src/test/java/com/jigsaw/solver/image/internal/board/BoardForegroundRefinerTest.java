package com.jigsaw.solver.image.internal.board;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardForegroundRefinerTest {
    private static final Scalar TABLE = new Scalar(60, 110, 170);
    private static final Rect PUZZLE = new Rect(100, 100, 600, 400);
    private static final Rect LEFTOVER_TABLE = new Rect(700, 200, 60, 200);
    private static final Rect LOOSE_PIECE = new Rect(830, 250, 50, 50);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void experimentalFallbackDoesNotEnableDestructiveClassification() {
        assertTrue(BoardForegroundRefiner.requiresRestorationOnly(
                Map.of("flowApplied", true, "flowFallbackApplied", true)));
        assertTrue(BoardForegroundRefiner.requiresRestorationOnly(
                Map.of("flowApplied", false, "flowFallbackApplied", false)));
        assertFalse(BoardForegroundRefiner.requiresRestorationOnly(
                Map.of("flowApplied", true, "flowFallbackApplied", false)));
    }

    @Test
    void preservesPartialAlphaAndReportsCalibrationEvidence() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat foreground = new Mat();
        Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
        foreground.put(100, 100, new byte[]{80, 120, (byte) 160, 100});
        try {
            BoardForegroundRefiner.Result result = BoardForegroundRefiner.refine(board, foreground, board,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(40, 40));
            try {
                assertEquals(100, result.mask().get(100, 100)[0]);
                assertEquals("refined-mask", result.report().get("outcome"));
                assertFalse(((List<?>) result.report().get("calibrationAttempts")).isEmpty());
            } finally {
                result.mask().release();
                result.correctedReference().release();
            }

        } finally {
            foreground.release();
            board.release();
        }
    }

    @Test
    void restoresMatchedArtworkWithoutAddingTexturedTableMismatchedColorOrUncoveredReference() {
        try (BoardForegroundRefiner.MatScope scope = new BoardForegroundRefiner.MatScope()) {
            Mat board = scope.add(new Mat(120, 160, CvType.CV_8UC3, new Scalar(200, 200, 200)));
            Mat reference = scope.add(board.clone());
            Mat original = scope.add(Mat.zeros(board.size(), CvType.CV_8U));
            for (int y = 20; y < 70; y++) {
                for (int x = 100; x < 150; x++) {
                    byte value = (byte) ((x + y) % 2 == 0 ? 184 : 216);
                    board.put(y, x, new byte[]{value, value, value});
                }
            }
            scope.add(reference.submat(new Rect(20, 75, 30, 30))).setTo(new Scalar(0, 0, 0));
            scope.add(board.submat(new Rect(100, 80, 40, 30))).setTo(new Scalar(100, 100, 100));
            original.put(40, 120, 255);
            original.put(90, 120, 255);
            Mat originalSnapshot = scope.add(original.clone());
            Mat result = scope
                    .add(BoardForegroundRefiner.restoreReferenceMatchedArtwork(board, original, reference, 48));

            assertEquals(255, result.get(40, 40)[0], "Restore smooth artwork matching the reference.");
            assertEquals(0, result.get(40, 130)[0], "Similar table color alone is insufficient.");
            assertEquals(0, result.get(90, 130)[0], "Reject a color mismatch.");
            assertEquals(0, result.get(90, 35)[0], "Do not restore uncovered reference pixels.");
            assertEquals(255, result.get(40, 120)[0], "Preserve existing foreground despite texture mismatch.");
            assertEquals(255, result.get(90, 120)[0], "Preserve existing foreground despite color mismatch.");
            assertEquals(0, Core.norm(originalSnapshot, original, Core.NORM_INF));
        }
    }

    @Test
    void excessiveAreaChangeIsRejectedWithoutCountingPartialAlphaAsForegroundChange() {
        Mat original = new Mat(10, 10, CvType.CV_8U, new Scalar(255));
        Mat candidate = original.clone();
        Mat changed = candidate.submat(new Rect(0, 0, 4, 9));
        try {
            changed.setTo(new Scalar(0));
            candidate.put(9, 9, 220);
            assertEquals(0.36, BoardForegroundRefiner.changedAreaFraction(original, candidate));
            assertTrue(BoardForegroundRefiner.excessiveChange(
                    BoardForegroundRefiner.changedAreaFraction(original, candidate)));
            candidate.put(0, 0, 255);
            assertFalse(BoardForegroundRefiner.excessiveChange(
                    BoardForegroundRefiner.changedAreaFraction(original, candidate)));
        } finally {
            changed.release();
            candidate.release();
            original.release();
        }
    }

    @Test
    void preservesOriginalWhereReferenceIsUncoveredOrAlphaIsPartial() {
        Mat original = new Mat(10, 10, CvType.CV_8U, new Scalar(255));
        Mat mask = Mat.zeros(10, 10, CvType.CV_8U);
        Mat rgba = new Mat(10, 10, CvType.CV_8UC4, new Scalar(80, 90, 100, 255));
        Mat reference = new Mat(10, 10, CvType.CV_8UC3, new Scalar(80, 90, 100));
        rgba.put(2, 2, new byte[]{80, 90, 100, 120});
        reference.put(1, 1, new byte[]{0, 0, 0});
        try {
            BoardForegroundRefiner.preserveUncertain(mask, original, rgba, reference);
            assertEquals(255, mask.get(1, 1)[0]);
            assertEquals(120, mask.get(2, 2)[0]);
            assertEquals(0, mask.get(3, 3)[0]);
        } finally {
            reference.release();
            rgba.release();
            mask.release();
            original.release();
        }
    }

    @Test
    void releasesScopedMatsOnFailureAndPreservesTransferredOutput() {
        Mat temporary = new Mat(10, 10, CvType.CV_8U, new Scalar(1));
        Mat output = new Mat(10, 10, CvType.CV_8U, new Scalar(1));
        try {
            assertThrows(IllegalStateException.class, () -> {
                try (BoardForegroundRefiner.MatScope scope = new BoardForegroundRefiner.MatScope()) {
                    scope.add(temporary);
                    scope.add(output);
                    scope.keep(output);
                    throw new IllegalStateException("simulated failure");
                }
            });
            assertTrue(temporary.empty());
            assertFalse(output.empty());
        } finally {
            temporary.release();
            output.release();
        }
    }

    @Test
    void repeatedRefinementReturnsOwnedResultsAndKeepsInputsUnchanged() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat foreground = new Mat();
        Mat firstMask = null;
        Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
        try {
            for (int iteration = 0; iteration < 2; iteration++) {
                BoardForegroundRefiner.Result result = BoardForegroundRefiner.refine(board, foreground, board,
                        new LoosePieceDetectionPipeline.PieceSizeEstimate(40, 40));
                try {
                    assertFalse(result.mask().empty());
                    assertFalse(result.correctedReference().empty());
                    assertTrue(result.note().contains("about 48 pieces"));
                    assertEquals(255, foreground.get(0, 0)[3]);
                    if (firstMask == null) {
                        firstMask = result.mask().clone();
                    } else {
                        assertEquals(0, Core.norm(firstMask, result.mask(), Core.NORM_INF));
                    }
                } finally {
                    result.mask().release();
                    result.correctedReference().release();
                }
            }
        } finally {
            if (firstMask != null) {
                firstMask.release();
            }
            foreground.release();
            board.release();
        }
    }

    @Test
    void unsuccessfulRefinementLeavesInputsUsable() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat reference = new Mat(240, 320, CvType.CV_8UC3, new Scalar(10, 20, 30));
        Mat foreground = new Mat();
        Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
        try {
            BoardForegroundRefiner.Result result = BoardForegroundRefiner.refine(board, foreground, reference,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(40, 40));
            assertNull(result.mask());
            assertNull(result.correctedReference());
            assertFalse(result.note().isBlank());
            assertEquals(255, foreground.get(0, 0)[3]);
            assertFalse(board.empty());
            assertFalse(reference.empty());
        } finally {
            foreground.release();
            reference.release();
            board.release();
        }
    }

    @Test
    void declinesRefinementWhenPieceScaleIsMissingOrInvalid() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat foreground = new Mat();
        Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
        try {
            for (LoosePieceDetectionPipeline.PieceSizeEstimate size : new LoosePieceDetectionPipeline.PieceSizeEstimate[]{
                    null, new LoosePieceDetectionPipeline.PieceSizeEstimate(0, 40),
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(200, 40),
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(5, 5)}) {
                BoardForegroundRefiner.Result result = BoardForegroundRefiner.refine(board, foreground, board, size);
                try {
                    assertNull(result.mask());
                    assertFalse(result.correctedReference().empty());
                    assertTrue(result.note().contains("piece size estimate"));
                } finally {
                    result.correctedReference().release();
                }
            }
            assertEquals(255, foreground.get(0, 0)[3]);
        } finally {
            foreground.release();
            board.release();
        }
    }

    @Test
    void reportsTheDetectedScaleRatherThanAFixedPuzzleCount() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat foreground = new Mat();
        Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
        try {
            BoardForegroundRefiner.Result result = BoardForegroundRefiner.refine(board, foreground, board,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(60, 40));
            try {
                assertTrue(result.note().contains("about 32 pieces"));
                assertFalse(result.mask().empty());
            } finally {
                result.mask().release();
                result.correctedReference().release();
            }
        } finally {
            foreground.release();
            board.release();
        }
    }

    @Test
    void removesLeftoverTableAndFloatingPiecesThatDifferFromTheReference() {
        Mat artwork = new Mat(PUZZLE.height / 20, PUZZLE.width / 20, CvType.CV_8UC3);
        Core.setRNGSeed(7);
        Core.randu(artwork, 0, 90);
        Imgproc.resize(artwork, artwork, PUZZLE.size(), 0, 0, Imgproc.INTER_NEAREST);
        Core.add(artwork, new Scalar(110, 40, 10), artwork);

        Mat board = new Mat(600, 1000, CvType.CV_8UC3, TABLE);
        artwork.copyTo(board.submat(PUZZLE));
        board.submat(LOOSE_PIECE).setTo(new Scalar(40, 200, 40));
        Mat reference = board.clone();
        reference.submat(LOOSE_PIECE).setTo(TABLE);
        reference.submat(LEFTOVER_TABLE).setTo(new Scalar(150, 70, 40));
        Mat mask = Mat.zeros(board.size(), CvType.CV_8U);
        for (Rect region : new Rect[]{PUZZLE, LEFTOVER_TABLE, LOOSE_PIECE}) {
            mask.submat(region).setTo(new Scalar(255));
        }

        Mat refined = BoardForegroundRefiner.snapToEdges(
                board, BoardForegroundRefiner.classify(board, mask, reference, 100), 100);

        assertTrue(coverage(refined, PUZZLE) > 0.97, "puzzle kept: " + coverage(refined, PUZZLE));
        assertTrue(coverage(refined, LEFTOVER_TABLE) < 0.1, "table: " + coverage(refined, LEFTOVER_TABLE));
        assertTrue(coverage(refined, LOOSE_PIECE) < 0.05, "loose: " + coverage(refined, LOOSE_PIECE));
    }

    @Test
    void removesTheWholeGapWhenTheReferenceExplainsOnlyPartOfItAsArtwork() {
        Scalar artworkColor = new Scalar(150, 70, 40);
        Rect gap = new Rect(300, 250, 90, 60);
        Rect matchedByReference = new Rect(300, 250, 45, 60);
        Mat board = new Mat(600, 1000, CvType.CV_8UC3, TABLE);
        board.submat(PUZZLE).setTo(artworkColor);
        board.submat(gap).setTo(TABLE);
        Mat reference = board.clone();
        reference.submat(gap).setTo(artworkColor);
        reference.submat(matchedByReference).setTo(TABLE);
        Mat mask = Mat.zeros(board.size(), CvType.CV_8U);
        mask.submat(PUZZLE).setTo(new Scalar(255));

        Mat refined = BoardForegroundRefiner.classify(board, mask, reference, 100);

        assertTrue(coverage(refined, gap) < 0.1, "gap: " + coverage(refined, gap));
        assertTrue(coverage(refined, PUZZLE) > 0.95, "puzzle kept: " + coverage(refined, PUZZLE));
    }

    @Test
    void removesAPieceBridgedByTableThatTheReferenceNearlyExplains() {
        Scalar artworkColor = new Scalar(150, 70, 40);
        Rect bridge = new Rect(700, 260, 60, 30);
        Rect piece = new Rect(760, 250, 50, 50);
        Mat board = new Mat(600, 1000, CvType.CV_8UC3, TABLE);
        board.submat(PUZZLE).setTo(artworkColor);
        board.submat(piece).setTo(artworkColor);
        Mat reference = board.clone();
        reference.submat(piece).setTo(TABLE);
        reference.submat(bridge).setTo(new Scalar(78, 112, 163));
        Mat mask = Mat.zeros(board.size(), CvType.CV_8U);
        for (Rect region : new Rect[]{PUZZLE, bridge, piece}) {
            mask.submat(region).setTo(new Scalar(255));
        }

        Mat refined = BoardForegroundRefiner.classify(board, mask, reference, 100);

        assertTrue(coverage(refined, piece) < 0.05, "loose: " + coverage(refined, piece));
        assertTrue(coverage(refined, PUZZLE) > 0.95, "puzzle kept: " + coverage(refined, PUZZLE));
    }

    @Test
    void removesPieceSizedAreasHangingByABridgeButKeepsSmallerOnes() {
        Scalar artworkColor = new Scalar(150, 70, 40);
        Rect pieceNeck = new Rect(700, 180, 40, 20);
        Rect piece = new Rect(740, 155, 70, 70);
        Rect tabNeck = new Rect(700, 390, 30, 20);
        Rect tab = new Rect(730, 380, 40, 40);
        Mat board = new Mat(600, 1000, CvType.CV_8UC3, TABLE);
        Mat mask = Mat.zeros(board.size(), CvType.CV_8U);
        for (Rect region : new Rect[]{PUZZLE, pieceNeck, piece, tabNeck, tab}) {
            board.submat(region).setTo(artworkColor);
            mask.submat(region).setTo(new Scalar(255));
        }

        Mat refined = BoardForegroundRefiner.classify(board, mask, board.clone(), 100);

        assertTrue(coverage(refined, piece) < 0.05, "piece: " + coverage(refined, piece));
        assertTrue(coverage(refined, tab) > 0.95, "tab kept: " + coverage(refined, tab));
    }

    @Test
    // Exercise the private implementation against an independent OpenCV reference.
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
    void largeComponentsMatchesPerLabelComparison() throws Exception {
        Mat parent = Mat.zeros(105, 107, CvType.CV_8U);
        Mat mask = parent.submat(new Rect(1, 1, 104, 102));
        for (int y = 0; y < 90; y += 4) {
            for (int x = 0; x < 100; x += 4) {
                mask.put(y, x, 127);
            }
        }
        mask.submat(new Rect(0, 94, 4, 2)).setTo(new Scalar(255));
        mask.put(96, 4, 1); // Diagonally connected under the default eight-connectivity.
        var method = BoardForegroundRefiner.class.getDeclaredMethod(
                "largeComponents", BoardForegroundRefiner.MatScope.class, Mat.class, double.class);
        method.setAccessible(true);
        for (double minimum : new double[]{0, 1, 1.5, 8, 9, Double.POSITIVE_INFINITY, Double.NaN}) {
            Mat labels = new Mat();
            Mat stats = new Mat();
            Mat centroids = new Mat();
            int count = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids);
            Mat expected = Mat.zeros(mask.size(), CvType.CV_8U);
            for (int label = 1; label < count; label++) {
                if (stats.get(label, Imgproc.CC_STAT_AREA)[0] >= minimum) {
                    Mat component = new Mat();
                    Core.compare(labels, new Scalar(label), component, Core.CMP_EQ);
                    Core.bitwise_or(expected, component, expected);
                    component.release();
                }
            }
            try (BoardForegroundRefiner.MatScope scope = new BoardForegroundRefiner.MatScope()) {
                Mat actual = (Mat) method.invoke(null, scope, mask, minimum);
                assertEquals(0, Core.norm(expected, actual, Core.NORM_INF), "minimum " + minimum);
            }
            labels.release();
            stats.release();
            centroids.release();
            expected.release();
        }
        mask.release();
        parent.release();
    }

    @Test
    // Compare the private parallel implementation against sequential results.
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
    void parallelNormalizedBlurMatchesSequentialBits() throws Exception {
        Mat image = new Mat(61, 79, CvType.CV_32FC3);
        float[] pixels = new float[61 * 79 * 3];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = (float) (Math.sin(i * 0.123) * 90);
        }
        image.put(0, 0, pixels);
        Mat mask = Mat.zeros(image.size(), CvType.CV_8U);
        var method = BoardForegroundRefiner.class.getDeclaredMethod(
                "normalizedBlur", BoardForegroundRefiner.MatScope.class, Mat.class, Mat.class, double.class);
        method.setAccessible(true);
        for (boolean hasSamples : new boolean[]{false, true}) {
            if (hasSamples) {
                mask.submat(new Rect(3, 5, 40, 30)).setTo(new Scalar(255));
                mask.submat(new Rect(50, 42, 15, 12)).setTo(new Scalar(127));
            }
            for (double sigma : new double[]{1.2, 6, 10}) {
                Mat weight = new Mat();
                mask.convertTo(weight, CvType.CV_32F, 1.0 / 255);
                Mat weights = new Mat();
                Core.merge(List.of(weight, weight, weight), weights);
                Mat expected = new Mat();
                Core.multiply(image, weights, expected);
                Imgproc.GaussianBlur(expected, expected, new Size(), sigma);
                Imgproc.GaussianBlur(weights, weights, new Size(), sigma);
                Core.add(weights, new Scalar(1e-6, 1e-6, 1e-6), weights);
                Core.divide(expected, weights, expected);
                try (BoardForegroundRefiner.MatScope scope = new BoardForegroundRefiner.MatScope()) {
                    Mat actual = (Mat) method.invoke(null, scope, image, mask, sigma);
                    float[] expectedPixels = new float[pixels.length];
                    float[] actualPixels = new float[pixels.length];
                    expected.get(0, 0, expectedPixels);
                    actual.get(0, 0, actualPixels);
                    for (int i = 0; i < pixels.length; i++) {
                        assertEquals(Float.floatToRawIntBits(expectedPixels[i]),
                                Float.floatToRawIntBits(actualPixels[i]),
                                "pixel " + i + ", sigma " + sigma + ", samples " + hasSamples);
                    }
                }
                weight.release();
                weights.release();
                expected.release();
            }
        }
        image.release();
        mask.release();
    }

    private static double coverage(Mat mask, Rect region) {
        return (double) Core.countNonZero(mask.submat(region)) / region.area();
    }
}
