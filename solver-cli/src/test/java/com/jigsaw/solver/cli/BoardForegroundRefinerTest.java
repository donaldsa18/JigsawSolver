package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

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
            for (LoosePieceDetectionPipeline.PieceSizeEstimate size : new LoosePieceDetectionPipeline.PieceSizeEstimate[] {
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
        for (Rect region : new Rect[] {PUZZLE, LEFTOVER_TABLE, LOOSE_PIECE}) {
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
        for (Rect region : new Rect[] {PUZZLE, bridge, piece}) {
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
        for (Rect region : new Rect[] {PUZZLE, pieceNeck, piece, tabNeck, tab}) {
            board.submat(region).setTo(artworkColor);
            mask.submat(region).setTo(new Scalar(255));
        }

        Mat refined = BoardForegroundRefiner.classify(board, mask, board.clone(), 100);

        assertTrue(coverage(refined, piece) < 0.05, "piece: " + coverage(refined, piece));
        assertTrue(coverage(refined, tab) > 0.95, "tab kept: " + coverage(refined, tab));
    }

    private static double coverage(Mat mask, Rect region) {
        return (double) Core.countNonZero(mask.submat(region)) / region.area();
    }
}
