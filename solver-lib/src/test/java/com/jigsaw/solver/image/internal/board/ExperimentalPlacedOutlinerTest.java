package com.jigsaw.solver.image.internal.board;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExperimentalPlacedOutlinerTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void createsTwoClosedCandidatesOnlyWhenTheirSharedEdgeIsObserved() {
        Mat board = new Mat(120, 240, CvType.CV_8UC3, new Scalar(180, 180, 180));
        Mat mask = new Mat(120, 240, CvType.CV_8UC1, new Scalar(255));
        try {
            Point[] edge = {new Point(120, 0), new Point(120, 40), new Point(95, 45),
                    new Point(95, 75), new Point(120, 80), new Point(120, 119)};
            var observed = new PlacedPieceOutliner.Result(2, 1, 2, List.<Point[]>of(edge));
            var result = ExperimentalPlacedOutliner.trace(board, mask, observed);
            assertEquals(2, result.outlines().size());
            assertEquals(1, result.seams().size());
            assertEquals(0, result.incompleteCells());
            assertTrue(result.outlines().stream().allMatch(outline -> outline.polygon().size() >= 4));

            var missing = ExperimentalPlacedOutliner.trace(board, mask,
                    new PlacedPieceOutliner.Result(2, 1, 2, List.of()));
            assertTrue(missing.outlines().isEmpty());
            assertEquals(2, missing.incompleteCells());
            assertTrue(missing.seams().isEmpty());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void leavesUnknownGridWithoutInventedOutlines() {
        Mat board = new Mat(40, 40, CvType.CV_8UC3, new Scalar(180, 180, 180));
        Mat mask = new Mat(40, 40, CvType.CV_8UC1, new Scalar(255));
        try {
            var result = ExperimentalPlacedOutliner.trace(board, mask,
                    new PlacedPieceOutliner.Result(0, 0, 0, List.of()));
            assertTrue(result.outlines().isEmpty());
            assertTrue(result.seams().isEmpty());
        } finally {
            board.release();
            mask.release();
        }
    }

    @Test
    void neverPublishesPointsOutsideTheBoardForExtremeCellShapes() {
        Mat board = new Mat(20, 300, CvType.CV_8UC3, new Scalar(180, 180, 180));
        Mat mask = new Mat(20, 300, CvType.CV_8UC1, new Scalar(255));
        try {
            Point[] horizontal = {new Point(0, 10), new Point(299, 10)};
            Point[] vertical = {new Point(150, 0), new Point(150, 19)};
            var result = ExperimentalPlacedOutliner.trace(board, mask,
                    new PlacedPieceOutliner.Result(2, 2, 4, List.of(horizontal, vertical)));
            assertTrue(result.outlines().stream().flatMap(outline -> outline.polygon().stream())
                    .allMatch(point -> point.x() >= 0 && point.x() < 300 && point.y() >= 0 && point.y() < 20));
            assertTrue(result.seams().stream().flatMap(List::stream)
                    .allMatch(point -> point.x() >= 0 && point.x() < 300 && point.y() >= 0 && point.y() < 20));
            assertTrue(result.incompleteCells() > 0);
        } finally {
            board.release();
            mask.release();
        }
    }
}
