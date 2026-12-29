package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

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
            BoardPieceTracer.TraceResult withBackgroundGap = new BoardPieceTracer().trace(
                    board, foregroundMask, new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 60));
            assertTrue(result.traces().stream().anyMatch(trace -> traceCenterInside(trace, missingCell)),
                    "The fully foreground cell should be traced before it is masked out");
            assertTrue(withBackgroundGap.traces().stream().noneMatch(trace -> traceCenterInside(trace, missingCell)),
                    "Piece-sized traces over background gaps must be filtered out");
            assertTrue(withBackgroundGap.gaps().stream().anyMatch(trace -> traceCenterInside(trace, missingCell)),
                    "Piece-sized internal background gaps should be traced as candidate slots");
            assertTrue(withBackgroundGap.gaps().stream().noneMatch(trace ->
                            trace.bounds().x == 0 || trace.bounds().y == 0
                                    || trace.bounds().x + trace.bounds().width >= board.cols()
                                    || trace.bounds().y + trace.bounds().height >= board.rows()),
                    "The exterior background must not be reported as a candidate slot");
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
