package com.jigsaw.solver.image.internal.board;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardBorderRetentionTest {
    @BeforeAll
    static void loadOpenCv() {
        nu.pattern.OpenCV.loadLocally();
    }

    @Test
    void selectsDistributedBorderRecoveryButNotAnIntactBaseline() {
        Mat context = context(false);
        Mat baseline = baseline();
        Mat candidate = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        try {
            assertTrue(BoardBorderRetention.selectCandidate(context, new Rect(20, 20, 160, 160),
                    20, 20, baseline, candidate));
            candidate.put(120, 120, 0);
            assertFalse(BoardBorderRetention.selectCandidate(context, new Rect(20, 20, 160, 160),
                    20, 20, baseline, candidate));
            candidate.put(120, 120, 255);
            baseline.setTo(new Scalar(255));
            assertFalse(BoardBorderRetention.selectCandidate(context, new Rect(20, 20, 160, 160),
                    20, 20, baseline, candidate));
        } finally {
            context.release();
            baseline.release();
            candidate.release();
        }
    }

    @Test
    void rejectsTableConflictsPartialAlphaAndInvalidScale() {
        Mat context = context(true);
        Mat baseline = baseline();
        Mat candidate = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        try {
            Rect board = new Rect(20, 20, 160, 160);
            assertFalse(BoardBorderRetention.selectCandidate(context, board, 20, 20, baseline, candidate));
            context.release();
            context = context(false);
            assertFalse(BoardBorderRetention.selectCandidate(context, board, 0, 20, baseline, candidate));
            Imgproc.rectangle(baseline, new Rect(20, 4, 4, 5), new Scalar(230), Imgproc.FILLED);
            Imgproc.rectangle(candidate, new Rect(20, 4, 4, 5), new Scalar(230), Imgproc.FILLED);
            assertFalse(BoardBorderRetention.selectCandidate(context, board, 20, 20, baseline, candidate));
        } finally {
            context.release();
            baseline.release();
            candidate.release();
        }
    }

    @Test
    void recoveryIsDeterministicAndDoesNotAdvanceCallerRandomState() {
        Mat source = context(false);
        Mat first = baseline();
        Mat second = baseline();
        Mat expected = new Mat(16, 16, CvType.CV_32FC1);
        Mat actual = new Mat(16, 16, CvType.CV_32FC1);
        Point[] corners = {new Point(20, 20), new Point(179, 20),
                new Point(179, 179), new Point(20, 179)};
        try {
            first.put(120, 120, 230);
            second.put(120, 120, 230);
            Core.setRNGSeed(42);
            Core.randu(expected, 0, 1);
            Core.setRNGSeed(42);
            BoardBorderRetention.recover(source, corners, first, new PieceSizeEstimate(20, 20));
            Core.randu(actual, 0, 1);
            assertEquals(0, Core.norm(expected, actual, Core.NORM_INF));
            BoardBorderRetention.recover(source, corners, second, new PieceSizeEstimate(20, 20));
            assertEquals(0, Core.norm(first, second, Core.NORM_INF));
            assertEquals(255, (int) first.get(4, 30)[0]);
            assertEquals(230, (int) first.get(120, 120)[0]);
        } finally {
            source.release();
            first.release();
            second.release();
            expected.release();
            actual.release();
        }
    }

    @Test
    void recoveryAbstainsWhenScaleUnknownOrContextIsClipped() {
        Mat source = context(false);
        Mat before = baseline();
        Mat actual = before.clone();
        Point[] corners = {new Point(0, 0), new Point(159, 0),
                new Point(159, 159), new Point(0, 159)};
        try {
            BoardBorderRetention.recover(source, corners, actual, null);
            assertEquals(0, Core.norm(before, actual, Core.NORM_INF));
            BoardBorderRetention.recover(source, corners, actual, new PieceSizeEstimate(20, 20));
            assertEquals(0, Core.norm(before, actual, Core.NORM_INF));
        } finally {
            source.release();
            before.release();
            actual.release();
        }
    }

    @Test
    void recoveryAbstainsForExcessiveContext() {
        Mat source = context(false);
        Mat alpha = Mat.zeros(1600, 1600, CvType.CV_8UC1);
        Point[] corners = {new Point(20, 20), new Point(179, 20),
                new Point(179, 179), new Point(20, 179)};
        try {
            BoardBorderRetention.recover(source, corners, alpha, new PieceSizeEstimate(20, 20));
            assertEquals(0, Core.countNonZero(alpha));
        } finally {
            source.release();
            alpha.release();
        }
    }

    private static Mat context(boolean tableOnly) {
        Mat context = new Mat(200, 200, CvType.CV_8UC3, new Scalar(20, 70, 150));
        if (!tableOnly) {
            Imgproc.rectangle(context, new Rect(20, 20, 160, 160),
                    new Scalar(220, 80, 30), Imgproc.FILLED);
        }
        return context;
    }

    private static Mat baseline() {
        Mat baseline = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        Imgproc.rectangle(baseline, new Rect(0, 0, 160, 9), new Scalar(0), Imgproc.FILLED);
        Imgproc.rectangle(baseline, new Rect(0, 0, 9, 160), new Scalar(0), Imgproc.FILLED);
        return baseline;
    }
}
