package com.jigsaw.solver.image.internal.board;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BoardTraceCharacterizationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void preservesTraceOrderCoordinatesAndConfidence() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(150, 130, 110));
        Mat mask = new Mat(240, 320, CvType.CV_8UC1, new Scalar(255));
        try {
            for (int x = 40; x < board.cols(); x += 40) {
                Imgproc.line(board, new Point(x, 0), new Point(x, 239), new Scalar(15, 15, 15), 2);
            }
            for (int y = 40; y < board.rows(); y += 40) {
                Imgproc.line(board, new Point(0, y), new Point(319, y), new Scalar(15, 15, 15), 2);
            }
            Imgproc.rectangle(mask, new Rect(80, 80, 40, 40), new Scalar(0), Imgproc.FILLED);
            BoardPieceTracer.TraceResult result = new BoardPieceTracer().trace(
                    board, mask, new LoosePieceDetectionPipeline.PieceSizeEstimate(40, 40));
            assertEquals(1064055657471039191L, fingerprint(result.traces()));
            assertEquals(2724890807058743435L, fingerprint(result.gaps()));
        } finally {
            board.release();
            mask.release();
        }
    }

    private static long fingerprint(List<BoardPieceTracer.BoundaryTrace> traces) {
        long value = traces.size();
        for (BoardPieceTracer.BoundaryTrace trace : traces) {
            Rect bounds = trace.bounds();
            value = value * 31 + bounds.x;
            value = value * 31 + bounds.y;
            value = value * 31 + bounds.width;
            value = value * 31 + bounds.height;
            value = value * 31 + Double.doubleToLongBits(trace.confidence());
            for (Point point : trace.polygon()) {
                value = value * 31 + Double.doubleToLongBits(point.x);
                value = value * 31 + Double.doubleToLongBits(point.y);
            }
        }
        return value;
    }
}
