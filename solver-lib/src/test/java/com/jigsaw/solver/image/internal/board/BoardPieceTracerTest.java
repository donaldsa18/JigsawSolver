package com.jigsaw.solver.image.internal.board;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardPieceTracerTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void tracesIndividualCellsSeparatedByClosedPuzzleSeams() {
        Mat board = new Mat(600, 800, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(600, 800, CvType.CV_8UC1, new Scalar(255));
        try {
            for (int x = 80; x < board.cols(); x += 80) {
                Imgproc.line(board, new Point(x, 0), new Point(x, board.rows() - 1),
                        new Scalar(15, 15, 15), 2);
            }
            for (int y = 60; y < board.rows(); y += 60) {
                Imgproc.line(board, new Point(0, y), new Point(board.cols() - 1, y),
                        new Scalar(15, 15, 15), 2);
            }

            BoardPieceTracer.TraceResult result = new BoardPieceTracer().trace(
                    board, foregroundMask, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 60));

            assertTrue(result.traces().size() >= 30, "Expected traces for individual puzzle cells");

            Rect missingCell = new Rect(320, 240, 80, 60);
            Imgproc.rectangle(foregroundMask, missingCell, new Scalar(0), Imgproc.FILLED);
            Imgproc.line(foregroundMask, new Point(320, 270), new Point(325, 270),
                    new Scalar(255), 1);
            BoardPieceTracer.TraceResult withBackgroundGap = new BoardPieceTracer().trace(
                    board, foregroundMask, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 60));
            assertTrue(result.traces().stream().anyMatch(trace -> traceCenterInside(trace, missingCell)),
                    "The fully foreground cell should be traced before it is masked out");
            assertTrue(withBackgroundGap.traces().stream().noneMatch(trace -> traceCenterInside(trace, missingCell)),
                    "Piece-sized traces over background gaps must be filtered out");
            assertTrue(withBackgroundGap.gaps().stream().anyMatch(trace -> traceCenterInside(trace, missingCell)),
                    "Piece-sized internal background gaps should be traced as candidate slots");
            BoardPieceTracer.BoundaryTrace gap = withBackgroundGap.gaps().stream()
                    .filter(trace -> traceCenterInside(trace, missingCell))
                    .findFirst()
                    .orElseThrow();
            MatOfPoint2f gapContour = new MatOfPoint2f(gap.polygon());
            try {
                assertTrue(Imgproc.pointPolygonTest(gapContour, new Point(323, 270), false) < 0,
                        "A foreground nub must not be included in the missing-piece opening");
            } finally {
                gapContour.release();
            }
            assertTrue(
                    withBackgroundGap.gaps().stream().noneMatch(trace -> trace.bounds().x == 0 || trace.bounds().y == 0
                            || trace.bounds().x + trace.bounds().width >= board.cols()
                            || trace.bounds().y + trace.bounds().height >= board.rows()),
                    "The exterior background must not be reported as a candidate slot");
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    @Test
    void keepsLargeConnectedOpeningAndExportsItWithTransparentInterior() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(240, 320, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(foregroundMask, new Rect(80, 60, 160, 120), new Scalar(0), Imgproc.FILLED);
        try {
            BoardPieceTracer.TraceResult result = new BoardPieceTracer().trace(
                    board, foregroundMask, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 60));

            assertEquals(1, result.gaps().size());
            BoardPieceTracer.BoundaryTrace gap = result.gaps().get(0);
            assertTrue(gap.bounds().width > 140);
            assertTrue(gap.bounds().height > 100);

            Mat outline = BoardPieceTracer.createObservedGapOutline(board, foregroundMask, List.of(), 0, 0);
            try {
                assertEquals(4, outline.channels());
                assertEquals(0, outline.get(120, 160)[3], "The opening interior should remain transparent");
                assertEquals(255, outline.get(20, 20)[3], "The placed puzzle area should remain opaque");
                assertEquals(255, (int) outline.get(120, 79)[2],
                        "The opening boundary should be red on the foreground side");
            } finally {
                outline.release();
            }
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    @Test
    void drawsDottedSharedGridLinesOnlyInsideTransparentGaps() {
        Mat board = new Mat(160, 160, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foreground = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(foreground, new Rect(40, 40, 80, 80), new Scalar(0), Imgproc.FILLED);
        Mat original = BoardPieceTracer.createObservedGapOutline(board, foreground, List.of(), 0, 0);
        Mat guided = BoardPieceTracer.createObservedGapOutline(board, foreground, List.of(), 4, 4);
        Mat originalAlpha = new Mat();
        Mat guidedAlpha = new Mat();
        Mat difference = new Mat();
        try {
            int verticalDots = 0;
            int verticalSpaces = 0;
            int horizontalDots = 0;
            int horizontalSpaces = 0;
            for (int position = 50; position < 70; position++) {
                if (guided.get(position, 80)[3] > 0) {
                    verticalDots++;
                } else {
                    verticalSpaces++;
                }
                if (guided.get(80, position)[3] > 0) {
                    horizontalDots++;
                } else {
                    horizontalSpaces++;
                }
            }
            assertTrue(verticalDots > 0 && verticalSpaces > 0, "Vertical grid edges should be dotted");
            assertTrue(horizontalDots > 0 && horizontalSpaces > 0, "Horizontal grid edges should be dotted");
            for (int y = 0; y < board.rows(); y++) {
                for (int x = 0; x < board.cols(); x++) {
                    double[] before = original.get(y, x);
                    double[] after = guided.get(y, x);
                    if (before[3] != after[3]) {
                        assertEquals(0, before[3], "Guides must not alter existing outlines");
                        assertEquals(0, foreground.get(y, x)[0], "Guides must stay in transparent areas");
                        assertTrue(after[3] > 0 && after[3] <= 127, "Guides must remain empty to the solver");
                        assertEquals(255, after[2], "Guides should be red");
                    }
                }
            }
            Core.extractChannel(original, originalAlpha, 3);
            Core.extractChannel(guided, guidedAlpha, 3);
            Imgproc.threshold(originalAlpha, originalAlpha, 127, 255, Imgproc.THRESH_BINARY);
            Imgproc.threshold(guidedAlpha, guidedAlpha, 127, 255, Imgproc.THRESH_BINARY);
            Core.compare(originalAlpha, guidedAlpha, difference, Core.CMP_NE);
            assertEquals(0, Core.countNonZero(difference), "Guides must not change solver occupancy");
        } finally {
            original.release();
            guided.release();
            originalAlpha.release();
            guidedAlpha.release();
            difference.release();
            board.release();
            foreground.release();
        }
    }

    @Test
    void refinesDownscaledGapTraceToKeepNarrowForegroundNub() {
        Mat board = new Mat(1600, 2000, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(1600, 2000, CvType.CV_8UC1, new Scalar(255));
        try {
            Rect missingCell = new Rect(800, 600, 300, 300);
            Imgproc.rectangle(foregroundMask, missingCell, new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(foregroundMask, new Rect(800, 747, 50, 6), new Scalar(255), Imgproc.FILLED);

            BoardPieceTracer.TraceResult result = new BoardPieceTracer().trace(
                    board, foregroundMask, new LoosePieceDetectionPipeline.PieceSizeEstimate(200, 200));

            BoardPieceTracer.BoundaryTrace gap = result.gaps().stream()
                    .filter(trace -> traceCenterInside(trace, missingCell))
                    .findFirst()
                    .orElseThrow();
            MatOfPoint2f gapContour = new MatOfPoint2f(gap.polygon());
            try {
                assertTrue(Imgproc.pointPolygonTest(gapContour, new Point(825, 750), false) < 0,
                        "Full-resolution refinement must keep a narrow foreground nub out of the gap");
            } finally {
                gapContour.release();
            }
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    @Test
    void outlinesBorderConnectedGapWithoutPaintingTransparentTablePixels() {
        Mat board = new Mat(120, 160, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(120, 160, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(foregroundMask, new Rect(0, 35, 60, 50), new Scalar(0), Imgproc.FILLED);
        try {
            Mat outline = BoardPieceTracer.createObservedGapOutline(board, foregroundMask, List.of(), 0, 0);
            try {
                double[] foregroundEdge = outline.get(60, 61);
                assertEquals(255, (int) foregroundEdge[2], "The observed piece edge should be outlined in red");
                assertEquals(255, (int) foregroundEdge[3], "The red outline should remain on opaque puzzle pixels");
                double[] opening = outline.get(60, 40);
                assertEquals(0, (int) opening[3],
                        "The table inside a border-connected opening should stay transparent");
                assertEquals(150, (int) opening[0], "Transparent pixels should retain their original image color");
            } finally {
                outline.release();
            }
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    @Test
    void leavesSolvedOuterEdgeUnmarkedButOutlinesGapsReachingIt() {
        Mat board = new Mat(800, 1000, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(800, 1000, CvType.CV_8UC1, new Scalar(0));
        Imgproc.rectangle(foregroundMask, new Rect(5, 5, 990, 790), new Scalar(255), Imgproc.FILLED);
        Imgproc.rectangle(foregroundMask, new Rect(0, 300, 100, 100), new Scalar(0), Imgproc.FILLED);
        try {
            Mat outline = BoardPieceTracer.createObservedGapOutline(board, foregroundMask, List.of(), 0, 0);
            try {
                assertEquals(110, (int) outline.get(600, 5)[2], "The solved left edge should not be red");
                assertEquals(110, (int) outline.get(5, 500)[2], "The solved top edge should not be red");
                assertEquals(255, (int) outline.get(350, 100)[2],
                        "A gap in the outer edge should still be outlined");
            } finally {
                outline.release();
            }
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    @Test
    void drawsSeamsOnPlacedPiecesOnly() {
        Mat board = new Mat(400, 600, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(400, 600, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(foregroundMask, new Rect(300, 150, 100, 100), new Scalar(0), Imgproc.FILLED);
        List<Point[]> seams = java.util.Collections.singletonList(
                new Point[]{new Point(0, 200), new Point(599, 200)});
        try {
            Mat outline = BoardPieceTracer.createObservedGapOutline(board, foregroundMask, seams, 0, 0);
            try {
                assertEquals(255, (int) outline.get(200, 100)[2], "The seam should be red");
                assertEquals(255, (int) outline.get(200, 1)[2], "Seams should reach the outer edge");
                assertEquals(110, (int) outline.get(200, 350)[2], "No seam should be drawn across a gap");
            } finally {
                outline.release();
            }
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    @Test
    void replacesSeamsShadowingAGapEdgeWithTheGapOutline() {
        Mat board = new Mat(400, 600, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat foregroundMask = new Mat(400, 600, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(foregroundMask, new Rect(200, 100, 200, 100), new Scalar(0), Imgproc.FILLED);
        // Runs 8 px below the opening, within a small fraction of its 200 px piece pitch.
        List<Point[]> seams = java.util.Collections.singletonList(
                new Point[]{new Point(200, 207), new Point(400, 207)});
        try {
            Mat outline = BoardPieceTracer.createObservedGapOutline(board, foregroundMask, seams, 0, 0);
            try {
                assertEquals(255, (int) outline.get(200, 300)[2], "The gap edge should be red");
                assertEquals(110, (int) outline.get(207, 300)[2], "The seam should not double the gap edge");
            } finally {
                outline.release();
            }
        } finally {
            board.release();
            foregroundMask.release();
        }
    }

    private static boolean traceCenterInside(BoardPieceTracer.BoundaryTrace trace, Rect bounds) {
        int centerX = trace.bounds().x + trace.bounds().width / 2;
        int centerY = trace.bounds().y + trace.bounds().height / 2;
        return centerX >= bounds.x && centerX < bounds.x + bounds.width
                && centerY >= bounds.y && centerY < bounds.y + bounds.height;
    }
}
