package com.jigsaw.solver.image.internal.solve;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.board.GridOccupancy;
import com.jigsaw.solver.image.internal.solve.pipeline.ContourSolveStage;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverSolveStage;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.*;

class PreparedPuzzleTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void reportsUncertainCellsInventoryDuplicatesAndCutoutsTogether() {
        Mat board = Mat.zeros(80, 80, CvType.CV_8UC3);
        Mat foreground = Mat.zeros(80, 80, CvType.CV_8UC1);
        Mat cutout = new Mat(10, 10, CvType.CV_8UC4, new Scalar(0, 0, 0, 255));
        Mat empty = Mat.zeros(10, 10, CvType.CV_8UC4);
        Mat center = foreground.submat(new Rect(15, 15, 10, 10));
        Mat half = center.submat(new Rect(0, 0, 5, 10));
        try {
            half.setTo(new Scalar(255));
            var grid = new PreparedPuzzle.Grid(2, 2, 4, 1);
            var pieces = List.of(new PreparedPuzzle.Piece("same", cutout, 1),
                    new PreparedPuzzle.Piece("same", null, 1),
                    new PreparedPuzzle.Piece("empty", empty, 1),
                    new PreparedPuzzle.Piece("extra", cutout, 1));
            var report = PreparedPuzzle.prepare(board, foreground, grid, pieces,
                    SolveAlgorithm.BEST_BUDDY, true).readiness();
            assertEquals(GridOccupancy.State.UNCERTAIN, report.cells().get(0).state());
            assertEquals(1, report.uncertain());
            assertEquals(0, report.occupied());
            assertEquals(3, report.expectedLoosePieces());
            assertEquals(4, report.detectedLoosePieces());
            Set<PreparedPuzzle.IssueCode> codes = report.issues().stream()
                    .map(PreparedPuzzle.Issue::code).collect(Collectors.toSet());
            assertTrue(codes.containsAll(Set.of(PreparedPuzzle.IssueCode.UNCERTAIN_OCCUPANCY,
                    PreparedPuzzle.IssueCode.PLACED_COUNT_CONFLICT, PreparedPuzzle.IssueCode.INVENTORY_MISMATCH,
                    PreparedPuzzle.IssueCode.DUPLICATE_ID, PreparedPuzzle.IssueCode.MISSING_CUTOUT,
                    PreparedPuzzle.IssueCode.EMPTY_CUTOUT)));
            assertThrows(java.io.IOException.class, report::requireReady);
        } finally {
            half.release();
            center.release();
            empty.release();
            cutout.release();
            foreground.release();
            board.release();
        }
    }

    @Test
    void allSolversRequireInventoryButOnlyZolverRejectsFixedPlacements() {
        Mat board = Mat.zeros(80, 80, CvType.CV_8UC3);
        Mat foreground = Mat.zeros(80, 80, CvType.CV_8UC1);
        Mat cutout = new Mat(10, 10, CvType.CV_8UC4, new Scalar(0, 0, 0, 255));
        Mat cell = foreground.submat(new Rect(0, 0, 40, 40));
        try {
            cell.setTo(new Scalar(255));
            var grid = new PreparedPuzzle.Grid(2, 2, 4, 1);
            var pieces = List.of(new PreparedPuzzle.Piece("a", cutout, 1),
                    new PreparedPuzzle.Piece("b", cutout, 1), new PreparedPuzzle.Piece("c", cutout, 1));
            for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
                var report = PreparedPuzzle.prepare(board, foreground, grid, pieces, algorithm, true).readiness();
                if (algorithm == SolveAlgorithm.ZOLVER) {
                    assertFalse(report.ready());
                    assertFalse(report.capabilities().fixedPlacements());
                    assertTrue(report.issues().stream()
                            .anyMatch(i -> i.code() == PreparedPuzzle.IssueCode.PARTIAL_BOARD_UNSUPPORTED));
                } else {
                    assertTrue(report.ready(), algorithm + ": " + report.issues());
                    assertTrue(report.capabilities().fixedPlacements());
                }
            }
        } finally {
            cell.release();
            cutout.release();
            foreground.release();
            board.release();
        }
    }

    @Test
    void keepsOccludedCellsUnknownAndBlocksSolveReadiness() {
        Mat board = Mat.zeros(80, 80, CvType.CV_8UC3);
        Mat foreground = new Mat(80, 80, CvType.CV_8UC1, new Scalar(255));
        Mat occlusion = Mat.zeros(80, 80, CvType.CV_8UC1);
        Mat cutout = new Mat(10, 10, CvType.CV_8UC4, new Scalar(0, 0, 0, 255));
        Mat object = occlusion.submat(new Rect(15, 15, 10, 10));
        try {
            object.setTo(new Scalar(255));
            foreground.setTo(new Scalar(0), occlusion);
            var grid = new PreparedPuzzle.Grid(2, 2, 4, 3);
            var report = PreparedPuzzle.prepare(board, foreground, occlusion, grid,
                    List.of(new PreparedPuzzle.Piece("loose", cutout, 1)),
                    SolveAlgorithm.BEST_BUDDY, false).readiness();

            assertEquals(GridOccupancy.State.UNCERTAIN, report.cells().get(0).state());
            assertEquals(3, report.occupied());
            assertEquals(1, report.uncertain());
            assertFalse(report.ready());
            assertTrue(report.issues().stream()
                    .anyMatch(issue -> issue.code() == PreparedPuzzle.IssueCode.UNCERTAIN_OCCUPANCY));
            assertThrows(java.io.IOException.class, report::requireReady);
        } finally {
            object.release();
            cutout.release();
            occlusion.release();
            foreground.release();
            board.release();
        }
    }

    @Test
    void computationalAssemblyNeedsNoAnnotationsOrFiles() throws Exception {
        Mat board = Mat.zeros(80, 80, CvType.CV_8UC3);
        Mat foreground = new Mat(80, 80, CvType.CV_8UC1, new Scalar(255));
        try {
            var grid = new PreparedPuzzle.Grid(2, 2, 4, 4);
            for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
                var prepared = PreparedPuzzle.prepare(board, foreground, grid, List.of(), algorithm, false);
                if (algorithm == SolveAlgorithm.ZOLVER) {
                    assertThrows(java.io.IOException.class, () -> ZolverSolveStage.assemble(prepared));
                } else {
                    var assembly = ContourSolveStage.assemble(prepared, ignored -> {
                    });
                    assertTrue(assembly.summary().complete());
                    assertEquals(4, assembly.slots().size());
                    assertTrue(assembly.matches().isEmpty());
                }
            }
        } finally {
            foreground.release();
            board.release();
        }
    }

    @Test
    void boardMaskIsOwnedThresholdedAndScaled() {
        Mat cutout = new Mat(8, 10, CvType.CV_8UC4, new Scalar(0, 0, 0, 128));
        Mat mask = null;
        try {
            mask = new PreparedPuzzle.Piece("piece", cutout, 2).boardMask();
            assertEquals(20, mask.cols());
            assertEquals(16, mask.rows());
            assertEquals(320, org.opencv.core.Core.countNonZero(mask));
            mask.setTo(new Scalar(0));
            assertEquals(128, cutout.get(0, 0)[3]);
        } finally {
            if (mask != null) {
                mask.release();
            }
            cutout.release();
        }
    }

    @Test
    void translucentOverlayDoesNotCountAsForeground() {
        Mat board = Mat.zeros(80, 80, CvType.CV_8UC3);
        Mat foreground = new Mat(80, 80, CvType.CV_8UC1, new Scalar(127));
        Mat cutout = new Mat(10, 10, CvType.CV_8UC4, new Scalar(0, 0, 0, 255));
        try {
            var pieces = List.of(new PreparedPuzzle.Piece("a", cutout, 1),
                    new PreparedPuzzle.Piece("b", cutout, 1),
                    new PreparedPuzzle.Piece("c", cutout, 1),
                    new PreparedPuzzle.Piece("d", cutout, 1));
            var report = PreparedPuzzle.prepare(board, foreground, new PreparedPuzzle.Grid(2, 2, 4, 0),
                    pieces, SolveAlgorithm.ZOLVER, false).readiness();
            assertTrue(report.ready(), report.issues().toString());
            assertEquals(4, report.empty());
            assertFalse(report.capabilities().artworkScoring());
        } finally {
            cutout.release();
            foreground.release();
            board.release();
        }
    }
}
