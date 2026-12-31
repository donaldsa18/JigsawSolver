package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ForestBoundaryRefinerTest {
    private static final Point[] REGION = rectangle(0, 0, 119, 99);
    private static final Point[] BOARD = rectangle(0, 0, 10, 10);

    @BeforeAll
    static void load() {
        OpenCV.loadLocally();
    }

    @Test
    void expandsAnUndersegmentedCandidateOntoAVisiblePieceEdge() {
        Mat photo = new Mat(100, 120, CvType.CV_8UC3, new Scalar(25, 70, 120));
        Imgproc.rectangle(photo, new Point(30, 25), new Point(70, 65), new Scalar(210, 210, 210), -1);
        MatOfPoint original = new MatOfPoint(rectangle(32, 27, 68, 63));
        MatOfPoint refined = null;
        try {
            refined = ForestBoundaryRefiner.refineOne(photo, List.of(original), 0, REGION, BOARD, null);
            assertNotNull(refined);
            Rect before = Imgproc.boundingRect(original);
            Rect after = Imgproc.boundingRect(refined);
            assertTrue(after.width > before.width && after.height > before.height);
            assertTrue(after.x >= 29 && after.y >= 24
                    && after.x + after.width <= 72 && after.y + after.height <= 67);
        } finally {
            photo.release();
            original.release();
            if (refined != null) {
                refined.release();
            }
        }
    }

    @Test
    void keepsOriginalWhenThereIsNoVisibleBoundaryEvidence() {
        Mat photo = new Mat(100, 120, CvType.CV_8UC3, new Scalar(80, 80, 80));
        MatOfPoint original = new MatOfPoint(rectangle(30, 25, 70, 65));
        try {
            List<MatOfPoint> candidates = new ArrayList<>(List.of(original));
            ForestBoundaryRefiner.refine(photo, candidates, REGION, BOARD, null);
            assertTrue(candidates.get(0) == original);
        } finally {
            photo.release();
            original.release();
        }
    }

    @Test
    void rejectsAVisibleButExcessivelyLargeExpansion() {
        Mat photo = new Mat(100, 120, CvType.CV_8UC3, new Scalar(25, 70, 120));
        Imgproc.rectangle(photo, new Point(24, 19), new Point(76, 71), new Scalar(210, 210, 210), -1);
        MatOfPoint original = new MatOfPoint(rectangle(30, 25, 70, 65));
        try {
            assertNull(ForestBoundaryRefiner.refineOne(photo, List.of(original), 0, REGION, BOARD, null));
        } finally {
            photo.release();
            original.release();
        }
    }

    @Test
    void rejectsCandidateTouchingExcludedBoardOrNeighbor() {
        Mat photo = new Mat(100, 120, CvType.CV_8UC3, new Scalar(30, 70, 110));
        Imgproc.rectangle(photo, new Point(30, 25), new Point(70, 65), new Scalar(220, 220, 220), -1);
        MatOfPoint original = new MatOfPoint(rectangle(32, 27, 68, 63));
        MatOfPoint neighbor = new MatOfPoint(rectangle(68, 30, 80, 50));
        try {
            assertNull(ForestBoundaryRefiner.refineOne(photo, List.of(original), 0, REGION,
                    rectangle(20, 20, 40, 40), null));
            assertNull(ForestBoundaryRefiner.refineOne(photo, List.of(original, neighbor), 0, REGION, BOARD, null));
        } finally {
            photo.release();
            original.release();
            neighbor.release();
        }
    }

    private static Point[] rectangle(int x1, int y1, int x2, int y2) {
        return new Point[]{new Point(x1, y1), new Point(x2, y1),
                new Point(x2, y2), new Point(x1, y2)};
    }
}
