package com.jigsaw.solver.image;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardTraceStageTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void retainsOriginalGapsAndEstimatesPieceSizeWithoutAnOutline(@TempDir Path artifacts) throws Exception {
        Mat board = Mat.zeros(80, 120, CvType.CV_8UC3);
        try {
            var report = report(new DatasetAnnotationTool.PixelBounds(10, 10, 20, 20), 0.8);
            var result = BoardTraceStage.process(report, artifacts, board);
            assertTrue(result.gaps().isEmpty());
            assertEquals(1, result.originalGaps().size());
            assertEquals(new DatasetAnnotationTool.EstimatedPieceSize(30, 20), result.pieceSize());
            assertEquals(120, board.cols());
        } finally {
            board.release();
        }
    }

    @Test
    void rejectsInvalidSavedGapGeometry(@TempDir Path artifacts) {
        Mat board = Mat.zeros(80, 120, CvType.CV_8UC3);
        try {
            assertThrows(IOException.class, () -> BoardTraceStage.process(
                    report(new DatasetAnnotationTool.PixelBounds(110, 10, 20, 20), 0.8), artifacts, board));
            assertThrows(IOException.class, () -> BoardTraceStage.process(
                    report(new DatasetAnnotationTool.PixelBounds(10, 10, 20, 20), 1.1), artifacts, board));
        } finally {
            board.release();
        }
    }

    private static DatasetAnnotationTool.BoardPieceTraceReport report(
            DatasetAnnotationTool.PixelBounds bounds, double confidence) {
        var polygon = List.of(new DatasetAnnotationTool.PixelPoint(10, 10),
                new DatasetAnnotationTool.PixelPoint(29, 10),
                new DatasetAnnotationTool.PixelPoint(29, 29),
                new DatasetAnnotationTool.PixelPoint(10, 29));
        var gap = new DatasetAnnotationTool.BoardPieceTraceAnnotation("gap", bounds, polygon, confidence);
        return new DatasetAnnotationTool.BoardPieceTraceReport(120, 80, null, "",
                new DatasetAnnotationTool.PuzzleProgress(4, 4, 16, 15), List.of(), List.of(gap));
    }
}
