package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;

import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.model.AnnotationData;

import nu.pattern.OpenCV;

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
            var report = report(new AnnotationData.PixelBounds(10, 10, 20, 20), 0.8);
            var result = BoardTraceStage.process(report, artifacts, board);
            assertTrue(result.gaps().isEmpty());
            assertEquals(1, result.originalGaps().size());
            assertEquals(new AnnotationData.EstimatedPieceSize(30, 20), result.pieceSize());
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
                    report(new AnnotationData.PixelBounds(110, 10, 20, 20), 0.8), artifacts, board));
            assertThrows(IOException.class, () -> BoardTraceStage.process(
                    report(new AnnotationData.PixelBounds(10, 10, 20, 20), 1.1), artifacts, board));
        } finally {
            board.release();
        }
    }

    @Test
    void processingMaskIsIndependentOfPreviewAndInvalidMaskDoesNotFallBack(@TempDir Path artifacts) throws Exception {
        Mat board = Mat.zeros(80, 120, CvType.CV_8UC3);
        Mat mask = Mat.zeros(80, 120, CvType.CV_8UC1);
        Mat decorated = new Mat(80, 120, CvType.CV_8UC4, new Scalar(255, 0, 0, 255));
        try {
            assertTrue(Imgcodecs.imwrite(artifacts.resolve("board-foreground-mask.png").toString(), mask));
            assertTrue(Imgcodecs.imwrite(artifacts.resolve("board-gap-outline.png").toString(), decorated));
            Mat foreground = BoardTraceStage.readForeground(artifacts, board);
            try {
                assertEquals(0, Core.countNonZero(foreground));
            } finally {
                foreground.release();
            }
            assertTrue(Imgcodecs.imwrite(artifacts.resolve("board-foreground-mask.png").toString(), decorated));
            assertThrows(IOException.class, () -> BoardTraceStage.readForeground(artifacts, board));
        } finally {
            board.release();
            mask.release();
            decorated.release();
        }
    }

    @Test
    void retainsIndividualCurvedOutlinesOnlyAtTheBoardFrontier(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(4, 4, 8, null, 25, false,
                SyntheticPuzzle.CutStyle.JITTERED_GRID));
        var json = new com.fasterxml.jackson.databind.ObjectMapper().configure(
                com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        var annotations = json.readValue(puzzle.resolve("annotations.json").toFile(), AnnotationData.Annotations.class);
        Path artifacts = puzzle.resolve(annotations.artifactDirectory());
        Mat board = org.opencv.imgcodecs.Imgcodecs.imread(artifacts.resolve("board-region.jpg").toString());
        try {
            var result = BoardTraceStage.process(annotations.boardTrace(), artifacts, board, true);
            assertTrue(result.gaps().size() > 0 && result.gaps().size() < result.originalGaps().size());
            for (var gap : result.gaps()) {
                assertTrue(result.originalGaps().stream()
                        .anyMatch(original -> java.util.Arrays.equals(original.polygon(), gap.polygon())));
            }
            var clipped = BoardTraceStage.process(annotations.boardTrace(), artifacts, board);
            assertTrue(result.gaps().stream().anyMatch(gap -> clipped.gaps().stream().noneMatch(
                    cell -> java.util.Arrays.equals(cell.polygon(), gap.polygon()))));
        } finally {
            board.release();
        }
    }

    private static AnnotationData.BoardPieceTraceReport report(
            AnnotationData.PixelBounds bounds, double confidence) {
        var polygon = List.of(new AnnotationData.PixelPoint(10, 10),
                new AnnotationData.PixelPoint(29, 10),
                new AnnotationData.PixelPoint(29, 29),
                new AnnotationData.PixelPoint(10, 29));
        var gap = new AnnotationData.BoardPieceTraceAnnotation("gap", bounds, polygon, confidence);
        return new AnnotationData.BoardPieceTraceReport(120, 80, null, "",
                new AnnotationData.PuzzleProgress(4, 4, 16, 15), List.of(), List.of(gap));
    }
}
