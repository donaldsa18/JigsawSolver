package com.jigsaw.solver.image.internal.solve;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.AssemblyValidation;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssemblyValidatorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void screensCompatibleNeighborsWithoutClaimingIdentityCorrectness() {
        Mat board = Mat.zeros(40, 40, CvType.CV_8UC1);
        Mat piece = new Mat(20, 20, CvType.CV_8UC1, new Scalar(255));
        try {
            var result = AssemblyValidator.validate(board, 2, 2, List.of(
                    placed("left", 0, 0, 0, 0, piece),
                    placed("right", 0, 1, 20, 0, piece)));
            assertEquals(AssemblyValidation.Status.CONSISTENT, result.status());
            assertEquals(2, result.placements().size());
            assertEquals(1, result.neighbors().size());
            assertTrue(result.neighbors().get(0).supportFraction() >= 0.9);
            assertTrue(result.note().contains("not proof"));
        } finally {
            board.release();
            piece.release();
        }
    }

    @Test
    void measuresOccupiedOverlapAndIgnoresTranslucentGuidePixels() {
        Mat board = new Mat(40, 40, CvType.CV_8UC1, new Scalar(120));
        Mat piece = new Mat(20, 20, CvType.CV_8UC1, new Scalar(255));
        try {
            var guideOnly = AssemblyValidator.validate(board, 2, 2,
                    List.of(placed("piece", 0, 0, 0, 0, piece)));
            assertEquals(0, guideOnly.placements().get(0).occupiedOverlapFraction(), 0.0001);
            assertEquals(AssemblyValidation.Status.UNVERIFIED, guideOnly.status());

            Mat occupied = board.submat(new Rect(0, 0, 20, 20));
            try {
                occupied.setTo(new Scalar(255));
            } finally {
                occupied.release();
            }
            var collision = AssemblyValidator.validate(board, 2, 2,
                    List.of(placed("piece", 0, 0, 0, 0, piece)));
            assertEquals(AssemblyValidation.Status.INCONSISTENT, collision.status());
            assertEquals(1, collision.placements().get(0).occupiedOverlapFraction(), 0.0001);
        } finally {
            board.release();
            piece.release();
        }
    }

    @Test
    void reportsPieceCollisionsAndSpillOutsideBoard() {
        Mat board = Mat.zeros(40, 40, CvType.CV_8UC1);
        Mat piece = new Mat(20, 20, CvType.CV_8UC1, new Scalar(255));
        try {
            var collision = AssemblyValidator.validate(board, 2, 2, List.of(
                    placed("left", 0, 0, 0, 0, piece),
                    placed("right", 0, 1, 16, 0, piece)));
            assertEquals(AssemblyValidation.Status.INCONSISTENT, collision.status());
            assertEquals(0.2, collision.neighbors().get(0).overlapFraction(), 0.0001);
            assertTrue(collision.issues().stream().anyMatch(issue -> issue.contains("overlap")));

            var spill = AssemblyValidator.validate(board, 2, 2,
                    List.of(placed("outside", 0, 0, -5, 0, piece)));
            assertEquals(AssemblyValidation.Status.INCONSISTENT, spill.status());
            assertEquals(0.25, spill.placements().get(0).outsideBoardFraction(), 0.0001);
        } finally {
            board.release();
            piece.release();
        }
    }

    @Test
    void reportsUnsupportedNeighborSeamsAndDuplicateAssignments() {
        Mat board = Mat.zeros(40, 40, CvType.CV_8UC1);
        Mat piece = new Mat(20, 15, CvType.CV_8UC1, new Scalar(255));
        try {
            var gap = AssemblyValidator.validate(board, 2, 2, List.of(
                    placed("left", 0, 0, 0, 0, piece),
                    placed("right", 0, 1, 24, 0, piece)));
            assertEquals(AssemblyValidation.Status.INCONSISTENT, gap.status());
            assertFalse(gap.neighbors().get(0).consistent());
            assertEquals(0, gap.neighbors().get(0).supportFraction(), 0.0001);

            var duplicate = AssemblyValidator.validate(board, 2, 2, List.of(
                    placed("same", 0, 0, 0, 0, piece),
                    placed("same", 0, 1, 24, 0, piece)));
            assertEquals(AssemblyValidation.Status.INCONSISTENT, duplicate.status());
            assertTrue(duplicate.issues().stream().anyMatch(issue -> issue.contains("Duplicate piece")));
        } finally {
            board.release();
            piece.release();
        }
    }

    @Test
    void leavesAnEmptyOrUnconstrainedAssemblyUnverified() {
        Mat board = Mat.zeros(40, 40, CvType.CV_8UC1);
        try {
            var result = AssemblyValidator.validate(board, 2, 2, List.of());
            assertEquals(AssemblyValidation.Status.UNVERIFIED, result.status());
            assertTrue(result.placements().isEmpty());
            assertTrue(result.neighbors().isEmpty());
        } finally {
            board.release();
        }
    }

    @Test
    void rendersRotatedMasksAtTheReportedBoardPose() {
        Mat piece = new Mat(10, 20, CvType.CV_8UC1, new Scalar(255));
        try (var rendered = AssemblyValidator.place("piece", 0, 0, piece, 2, 90, 30, 40, false)) {
            assertTrue(rendered.bounds().height >= 39);
            assertTrue(rendered.bounds().width <= 23);
            assertEquals(30, rendered.bounds().x + rendered.bounds().width / 2.0, 1);
            assertEquals(40, rendered.bounds().y + rendered.bounds().height / 2.0, 1);
        } finally {
            piece.release();
        }
    }

    @Test
    void alignsTheInferredPieceCenterRatherThanItsAsymmetricCanvas() {
        Mat canvas = Mat.zeros(60, 60, CvType.CV_8UC1);
        Mat visible = canvas.submat(new Rect(10, 15, 20, 10));
        try {
            visible.setTo(new Scalar(255));
            try (var rendered = AssemblyValidator.place(
                    "piece", 0, 0, canvas, 1, 90, 30, 40, false, 20, 20)) {
                Rect bounds = Imgproc.boundingRect(rendered.mask());
                assertEquals(30, rendered.bounds().x + bounds.x + bounds.width / 2.0, 1);
                assertEquals(40, rendered.bounds().y + bounds.y + bounds.height / 2.0, 1);
                assertEquals(10, bounds.width);
                assertEquals(20, bounds.height);
            }
        } finally {
            visible.release();
            canvas.release();
        }
    }

    private static AssemblyValidator.PlacedMask placed(
            String id, int row, int column, int x, int y, Mat mask) {
        return new AssemblyValidator.PlacedMask(id, row, column,
                new Rect(x, y, mask.cols(), mask.rows()), mask);
    }
}
