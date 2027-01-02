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

import com.jigsaw.solver.image.internal.reference.ReferenceRegistration;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardOcclusionMaskTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void projectsTheFullObjectIntoBoardSpaceAndClipsAnOutsideObject() {
        Point[] board = {
                new Point(100, 100), new Point(499, 100),
                new Point(499, 499), new Point(100, 499)
        };
        Point[] inside = {
                new Point(180, 180), new Point(320, 180),
                new Point(320, 320), new Point(180, 320)
        };
        Point[] outside = {
                new Point(510, 180), new Point(650, 180),
                new Point(650, 320), new Point(510, 320)
        };
        Mat insideMask = BoardOcclusionMask.project(board, inside, 400, 400);
        Mat outsideMask = BoardOcclusionMask.project(board, outside, 400, 400);
        Mat foreground = new Mat(400, 400, CvType.CV_8UC1, new Scalar(255));
        try {
            assertTrue(Core.countNonZero(insideMask) > 0);
            assertEquals(0, Core.countNonZero(outsideMask));
            assertEquals(GridOccupancy.classify(foreground, 4, 4),
                    GridOccupancy.classify(foreground, outsideMask, 4, 4));
            assertEquals(GridOccupancy.State.OCCUPIED,
                    GridOccupancy.classify(foreground, outsideMask, 4, 4).get(0).state());
            assertEquals(GridOccupancy.State.OCCUPIED, GridOccupancy.classify(foreground, 4, 4).get(0).state());
        } finally {
            insideMask.release();
            outsideMask.release();
            foreground.release();
        }
    }

    @Test
    void occludedPrintedSeamsDoNotInferAPlacedPieceGrid() {
        Mat board = new Mat(400, 400, CvType.CV_8UC3, new Scalar(210, 210, 210));
        Mat foreground = Mat.zeros(400, 400, CvType.CV_8UC1);
        Mat occlusion = Mat.zeros(400, 400, CvType.CV_8UC1);
        try {
            Imgproc.rectangle(foreground, new Rect(50, 50, 300, 300), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(occlusion, new Rect(50, 50, 300, 300), new Scalar(255), Imgproc.FILLED);
            for (int coordinate = 50; coordinate <= 350; coordinate += 50) {
                Imgproc.line(board, new Point(coordinate, 50), new Point(coordinate, 350),
                        new Scalar(20, 20, 20), 2);
                Imgproc.line(board, new Point(50, coordinate), new Point(350, coordinate),
                        new Scalar(20, 20, 20), 2);
            }

            var baseline = PlacedPieceOutliner.outline(board, foreground);
            var masked = PlacedPieceOutliner.outline(board, foreground, occlusion);

            assertTrue(baseline.columns() > 0 && baseline.rows() > 0, baseline.toString());
            assertEquals(0, masked.columns());
            assertEquals(0, masked.rows());
        } finally {
            board.release();
            foreground.release();
            occlusion.release();
        }
    }

    @Test
    void excludesOccludedPixelsFromReferenceFeatureDetection() {
        Mat board = new Mat(160, 160, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat reference = new Mat(160, 160, CvType.CV_8UC3, new Scalar(255, 255, 255));
        Mat occlusion = new Mat(160, 160, CvType.CV_8UC1, new Scalar(255));
        Mat aligned = null;
        try {
            for (int y = 10; y < 150; y += 20) {
                for (int x = 10; x < 150; x += 20) {
                    Imgproc.circle(board, new Point(x, y), 5, new Scalar(0, 180, 240), Imgproc.FILLED);
                    Imgproc.circle(reference, new Point(x, y), 5, new Scalar(0, 100, 160), Imgproc.FILLED);
                }
            }
            var result = ReferenceRegistration.registerReference(board, reference, occlusion);
            aligned = result.alignedReference();

            assertFalse(result.colorAvailable());
            assertTrue(result.note().contains("Could not register"), result.note());
        } finally {
            board.release();
            reference.release();
            occlusion.release();
            if (aligned != null) {
                aligned.release();
            }
        }
    }
}
