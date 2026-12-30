package com.jigsaw.solver.image.internal.solve.slot;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.board.BoardGridSlots;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PieceGeometrySupport;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.AcceptanceThresholds;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardSlotMatcherTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void sizesRotatedPiecesUsingTheirSilhouetteRatherThanTheirBoundingRectangle() throws IOException {
        Mat mask = Mat.zeros(29, 29, CvType.CV_8UC1);
        MatOfPoint diamond = new MatOfPoint(
                new Point(14, 0), new Point(28, 14), new Point(14, 28), new Point(0, 14));
        try {
            Imgproc.fillPoly(mask, List.of(diamond), new Scalar(255));
            Point[] silhouette = PieceGeometrySupport.silhouette(mask);
            assertEquals(1, PieceGeometrySupport.destinationScale(silhouette, 1, 20, 20, 45, false), 0.001);
            assertTrue(PieceGeometrySupport.destinationScale(silhouette, 1, 10, 10, 45, false) < 0.65);
            Point[] asymmetric = {
                    new Point(0, 0), new Point(50, 0), new Point(50, 5),
                    new Point(5, 5), new Point(5, 30), new Point(0, 30)};
            assertEquals(0.481, PieceGeometrySupport.destinationScale(asymmetric, 1, 20, 20, 30, false), 0.001);
            assertEquals(0.422, PieceGeometrySupport.destinationScale(asymmetric, 1, 20, 20, 30, true), 0.001);
        } finally {
            diamond.release();
            mask.release();
        }
    }

    @Test
    void ignoresSubthresholdAlphaWhenFindingPieceBounds() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(20, 100, 200));
        Mat clean = Mat.zeros(30, 40, CvType.CV_8UC4);
        Mat content = clean.submat(new Rect(8, 6, 20, 15));
        content.setTo(new Scalar(20, 100, 200, 9));
        content.release();
        Mat noisy = clean.clone();
        noisy.put(0, 0, 20, 100, 200, 8);
        Mat empty = new Mat(30, 40, CvType.CV_8UC4, new Scalar(20, 100, 200, 8));
        PieceCandidate candidate = candidate("piece");
        try {
            var matcher = new BoardSlotMatcher();
            var gap = rectangleGap(40, 40, 50, 50);
            var thresholds = new AcceptanceThresholds(0, 0);
            var expected = matcher.match(board, board, board, List.of(gap), List.of(candidate),
                    Map.of("piece", clean), true, thresholds, true);
            var actual = matcher.match(board, board, board, List.of(gap), List.of(candidate),
                    Map.of("piece", noisy), true, thresholds, true);
            assertEquals(expected, actual);
            assertThrows(IllegalArgumentException.class, () -> matcher.match(
                    board, board, board, List.of(gap), List.of(candidate), Map.of("piece", empty),
                    true, thresholds, true));
        } finally {
            board.release();
            clean.release();
            noisy.release();
            empty.release();
            candidate.close();
        }
    }

    @Test
    void reusesPreviouslyAlignedReferenceWithoutFeatureRegistration() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(20, 20, 20));
        Mat reference = new Mat(180, 180, CvType.CV_8UC3, new Scalar(30, 170, 220));
        Mat wrongSize = new Mat(179, 180, CvType.CV_8UC3, new Scalar(30, 170, 220));
        Mat piece = coloredPiece(new Scalar(30, 170, 220));
        PieceCandidate candidate = candidate("piece");
        var gap = rectangleGap(40, 40, 50, 50);
        try {
            BoardSlotMatcher matcher = new BoardSlotMatcher();
            var thresholds = new AcceptanceThresholds(0, 0);
            var unaligned = matcher.match(board, board, reference, List.of(gap), List.of(candidate),
                    Map.of("piece", piece), false, thresholds);
            assertFalse(unaligned.colorAvailable());
            var aligned = matcher.match(board, board, reference, List.of(gap), List.of(candidate),
                    Map.of("piece", piece), false, thresholds, true);
            assertTrue(aligned.colorAvailable());
            assertTrue(aligned.note().contains("previously aligned"));
            assertTrue(aligned.matches().get(0).colorSimilarity() != null);
            assertThrows(IllegalArgumentException.class,
                    () -> matcher.match(board, board, wrongSize, List.of(gap), List.of(candidate),
                            Map.of("piece", piece), false, thresholds, true));
        } finally {
            board.release();
            reference.release();
            wrongSize.release();
            piece.release();
            candidate.close();
        }
    }

    @Test
    void histogramComparesMaskedLabDistributionsIndependentlyOfPixelOrder() {
        Mat reference = new Mat(10, 20, CvType.CV_8UC3, new Scalar(80, 40, 200));
        Mat piece = new Mat(10, 20, CvType.CV_8UC3, new Scalar(160, 200, 40));
        Mat mask = new Mat(10, 20, CvType.CV_8UC1, new Scalar(255));
        Mat referenceHalf = reference.submat(new Rect(10, 0, 10, 10));
        Mat pieceHalf = piece.submat(new Rect(10, 0, 10, 10));
        try {
            referenceHalf.setTo(new Scalar(160, 200, 40));
            pieceHalf.setTo(new Scalar(80, 40, 200));
            var baseline = ArtworkSimilarity.forAlgorithm(JigsawImageService.SolveAlgorithm.BASELINE);
            var histogram = ArtworkSimilarity.forAlgorithm(JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM);
            assertTrue(baseline.compare(piece, reference, mask) < 0.1);
            assertEquals(1, histogram.compare(piece, reference, mask), 0.0001);
            pieceHalf.setTo(new Scalar(160, 200, 40));
            assertTrue(histogram.compare(piece, reference, mask) < 0.8);
            Mat leftOnly = mask.submat(new Rect(0, 0, 10, 10));
            try {
                leftOnly.setTo(new Scalar(0));
                assertEquals(1, histogram.compare(piece, reference, mask), 0.0001);
            } finally {
                leftOnly.release();
            }
        } finally {
            referenceHalf.release();
            pieceHalf.release();
            reference.release();
            piece.release();
            mask.release();
        }
    }

    @Test
    void histogramAlgorithmRanksReferenceColoredPieceFirst() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(30, 170, 220));
        Mat correct = coloredPiece(new Scalar(30, 170, 220));
        Mat wrong = coloredPiece(new Scalar(220, 30, 30));
        PieceCandidate correctCandidate = candidate("correct");
        PieceCandidate wrongCandidate = candidate("wrong");
        try {
            var result = new BoardSlotMatcher(JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM).match(
                    board, board, board, List.of(rectangleGap(40, 40, 50, 50)),
                    List.of(correctCandidate, wrongCandidate), Map.of("correct", correct, "wrong", wrong),
                    false, new AcceptanceThresholds(0, 0), true);
            assertEquals("correct", result.matches().get(0).pieceId());
            assertTrue(result.matches().get(0).colorSimilarity() > result.matches().get(1).colorSimilarity());
        } finally {
            board.release();
            correct.release();
            wrong.release();
            correctCandidate.close();
            wrongCandidate.close();
        }
    }

    @Test
    void ranksTheCorrectlyRotatedAndColoredPieceFirst() {
        Mat board = Mat.zeros(180, 180, CvType.CV_8UC3);
        Mat reference = new Mat();
        Mat correctPiece = coloredPiece(new Scalar(30, 170, 220));
        Mat wrongPiece = coloredPiece(new Scalar(220, 30, 30));
        MatOfPoint gapPolygon = rotatedPiecePolygon(37);
        PieceCandidate correctCandidate = candidate("correct-piece");
        PieceCandidate wrongCandidate = candidate("wrong-piece");
        try {
            Imgproc.fillPoly(board, List.of(gapPolygon), new Scalar(30, 170, 220));
            board.copyTo(reference);
            BoardPieceTracer.BoundaryTrace gap = new BoardPieceTracer.BoundaryTrace(
                    gapPolygon.toArray(), Imgproc.boundingRect(gapPolygon), 1);
            double firstGapPointX = gap.polygon()[0].x;
            double firstGapPointY = gap.polygon()[0].y;

            BoardSlotMatcher.Result result = new BoardSlotMatcher().match(
                    board,
                    board,
                    reference,
                    List.of(gap),
                    List.of(correctCandidate, wrongCandidate),
                    Map.of("correct-piece", correctPiece, "wrong-piece", wrongPiece));

            assertEquals(2, result.matches().size());
            assertTrue(result.colorAvailable());
            BoardSlotMatch top = result.matches().get(0);
            assertEquals("correct-piece", top.pieceId());
            assertTrue(top.colorSimilarity() > 0.95);
            double halfTurnAngle = top.rotationDegrees() % 180;
            double distanceToThirtySeven = Math.abs(halfTurnAngle - 37);
            double distanceToThreeTwentyThree = Math.abs(halfTurnAngle - 143);
            assertTrue(Math.min(distanceToThirtySeven, distanceToThreeTwentyThree) <= 6,
                    "Expected the free-angle search to recover the non-quarter-turn orientation");
            assertTrue(result.matches().get(1).score() < top.score());
            assertEquals(firstGapPointX, gap.polygon()[0].x);
            assertEquals(firstGapPointY, gap.polygon()[0].y);
        } finally {
            correctCandidate.close();
            wrongCandidate.close();
            board.release();
            reference.release();
            correctPiece.release();
            wrongPiece.release();
            gapPolygon.release();
        }
    }

    @Test
    void matchesFlippedRotatedSilhouetteWithoutUsingBacksideColor() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(25, 100, 220));
        Mat piece = Mat.zeros(100, 100, CvType.CV_8UC4);
        Point[] shape = {
                new Point(12, 12), new Point(83, 12), new Point(83, 27), new Point(40, 27),
                new Point(40, 44), new Point(58, 44), new Point(58, 67), new Point(12, 67)
        };
        MatOfPoint source = new MatOfPoint(shape);
        PieceCandidate candidate = candidate("face-down");
        PieceCandidate polygonCandidate = new PieceCandidate(
                new PuzzlePiece("legacy", new NormalizedBounds(0, 0, 0.5, 0.5), 4, 1),
                new MatOfPoint(shape), new Rect(0, 0, 100, 100));
        Mat unavailableReference = new Mat(140, 160, CvType.CV_8UC3, new Scalar(255, 255, 255));
        MatOfPoint mirroredGap = new MatOfPoint();
        try {
            Imgproc.fillPoly(piece, List.of(source), new Scalar(20, 20, 20, 255));
            double angle = Math.toRadians(30);
            Point[] target = new Point[shape.length];
            for (int i = 0; i < shape.length; i++) {
                double x = 99 - shape[i].x - 50;
                double y = shape[i].y - 50;
                target[i] = new Point(90 + x * Math.cos(angle) - y * Math.sin(angle),
                        90 + x * Math.sin(angle) + y * Math.cos(angle));
            }
            mirroredGap.fromArray(target);
            var gap = new BoardPieceTracer.BoundaryTrace(target, Imgproc.boundingRect(mirroredGap), 1);
            var result = new BoardSlotMatcher().match(
                    board, board, board, List.of(gap), List.of(candidate), Map.of("face-down", piece));

            var match = result.matches().get(0);
            assertTrue(match.flipped(), "The asymmetric silhouette must be mirrored before rotation");
            assertNull(match.colorSimilarity(), "The visible back must not be compared to reference artwork");
            assertTrue(match.shapeOverlap() > 0.85);
            assertTrue(Math.abs(match.rotationDegrees() - 330) <= 5);
            assertTrue(match.globallyAssigned());
            assertTrue(result.note().contains("hidden artwork is unknown"));
            var histogram = new BoardSlotMatcher(JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM).match(
                    board, board, board, List.of(gap), List.of(candidate), Map.of("face-down", piece));
            assertTrue(histogram.matches().get(0).flipped());
            assertNull(histogram.matches().get(0).colorSimilarity());
            var disabled = new BoardSlotMatcher().match(
                    board, board, board, List.of(gap), List.of(candidate), Map.of("face-down", piece), false);
            assertFalse(disabled.matches().get(0).flipped());
            assertTrue(disabled.matches().get(0).shapeOverlap() < match.shapeOverlap());
            assertTrue(disabled.note().contains("Flipped-piece matching is disabled"));
            var legacy = new BoardSlotMatcher().match(
                    board, board, unavailableReference, List.of(gap), List.of(polygonCandidate), Map.of());
            assertFalse(legacy.colorAvailable());
            assertTrue(legacy.matches().get(0).flipped());
            assertNull(legacy.matches().get(0).colorSimilarity());
        } finally {
            board.release();
            piece.release();
            source.release();
            mirroredGap.release();
            candidate.close();
            polygonCandidate.close();
            unavailableReference.release();
        }
    }

    @Test
    void largeGridShortlistAlsoConsidersFlippedPieces() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(25, 100, 220));
        Mat piece = Mat.zeros(100, 100, CvType.CV_8UC4);
        Point[] shape = {
                new Point(12, 12), new Point(83, 12), new Point(83, 27), new Point(40, 27),
                new Point(40, 44), new Point(58, 44), new Point(58, 67), new Point(12, 67)
        };
        MatOfPoint source = new MatOfPoint(shape);
        Point[] target = new Point[shape.length];
        for (int i = 0; i < shape.length; i++) {
            target[i] = new Point(40 + 99 - shape[i].x, 40 + shape[i].y);
        }
        MatOfPoint gapPolygon = new MatOfPoint(target);
        List<PieceCandidate> candidates = new ArrayList<>();
        Map<String, Mat> pieces = new java.util.HashMap<>();
        try {
            Imgproc.fillPoly(piece, List.of(source), new Scalar(20, 20, 20, 255));
            for (int i = 0; i < 13; i++) {
                String id = "piece-" + i;
                candidates.add(candidate(id));
                pieces.put(id, piece);
            }
            var gap = new BoardPieceTracer.BoundaryTrace(target, Imgproc.boundingRect(gapPolygon), 1);
            var result = new BoardSlotMatcher().match(
                    board, board, board, java.util.Collections.nCopies(33, gap), candidates, pieces);
            assertEquals(33 * 13, result.matches().size());
            assertTrue(result.note().contains("Large grid"));
            assertTrue(result.matches().stream().allMatch(BoardSlotMatch::flipped));
            assertTrue(result.matches().stream().allMatch(match -> match.colorSimilarity() == null));
            var disabled = new BoardSlotMatcher().match(
                    board, board, board, java.util.Collections.nCopies(33, gap), candidates, pieces, false);
            assertEquals(33 * 13, disabled.matches().size());
            assertTrue(disabled.matches().stream().noneMatch(BoardSlotMatch::flipped));
        } finally {
            candidates.forEach(PieceCandidate::close);
            board.release();
            piece.release();
            source.release();
            gapPolygon.release();
        }
    }

    @Test
    void continuesWithShapeRankingWhenReferenceColorCannotBeAligned() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat reference = new Mat(140, 160, CvType.CV_8UC3, new Scalar(255, 255, 255));
        Mat canonicalPiece = coloredPiece(new Scalar(30, 170, 220));
        MatOfPoint gapPolygon = new MatOfPoint(
                new Point(45, 45), new Point(115, 45), new Point(115, 115), new Point(45, 115));
        PieceCandidate candidate = candidate("piece");
        try {
            BoardPieceTracer.BoundaryTrace gap = new BoardPieceTracer.BoundaryTrace(
                    gapPolygon.toArray(), Imgproc.boundingRect(gapPolygon), 1);
            BoardSlotMatcher.Result result = new BoardSlotMatcher().match(
                    board, board, reference, List.of(gap), List.of(candidate), Map.of("piece", canonicalPiece));

            assertEquals(1, result.matches().size());
            assertFalse(result.colorAvailable());
            assertNull(result.matches().get(0).colorSimilarity());
            assertTrue(result.note().contains("reference image") || result.note().contains("color alignment"));
        } finally {
            candidate.close();
            board.release();
            reference.release();
            canonicalPiece.release();
            gapPolygon.release();
        }
    }

    @Test
    void usesWorkspacePixelsForCandidatesWithoutCanonicalCutouts() {
        Mat board = new Mat(100, 100, CvType.CV_8UC3, new Scalar(30, 170, 220));
        Mat workspace = new Mat(100, 250, CvType.CV_8UC3, new Scalar(220, 30, 30));
        Mat reference = board.clone();
        Rect bounds = new Rect(160, 20, 40, 40);
        Mat region = workspace.submat(bounds);
        region.setTo(new Scalar(30, 170, 220));
        region.release();
        MatOfPoint contour = new MatOfPoint(new Point(160, 20), new Point(199, 20),
                new Point(199, 59), new Point(160, 59));
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece", new NormalizedBounds(0.64, 0.2, 0.16, 0.4), 4, 1),
                contour, bounds);
        MatOfPoint otherContour = new MatOfPoint(new Point(10, 20), new Point(49, 20),
                new Point(49, 59), new Point(10, 59));
        PieceCandidate otherCandidate = new PieceCandidate(
                new PuzzlePiece("other", new NormalizedBounds(0.04, 0.2, 0.16, 0.4), 4, 1),
                otherContour, new Rect(10, 20, 40, 40));
        try {
            BoardSlotMatcher.Result result = new BoardSlotMatcher().match(
                    board, workspace, reference, List.of(rectangleGap(20, 20, 40, 40)),
                    List.of(candidate, otherCandidate), Map.of());

            assertTrue(result.colorAvailable());
            assertEquals("piece", result.matches().get(0).pieceId());
            assertTrue(result.matches().get(0).colorSimilarity() > 0.99);
            assertTrue(result.matches().get(1).flipped()
                    ? result.matches().get(1).colorSimilarity() == null
                    : result.matches().get(1).colorSimilarity() < 0.9);
        } finally {
            candidate.close();
            otherCandidate.close();
            board.release();
            workspace.release();
            reference.release();
        }
    }

    @Test
    void parallelScoringMatchesSequentialPairsAndPreservesOrder() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(30, 170, 220));
        Mat unalignedReference = new Mat(140, 160, CvType.CV_8UC3, new Scalar(255, 255, 255));
        Mat samePiece = coloredPiece(new Scalar(30, 170, 220));
        Mat otherPiece = coloredPiece(new Scalar(220, 30, 30));
        List<MatOfPoint> polygons = List.of(rotatedPiecePolygon(0), rotatedPiecePolygon(23), rotatedPiecePolygon(67));
        List<PieceCandidate> candidates = List.of(candidate("piece-z"), candidate("piece-a"), candidate("piece-b"));
        Map<String, Mat> canonical = Map.of("piece-z", samePiece, "piece-a", samePiece, "piece-b", otherPiece);
        try {
            List<BoardPieceTracer.BoundaryTrace> gaps = polygons.stream()
                    .map(polygon -> new BoardPieceTracer.BoundaryTrace(
                            polygon.toArray(), Imgproc.boundingRect(polygon), 0.9))
                    .toList();
            BoardSlotMatcher matcher = new BoardSlotMatcher();
            AcceptanceThresholds permissive = new AcceptanceThresholds(0, 0);
            for (Mat reference : List.of(board, unalignedReference)) {
                List<BoardSlotMatch> sequential = new ArrayList<>();
                for (int slot = 0; slot < gaps.size(); slot++) {
                    for (PieceCandidate candidate : candidates) {
                        BoardSlotMatch pair = matcher.match(
                                board, board, reference, List.of(gaps.get(slot)), List.of(candidate), canonical,
                                true, permissive)
                                .matches().get(0);
                        sequential.add(new BoardSlotMatch(
                                String.format("slot-%04d", slot + 1), pair.pieceId(), pair.rotationDegrees(),
                                pair.shapeOverlap(), pair.outsideSlotFraction(), pair.colorSimilarity(),
                                pair.score(), 0, 0, false, pair.flipped()));
                    }
                }
                assertEquals(sequential.get(0).score(), sequential.get(1).score());
                List<BoardSlotMatch> expected = BoardSlotMatcher.rankBySlotConfidence(sequential);
                for (int repetition = 0; repetition < 2; repetition++) {
                    assertEquals(expected, matcher.match(
                            board, board, reference, gaps, candidates, canonical, true, permissive).matches());
                }
            }
        } finally {
            candidates.forEach(PieceCandidate::close);
            polygons.forEach(Mat::release);
            board.release();
            unalignedReference.release();
            samePiece.release();
            otherPiece.release();
        }
    }

    @Test
    void globallyAssignsDistinctPiecesInsteadOfTakingEachSlotsLocalWinner() {
        List<BoardSlotMatch> ranked = BoardSlotMatcher.rankBySlotConfidence(List.of(
                match("slot-0001", "piece-a", 0.90),
                match("slot-0001", "piece-b", 0.80),
                match("slot-0002", "piece-a", 0.85),
                match("slot-0002", "piece-b", 0.20)));

        assertTrue(isAssigned(ranked, "slot-0001", "piece-b"),
                "The second-best local candidate should be selected when it improves the global assignment");
        assertTrue(isAssigned(ranked, "slot-0002", "piece-a"));
        assertEquals(2, ranked.stream().filter(BoardSlotMatch::globallyAssigned).count());
    }

    @Test
    void abstainsWhenTheBestScoreIsBelowTheMinimum() {
        List<BoardSlotMatch> ranked = BoardSlotMatcher.rankBySlotConfidence(
                List.of(match("slot-0001", "piece-a", 0.54)),
                new AcceptanceThresholds(0.55, 0.05));

        assertFalse(ranked.get(0).eligible());
        assertFalse(ranked.get(0).globallyAssigned());
    }

    @Test
    void abstainsWhenTopCandidatesAreTooClose() {
        List<BoardSlotMatch> ranked = BoardSlotMatcher.rankBySlotConfidence(List.of(
                match("slot-0001", "piece-a", 0.80),
                match("slot-0001", "piece-b", 0.78)),
                new AcceptanceThresholds(0.55, 0.05));

        assertEquals(0.02, ranked.get(0).slotMargin(), 0.000001);
        assertTrue(ranked.stream().noneMatch(BoardSlotMatch::eligible));
        assertTrue(ranked.stream().noneMatch(BoardSlotMatch::globallyAssigned));
    }

    @Test
    void defaultThresholdAcceptsModerateMarginsButRejectsCloserCandidates() {
        JigsawImageService.SolveOptions options = JigsawImageService.SolveOptions.defaults();
        List<BoardSlotMatch> ranked = BoardSlotMatcher.rankBySlotConfidence(List.of(
                match("slot-0001", "piece-a", 0.80),
                match("slot-0001", "piece-b", 0.78),
                match("slot-0002", "piece-c", 0.80),
                match("slot-0002", "piece-d", 0.795)),
                new AcceptanceThresholds(options.minimumScore(), options.minimumMargin()));

        assertTrue(isAssigned(ranked, "slot-0001", "piece-a"));
        assertTrue(ranked.stream().filter(match -> match.slotId().equals("slot-0002"))
                .noneMatch(BoardSlotMatch::eligible));
    }

    @Test
    void acceptsAUniqueCandidateUsingItsScoreThreshold() {
        List<BoardSlotMatch> ranked = BoardSlotMatcher.rankBySlotConfidence(
                List.of(match("slot-0001", "piece-a", 0.70)),
                new AcceptanceThresholds(0.55, 0.05));

        assertTrue(ranked.get(0).eligible());
        assertTrue(ranked.get(0).globallyAssigned());
    }

    @Test
    void splitsConnectedOpeningIntoSavedGridCells() {
        var gap = rectangleGap(40, 40, 80, 80);
        Mat foreground = foregroundWithGap(160, 160, new Rect(40, 40, 80, 80));
        try {
            var slots = BoardGridSlots.split(160, 160, 4, 4, List.of(gap), foreground);
            assertEquals(4, slots.size());
            assertEquals(List.of(40, 80, 40, 80), slots.stream().map(slot -> slot.bounds().x).toList());
            assertEquals(List.of(40, 40, 80, 80), slots.stream().map(slot -> slot.bounds().y).toList());
            assertTrue(slots.stream().allMatch(slot -> slot.bounds().width <= 40 && slot.bounds().height <= 40));
        } finally {
            foreground.release();
        }
    }

    @Test
    void excludesInteriorCellsAndEmptyBoardsWithoutSolvedEdges() {
        var gap = rectangleGap(40, 40, 120, 120);
        Mat foreground = foregroundWithGap(200, 200, new Rect(40, 40, 120, 120));
        Mat empty = Mat.zeros(200, 200, CvType.CV_8UC1);
        try {
            var slots = BoardGridSlots.split(200, 200, 5, 5, List.of(gap), foreground);
            assertEquals(8, slots.size());
            assertFalse(slots.stream().anyMatch(slot -> slot.bounds().x == 80 && slot.bounds().y == 80));
            assertTrue(BoardGridSlots.split(200, 200, 5, 5, List.of(gap), empty).isEmpty());
            assertThrows(IllegalArgumentException.class,
                    () -> BoardGridSlots.split(200, 200, 5, 5, List.of(gap), null));
        } finally {
            foreground.release();
            empty.release();
        }
    }

    @Test
    void rejectsPlacementsThatOnlyTouchAnUnconfirmedSuggestion() throws IOException {
        var gap = rectangleGap(40, 40, 120, 80);
        Mat foreground = Mat.zeros(160, 200, CvType.CV_8UC1);
        Imgproc.rectangle(foreground, new Rect(0, 0, 40, 160), new Scalar(255), Imgproc.FILLED);
        PieceCandidate first = squareCandidate("first", 40);
        PieceCandidate second = squareCandidate("second", 40);
        Mat image = new Mat(40, 40, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            var slots = List.of(rectangleGap(40, 40, 40, 40), rectangleGap(80, 40, 40, 40));
            var firstMatch = new BoardSlotMatch(
                    "slot-0001", "first", 0, 1, 0, 1.0, 1, 1, 0, true);
            var secondMatch = new BoardSlotMatch(
                    "slot-0002", "second", 0, 1, 0, 1.0, 1, 1, 0, true);
            var size = new AnnotationData.EstimatedPieceSize(40, 40);
            var result = BoardPlacementRefiner.refine(200, 160, 5, 4, List.of(gap), foreground, slots,
                    size, size, List.of(first, second), Map.of("first", image, "second", image),
                    List.of(firstMatch, secondMatch));
            assertTrue(result.matches().get(0).globallyAssigned());
            assertFalse(result.matches().get(1).globallyAssigned());
            assertEquals(1, result.rejected());
        } finally {
            foreground.release();
            first.close();
            second.close();
            image.release();
        }
    }

    @Test
    void fitsGridPlacementsAgainstCompletedPiecesAndEachOther() throws IOException {
        var gap = rectangleGap(40, 40, 80, 80);
        Mat foreground = foregroundWithGap(160, 160, new Rect(40, 40, 80, 80));
        var slots = BoardGridSlots.split(160, 160, 4, 4, List.of(gap), foreground);
        List<PieceCandidate> candidates = new ArrayList<>();
        Map<String, Mat> pieces = new java.util.HashMap<>();
        List<BoardSlotMatch> matches = new ArrayList<>();
        try {
            for (int index = 0; index < 4; index++) {
                String id = "piece-" + index;
                candidates.add(squareCandidate(id, 30));
                pieces.put(id, new Mat(30, 30, CvType.CV_8UC4, new Scalar(0, 0, 200, 255)));
                matches.add(new BoardSlotMatch(
                        String.format("slot-%04d", index + 1), id, 0, 1, 0, 1.0, 1, 1, 0, true));
            }
            var size = new AnnotationData.EstimatedPieceSize(30, 30);
            var result = BoardPlacementRefiner.refine(160, 160, 4, 4, List.of(gap), foreground, slots,
                    size, size, candidates, pieces, matches);

            assertEquals(0, result.rejected());
            assertEquals(4, result.matches().stream().filter(BoardSlotMatch::globallyAssigned).count());
            var first = result.matches().get(0);
            assertTrue(first.targetX() >= 54 && first.targetX() <= 57);
            assertTrue(first.targetY() >= 54 && first.targetY() <= 57);
            boolean[][] occupied = new boolean[160][160];
            for (int y = 0; y < 160; y++) {
                for (int x = 0; x < 160; x++) {
                    occupied[y][x] = x < 40 || x >= 120 || y < 40 || y >= 120;
                }
            }
            var sprite = new java.awt.image.BufferedImage(30, 30, java.awt.image.BufferedImage.TYPE_INT_ARGB);
            var spriteGraphics = sprite.createGraphics();
            spriteGraphics.setColor(java.awt.Color.WHITE);
            spriteGraphics.fillRect(0, 0, 30, 30);
            spriteGraphics.dispose();
            for (int i = 0; i < result.matches().size(); i++) {
                var placed = result.matches().get(i);
                assertTrue(placed.targetX() >= 54 && placed.targetX() <= 106);
                assertTrue(placed.targetY() >= 54 && placed.targetY() <= 106);
                var rendered = new java.awt.image.BufferedImage(160, 160, java.awt.image.BufferedImage.TYPE_INT_ARGB);
                var graphics = rendered.createGraphics();
                graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,
                        java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                var transform = new java.awt.geom.AffineTransform();
                transform.translate(placed.targetX(), placed.targetY());
                transform.rotate(-Math.toRadians(placed.rotationDegrees()));
                transform.translate(-15, -15);
                graphics.drawImage(sprite, transform, null);
                graphics.dispose();
                int area = 0;
                int overlap = 0;
                for (int y = 0; y < 160; y++) {
                    for (int x = 0; x < 160; x++) {
                        if ((rendered.getRGB(x, y) >>> 24) > 8) {
                            area++;
                            if (occupied[y][x]) {
                                overlap++;
                            }
                            occupied[y][x] = true;
                        }
                    }
                }
                assertTrue(overlap <= area * 0.01,
                        "Rendered piece overlaps occupied pixels by " + overlap + "/" + area);
                for (int j = 0; j < i; j++) {
                    var previous = result.matches().get(j);
                    assertTrue(Math.abs(placed.targetX() - previous.targetX()) >= 28
                            || Math.abs(placed.targetY() - previous.targetY()) >= 28);
                }
            }
        } finally {
            candidates.forEach(PieceCandidate::close);
            pieces.values().forEach(Mat::release);
            foreground.release();
        }
    }

    @Test
    void rejectsPieceThatCannotFitWithoutOverlappingBoard() throws IOException {
        var gap = rectangleGap(40, 40, 40, 40);
        Mat foreground = foregroundWithGap(160, 160, new Rect(40, 40, 40, 40));
        var slots = BoardGridSlots.split(160, 160, 4, 4, List.of(gap), foreground);
        PieceCandidate candidate = squareCandidate("piece", 50);
        Mat canonical = new Mat(50, 50, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            var match = new BoardSlotMatch(
                    "slot-0001", "piece", 0, 1, 0, 1.0, 1, 1, 0, true);
            var size = new AnnotationData.EstimatedPieceSize(50, 50);
            var result = BoardPlacementRefiner.refine(160, 160, 4, 4, List.of(gap), foreground, slots,
                    size, size, List.of(candidate), Map.of("piece", canonical), List.of(match));

            assertEquals(1, result.rejected());
            assertFalse(result.matches().get(0).globallyAssigned());
            assertNull(result.matches().get(0).targetX());
        } finally {
            candidate.close();
            canonical.release();
            foreground.release();
        }
    }

    @Test
    void fitsTheFlippedSilhouetteRatherThanTheVisibleBack() throws IOException {
        var gap = rectangleGap(40, 40, 40, 40);
        Mat foreground = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        Mat image = Mat.zeros(30, 30, CvType.CV_8UC4);
        Point[] points = {new Point(0, 0), new Point(29, 0), new Point(29, 8),
                new Point(10, 8), new Point(10, 29), new Point(0, 29)};
        MatOfPoint shape = new MatOfPoint(points);
        Point[] mirrored = new Point[points.length];
        for (int i = 0; i < points.length; i++) {
            mirrored[i] = new Point(40 + 29 - points[i].x, 40 + points[i].y);
        }
        MatOfPoint opening = new MatOfPoint(mirrored);
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("piece", new NormalizedBounds(0, 0, 0.1, 0.1), 4, 1),
                new MatOfPoint(points), new Rect(0, 0, 30, 30));
        try {
            Imgproc.fillPoly(image, List.of(shape), new Scalar(80, 80, 80, 255));
            Imgproc.fillPoly(foreground, List.of(opening), new Scalar(0));
            var size = new AnnotationData.EstimatedPieceSize(30, 30);
            var normal = new BoardSlotMatch(
                    "slot-0001", "piece", 0, 1, 0, null, 1, 1, 0, true, false);
            var flipped = new BoardSlotMatch(
                    "slot-0001", "piece", 0, 1, 0, null, 1, 1, 0, true, true);
            var unflippedResult = BoardPlacementRefiner.refine(160, 160, 4, 4, List.of(gap), foreground,
                    List.of(gap), size, size, List.of(candidate), Map.of("piece", image), List.of(normal));
            var flippedResult = BoardPlacementRefiner.refine(160, 160, 4, 4, List.of(gap), foreground,
                    List.of(gap), size, size, List.of(candidate), Map.of("piece", image), List.of(flipped));
            assertFalse(unflippedResult.matches().get(0).globallyAssigned());
            assertTrue(flippedResult.matches().get(0).globallyAssigned());
            assertTrue(flippedResult.matches().get(0).flipped());
        } finally {
            foreground.release();
            image.release();
            shape.release();
            opening.release();
            candidate.close();
        }
    }

    @Test
    void triesAnotherUnreservedPieceWhenAssignedPieceDoesNotFit() throws IOException {
        var gap = rectangleGap(40, 40, 40, 40);
        Mat foreground = foregroundWithGap(160, 160, new Rect(40, 40, 40, 40));
        var slots = BoardGridSlots.split(160, 160, 4, 4, List.of(gap), foreground);
        PieceCandidate large = squareCandidate("large", 50);
        PieceCandidate small = squareCandidate("small", 30);
        Mat largeImage = new Mat(50, 50, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        Mat smallImage = new Mat(30, 30, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            var original = new BoardSlotMatch(
                    "slot-0001", "large", 0, 1, 0, 1.0, 1, 1, 0, true);
            var alternative = new BoardSlotMatch(
                    "slot-0001", "small", 0, 0.9, 0, 1.0, 0.9, 2, 0, false);
            var size = new AnnotationData.EstimatedPieceSize(50, 50);
            var result = BoardPlacementRefiner.refine(160, 160, 4, 4, List.of(gap), foreground, slots,
                    size, size, List.of(large, small), Map.of("large", largeImage, "small", smallImage),
                    List.of(original, alternative));

            assertEquals(0, result.rejected());
            assertFalse(result.matches().get(0).globallyAssigned());
            assertTrue(result.matches().get(1).globallyAssigned());
            assertTrue(result.matches().get(1).targetX() != null);
        } finally {
            large.close();
            small.close();
            largeImage.release();
            smallImage.release();
            foreground.release();
        }
    }

    @Test
    void reassignsAPieceFreedByAnInfeasibleLaterSlot() throws IOException {
        Mat foreground = new Mat(160, 200, CvType.CV_8UC1, new Scalar(255));
        PieceCandidate large = squareCandidate("large", 50);
        PieceCandidate small = squareCandidate("small", 30);
        Mat largeImage = new Mat(50, 50, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        Mat smallImage = new Mat(30, 30, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            Imgproc.rectangle(foreground, new Rect(40, 40, 40, 40), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(foreground, new Rect(90, 40, 10, 40), new Scalar(0), Imgproc.FILLED);
            var first = rectangleGap(40, 40, 40, 40);
            var second = rectangleGap(80, 40, 40, 40);
            var assignedLarge = new BoardSlotMatch(
                    "slot-0001", "large", 0, 1, 0, 1.0, 1, 1, 0, true);
            var alternateSmall = new BoardSlotMatch(
                    "slot-0001", "small", 0, 0.9, 0, 1.0, 0.9, 2, 0, false);
            var assignedSmall = new BoardSlotMatch(
                    "slot-0002", "small", 0, 1, 0, 1.0, 1, 1, 0, true);
            var size = new AnnotationData.EstimatedPieceSize(50, 50);
            var result = BoardPlacementRefiner.refine(200, 160, 5, 4,
                    List.of(first, second), foreground, List.of(first, second), size, size,
                    List.of(large, small), Map.of("large", largeImage, "small", smallImage),
                    List.of(assignedLarge, alternateSmall, assignedSmall));

            assertFalse(result.matches().get(0).globallyAssigned());
            assertTrue(result.matches().get(1).globallyAssigned());
            assertFalse(result.matches().get(2).globallyAssigned());
            assertEquals(1, result.rejected());
        } finally {
            foreground.release();
            large.close();
            small.close();
            largeImage.release();
            smallImage.release();
        }

    }

    @Test
    void preservesSuccessfulPlacementOrderAcrossReassignmentRounds() throws IOException {
        Mat foreground = new Mat(160, 200, CvType.CV_8UC1, new Scalar(255));
        PieceCandidate large = squareCandidate("large", 50);
        PieceCandidate small = squareCandidate("small", 30);
        PieceCandidate other = squareCandidate("other", 30);
        Mat largeImage = new Mat(50, 50, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        Mat smallImage = new Mat(30, 30, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            Imgproc.rectangle(foreground, new Rect(40, 40, 40, 40), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(foreground, new Rect(120, 40, 40, 40), new Scalar(0), Imgproc.FILLED);
            var first = rectangleGap(40, 40, 40, 40);
            var second = rectangleGap(120, 40, 40, 40);
            var original = new BoardSlotMatch(
                    "slot-0001", "large", 0, 1, 0, 1.0, 1, 1, 0, true);
            var alternative = new BoardSlotMatch(
                    "slot-0001", "small", 0, 0.9, 0, 1.0, 0.9, 2, 0, false);
            var later = new BoardSlotMatch(
                    "slot-0002", "other", 0, 1, 0, 1.0, 1, 1, 0, true);
            var size = new AnnotationData.EstimatedPieceSize(50, 50);
            var result = BoardPlacementRefiner.refine(200, 160, 5, 4,
                    List.of(first, second), foreground, List.of(first, second), size, size,
                    List.of(large, small, other),
                    Map.of("large", largeImage, "small", smallImage, "other", smallImage),
                    List.of(original, alternative, later));

            assertEquals(List.of("other", "small"),
                    result.suggestions().stream().map(BoardSlotMatch::pieceId).toList());
            assertEquals(List.of("large", "small", "other"),
                    result.matches().stream().map(BoardSlotMatch::pieceId).toList());
        } finally {
            foreground.release();
            large.close();
            small.close();
            other.close();
            largeImage.release();
            smallImage.release();
        }
    }

    @Test
    void assignsAnInitiallyUnassignedSlotAfterTheOriginalFitFails() throws IOException {
        Mat foreground = new Mat(160, 200, CvType.CV_8UC1, new Scalar(255));
        PieceCandidate piece = squareCandidate("piece", 30);
        Mat image = new Mat(30, 30, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            Imgproc.rectangle(foreground, new Rect(50, 40, 10, 40), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(foreground, new Rect(80, 40, 40, 40), new Scalar(0), Imgproc.FILLED);
            var first = rectangleGap(40, 40, 40, 40);
            var second = rectangleGap(80, 40, 40, 40);
            var original = new BoardSlotMatch(
                    "slot-0001", "piece", 0, 1, 0, 1.0, 1, 1, 0, true);
            var alternate = new BoardSlotMatch(
                    "slot-0002", "piece", 0, 0.9, 0, 1.0, 0.9, 1, 0, false);
            var size = new AnnotationData.EstimatedPieceSize(30, 30);
            var result = BoardPlacementRefiner.refine(200, 160, 5, 4,
                    List.of(first, second), foreground, List.of(first, second), size, size,
                    List.of(piece), Map.of("piece", image), List.of(original, alternate));

            assertFalse(result.matches().get(0).globallyAssigned());
            assertTrue(result.matches().get(1).globallyAssigned());
        } finally {
            foreground.release();
            piece.close();
            image.release();
        }
    }

    @Test
    void foregroundMaskPreventsPlacementsOverAnOccupiedIslandInsideAGapContour() throws IOException {
        var gap = rectangleGap(40, 40, 80, 80);
        Mat foreground = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        PieceCandidate candidate = squareCandidate("piece", 30);
        Mat canonical = new Mat(30, 30, CvType.CV_8UC4, new Scalar(0, 0, 200, 255));
        try {
            Imgproc.rectangle(foreground, new Rect(40, 40, 80, 80), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(foreground, new Rect(55, 55, 10, 10), new Scalar(255), Imgproc.FILLED);
            var slots = BoardGridSlots.split(160, 160, 4, 4, List.of(gap), foreground);
            var match = new BoardSlotMatch(
                    "slot-0001", "piece", 0, 1, 0, 1.0, 1, 1, 0, true);
            var size = new AnnotationData.EstimatedPieceSize(30, 30);
            var result = BoardPlacementRefiner.refine(160, 160, 4, 4, List.of(gap), foreground, slots,
                    size, size, List.of(candidate), Map.of("piece", canonical), List.of(match));

            assertEquals(1, result.rejected());
            assertFalse(result.matches().get(0).globallyAssigned());
        } finally {
            foreground.release();
            candidate.close();
            canonical.release();
        }
    }

    private static Mat foregroundWithGap(int width, int height, Rect gap) {
        Mat foreground = new Mat(height, width, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(foreground, gap, new Scalar(0), Imgproc.FILLED);
        return foreground;
    }

    private static BoardPieceTracer.BoundaryTrace rectangleGap(int x, int y, int width, int height) {
        Point[] points = {
                new Point(x, y), new Point(x + width - 1, y),
                new Point(x + width - 1, y + height - 1), new Point(x, y + height - 1)
        };
        return new BoardPieceTracer.BoundaryTrace(points, new Rect(x, y, width, height), 1);
    }

    private static PieceCandidate squareCandidate(String id, int size) {
        MatOfPoint contour = new MatOfPoint(new Point(0, 0), new Point(size - 1, 0),
                new Point(size - 1, size - 1), new Point(0, size - 1));
        return new PieceCandidate(new PuzzlePiece(id, new NormalizedBounds(0, 0, 0.1, 0.1), 4, 1),
                contour, new Rect(0, 0, size, size));
    }

    private static BoardSlotMatch match(String slotId, String pieceId, double score) {
        return new BoardSlotMatch(
                slotId, pieceId, 0, score, 1 - score, null, score, 0, 0, false);
    }

    private static boolean isAssigned(
            List<BoardSlotMatch> matches, String slotId, String pieceId) {
        return matches.stream().anyMatch(match -> match.slotId().equals(slotId)
                && match.pieceId().equals(pieceId)
                && match.globallyAssigned());
    }

    private static PieceCandidate candidate(String id) {
        MatOfPoint contour = new MatOfPoint(
                new Point(20, 20), new Point(100, 20), new Point(100, 100), new Point(20, 100));
        PuzzlePiece piece = new PuzzlePiece(
                id, new NormalizedBounds(0.1, 0.1, 0.5, 0.5), 4, 0.9);
        return new PieceCandidate(piece, contour, new Rect(10, 10, 100, 100));
    }

    private static Mat coloredPiece(Scalar color) {
        Mat image = new Mat(100, 100, CvType.CV_8UC4, new Scalar(color.val[0], color.val[1], color.val[2], 0));
        MatOfPoint polygon = new MatOfPoint(
                new Point(25, 25), new Point(75, 25), new Point(75, 40),
                new Point(88, 50), new Point(75, 60), new Point(75, 75),
                new Point(25, 75), new Point(25, 60), new Point(12, 50), new Point(25, 40));
        Mat alpha = new Mat(100, 100, CvType.CV_8UC1, new Scalar(0));
        try {
            Imgproc.fillPoly(alpha, List.of(polygon), new Scalar(255));
            Core.insertChannel(alpha, image, 3);
            return image;
        } catch (RuntimeException | Error exception) {
            image.release();
            throw exception;
        } finally {
            polygon.release();
            alpha.release();
        }
    }

    private static MatOfPoint rotatedPiecePolygon(double degrees) {
        Point[] base = {
                new Point(25, 25), new Point(75, 25), new Point(75, 40),
                new Point(88, 50), new Point(75, 60), new Point(75, 75),
                new Point(25, 75), new Point(25, 60), new Point(12, 50), new Point(25, 40)
        };
        double radians = Math.toRadians(degrees);
        Point[] rotated = new Point[base.length];
        for (int index = 0; index < base.length; index++) {
            double x = base[index].x - 50;
            double y = base[index].y - 50;
            rotated[index] = new Point(
                    90 + x * Math.cos(radians) - y * Math.sin(radians),
                    90 + x * Math.sin(radians) + y * Math.cos(radians));
        }
        return new MatOfPoint(rotated);
    }
}
