package com.jigsaw.solver.cli;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardSlotMatcherTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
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
                    reference,
                    List.of(gap),
                    List.of(correctCandidate, wrongCandidate),
                    Map.of("correct-piece", correctPiece, "wrong-piece", wrongPiece));

            assertEquals(2, result.matches().size());
            assertTrue(result.colorAvailable());
            BoardSlotMatcher.BoardSlotMatch top = result.matches().get(0);
            assertEquals("correct-piece", top.pieceId());
            assertTrue(top.colorSimilarity() > 0.95);
            double distanceToThirtySeven = Math.abs(top.rotationDegrees() - 37);
            double distanceToThreeTwentyThree = Math.abs(top.rotationDegrees() - 323);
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
                    board, reference, List.of(gap), List.of(candidate), Map.of("piece", canonicalPiece));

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
    void matchingSeveralSlotsAgreesWithIndividualMatchesAndPreservesTies() {
        Mat board = new Mat(180, 180, CvType.CV_8UC3, new Scalar(30, 170, 220));
        Mat reference = board.clone();
        Mat noColorReference = new Mat(140, 160, CvType.CV_8UC3, new Scalar(0));
        Mat identicalPiece = coloredPiece(new Scalar(30, 170, 220));
        Mat otherPiece = coloredPiece(new Scalar(220, 30, 30));
        List<MatOfPoint> polygons = List.of(rotatedPiecePolygon(0), rotatedPiecePolygon(37),
                rotatedPiecePolygon(83));
        List<PieceCandidate> candidates = List.of(candidate("piece-b"), candidate("piece-a"),
                candidate("piece-c"));
        Map<String, Mat> pieces = Map.of("piece-a", identicalPiece, "piece-b", identicalPiece,
                "piece-c", otherPiece);
        try {
            List<BoardPieceTracer.BoundaryTrace> gaps = polygons.stream()
                    .map(polygon -> new BoardPieceTracer.BoundaryTrace(
                            polygon.toArray(), Imgproc.boundingRect(polygon), 1))
                    .toList();
            BoardSlotMatcher matcher = new BoardSlotMatcher();
            for (Mat currentReference : List.of(reference, noColorReference)) {
                BoardSlotMatcher.Result combined = matcher.match(board, currentReference, gaps, candidates, pieces);
                List<BoardSlotMatcher.BoardSlotMatch> individual = new ArrayList<>();
                for (int index = 0; index < gaps.size(); index++) {
                    var single = matcher.match(board, currentReference, List.of(gaps.get(index)), candidates, pieces);
                    String slotId = String.format("slot-%04d", index + 1);
                    for (PieceCandidate candidate : candidates) {
                        var match = single.matches().stream()
                                .filter(item -> item.pieceId().equals(candidate.piece().id()))
                                .findFirst().orElseThrow();
                        individual.add(new BoardSlotMatcher.BoardSlotMatch(
                                slotId, match.pieceId(), match.rotationDegrees(), match.shapeOverlap(),
                                match.outsideSlotFraction(), match.colorSimilarity(), match.score(), 0, 0, false));
                    }
                    var tied = single.matches().stream()
                            .filter(item -> !item.pieceId().equals("piece-c"))
                            .toList();
                    assertEquals(List.of("piece-a", "piece-b"),
                            tied.stream().map(BoardSlotMatcher.BoardSlotMatch::pieceId).toList());
                    assertEquals(tied.get(0).score(), tied.get(1).score());
                }
                assertEquals(BoardSlotMatcher.rankBySlotConfidence(individual), combined.matches());
                assertEquals(currentReference == reference, combined.colorAvailable());
            }
        } finally {
            candidates.forEach(PieceCandidate::close);
            polygons.forEach(Mat::release);
            board.release();
            reference.release();
            noColorReference.release();
            identicalPiece.release();
            otherPiece.release();
        }
    }

    @Test
    void globallyAssignsDistinctPiecesInsteadOfTakingEachSlotsLocalWinner() {
        List<BoardSlotMatcher.BoardSlotMatch> ranked = BoardSlotMatcher.rankBySlotConfidence(List.of(
                match("slot-0001", "piece-a", 0.90),
                match("slot-0001", "piece-b", 0.80),
                match("slot-0002", "piece-a", 0.85),
                match("slot-0002", "piece-b", 0.20)));

        assertTrue(isAssigned(ranked, "slot-0001", "piece-b"),
                "The second-best local candidate should be selected when it improves the global assignment");
        assertTrue(isAssigned(ranked, "slot-0002", "piece-a"));
        assertEquals(2, ranked.stream().filter(BoardSlotMatcher.BoardSlotMatch::globallyAssigned).count());
    }

    private static BoardSlotMatcher.BoardSlotMatch match(String slotId, String pieceId, double score) {
        return new BoardSlotMatcher.BoardSlotMatch(
                slotId, pieceId, 0, score, 1 - score, null, score, 0, 0, false);
    }

    private static boolean isAssigned(
            List<BoardSlotMatcher.BoardSlotMatch> matches, String slotId, String pieceId) {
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
