package com.jigsaw.solver.image.internal.detection;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocalTablePieceDetectorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void adaptsToPalerTexturedTableWithoutLosingAPalePiece() {
        Mat warmth = new Mat(180, 360, CvType.CV_32FC1, new Scalar(0.4));
        Mat region = new Mat(180, 360, CvType.CV_8UC1, new Scalar(255));
        Mat foreground = new Mat();
        try {
            Imgproc.rectangle(warmth, new Point(180, 0), new Point(359, 179),
                    new Scalar(0.16), Imgproc.FILLED);
            for (int y = 0; y < 180; y += 6) {
                Imgproc.line(warmth, new Point(180, y), new Point(359, y), new Scalar(0.13), 1);
            }
            Imgproc.rectangle(warmth, new Point(280, 70), new Point(300, 90),
                    new Scalar(0.04), Imgproc.FILLED);
            GrabCutPieceSlicer.localTableForeground(warmth, region, 0.4, 20, 20, foreground);

            assertEquals(0, foreground.get(65, 320)[0]);
            assertEquals(0, foreground.get(66, 320)[0]);
            assertEquals(255, foreground.get(80, 290)[0]);
            assertEquals(0, foreground.get(80, 50)[0]);
        } finally {
            warmth.release();
            region.release();
            foreground.release();
        }
    }

    @Test
    void excludedSamplesCannotChangeNeighbouringThresholds() {
        Mat warmth = new Mat(120, 180, CvType.CV_32FC1, new Scalar(0.3));
        Mat altered = warmth.clone();
        Mat region = new Mat(120, 180, CvType.CV_8UC1, new Scalar(255));
        Mat cleanMask = new Mat();
        Mat changedMask = new Mat();
        try {
            Imgproc.rectangle(region, new Point(0, 0), new Point(59, 59), new Scalar(0), Imgproc.FILLED);
            Imgproc.rectangle(altered, new Point(0, 0), new Point(59, 59),
                    new Scalar(0.65), Imgproc.FILLED);
            GrabCutPieceSlicer.localTableForeground(warmth, region, 0.3, 20, 20, cleanMask);
            GrabCutPieceSlicer.localTableForeground(altered, region, 0.3, 20, 20, changedMask);
            Core.bitwise_and(cleanMask, region, cleanMask);
            Core.bitwise_and(changedMask, region, changedMask);
            assertEquals(0, Core.norm(cleanMask, changedMask, Core.NORM_INF));
        } finally {
            warmth.release();
            altered.release();
            region.release();
            cleanMask.release();
            changedMask.release();
        }
    }

    @Test
    void emptySamplingRegionFallsBackToGlobalThreshold() {
        Mat warmth = new Mat(11, 17, CvType.CV_32FC1, new Scalar(0.17));
        Mat region = Mat.zeros(warmth.size(), CvType.CV_8UC1);
        Mat foreground = new Mat();
        try {
            warmth.put(5, 5, new float[]{0.19f});
            GrabCutPieceSlicer.localTableForeground(warmth, region, 0.3, 20, 20, foreground);
            assertEquals(255, foreground.get(0, 0)[0]);
            assertEquals(0, foreground.get(5, 5)[0]);
        } finally {
            warmth.release();
            region.release();
            foreground.release();
        }
    }

    @Test
    void apiSelectsLocalThresholdInsteadOfExistingGlobalThreshold() {
        Mat photo = new Mat(400, 900, CvType.CV_8UC3, new Scalar(80, 145, 200));
        Point[] region = corners(5, 5, 895, 395);
        Point[] board = corners(20, 250, 150, 380);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 80);
        try {
            Imgproc.rectangle(photo, new Point(600, 0), new Point(899, 399),
                    new Scalar(135, 160, 180), Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(700, 100), new Point(779, 179),
                    new Scalar(205, 195, 200), Imgproc.FILLED);
            List<MatOfPoint> local = LocalTablePieceDetector.detect(photo, region, board, size).orElseThrow();
            List<MatOfPoint> global = GrabCutPieceSlicer.slice(photo, region, board, size).orElseThrow();
            try {
                assertTrue(local.stream().map(Imgproc::boundingRect)
                        .anyMatch(bounds -> bounds.contains(new Point(740, 140))));
                assertTrue(local.size() < global.size(), "the global threshold segments more pale tabletop");
            } finally {
                local.forEach(MatOfPoint::release);
                global.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void slicesPieceOnUnevenTexturedWood() {
        Mat photo = new Mat(500, 900, CvType.CV_8UC3, new Scalar(80, 145, 200));
        Point[] region = corners(5, 5, 895, 495);
        Point[] board = corners(700, 300, 880, 480);
        try {
            Imgproc.rectangle(photo, new Point(480, 0), new Point(899, 499),
                    new Scalar(100, 150, 195), Imgproc.FILLED);
            for (int y = 0; y < 500; y += 12) {
                Imgproc.line(photo, new Point(480, y), new Point(899, y), new Scalar(95, 145, 190), 1);
            }
            Scalar pale = new Scalar(205, 195, 200);
            Imgproc.rectangle(photo, new Point(550, 100), new Point(649, 189), pale, Imgproc.FILLED);
            Imgproc.circle(photo, new Point(600, 92), 17, pale, Imgproc.FILLED);
            List<MatOfPoint> outlines = LocalTablePieceDetector.detect(
                    photo, region, board, new LoosePieceDetectionPipeline.PieceSizeEstimate(130, 130))
                    .orElseThrow();
            try {
                assertEquals(1, outlines.size());
                Rect bounds = Imgproc.boundingRect(outlines.get(0));
                assertTrue(Math.abs(bounds.x - 550) <= 8, bounds.toString());
                assertTrue(Math.abs(bounds.y - 75) <= 10, bounds.toString());
            } finally {
                outlines.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void returnsPhotoCoordinatesAndExcludesReferenceAfterUpscaling() {
        Mat photo = new Mat(240, 400, CvType.CV_8UC3, new Scalar(80, 145, 200));
        Point[] region = corners(50, 50, 350, 210);
        Point[] board = corners(260, 140, 320, 200);
        Point[] reference = corners(80, 80, 125, 125);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(25, 22);
        try {
            Imgproc.rectangle(photo, new Point(90, 90), new Point(114, 111),
                    new Scalar(205, 195, 200), Imgproc.FILLED);
            List<MatOfPoint> outlines = LocalTablePieceDetector.detect(photo, region, board, size).orElseThrow();
            try {
                assertEquals(1, outlines.size());
                Rect bounds = Imgproc.boundingRect(outlines.get(0));
                assertTrue(Math.abs(bounds.x - 90) <= 3, bounds.toString());
                assertTrue(Math.abs(bounds.y - 90) <= 3, bounds.toString());
            } finally {
                outlines.forEach(MatOfPoint::release);
            }
            List<MatOfPoint> excluded = LocalTablePieceDetector.detect(
                    photo, region, board, size, reference).orElseThrow();
            try {
                assertTrue(excluded.isEmpty());
            } finally {
                excluded.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void outsideOnlySkipsBoardPiecesAndKeepsReferenceExclusionAfterUpscaling() {
        Mat photo = new Mat(240, 400, CvType.CV_8UC3, new Scalar(80, 145, 200));
        Point[] region = corners(50, 50, 350, 210);
        Point[] board = corners(260, 140, 320, 200);
        Point[] reference = corners(80, 80, 125, 125);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(25, 22);
        try {
            Scalar pale = new Scalar(205, 195, 200);
            Imgproc.rectangle(photo, new Point(90, 90), new Point(114, 111), pale, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(280, 160), new Point(304, 181), pale, Imgproc.FILLED);
            List<MatOfPoint> all = LocalTablePieceDetector.detect(photo, region, board, size).orElseThrow();
            try {
                assertEquals(2, all.size(), "the original API still includes the on-board pass");
            } finally {
                all.forEach(MatOfPoint::release);
            }
            List<MatOfPoint> outside = LocalTablePieceDetector.detectOutside(photo, region, board, size).orElseThrow();
            try {
                assertEquals(1, outside.size());
                Rect bounds = Imgproc.boundingRect(outside.get(0));
                assertTrue(Math.abs(bounds.x - 90) <= 3, bounds.toString());
                assertTrue(Math.abs(bounds.y - 90) <= 3, bounds.toString());
            } finally {
                outside.forEach(MatOfPoint::release);
            }
            List<MatOfPoint> excluded = LocalTablePieceDetector.detectOutside(
                    photo, region, board, size, reference).orElseThrow();
            try {
                assertTrue(excluded.isEmpty(), "a suitable scene with no outside pieces stays present");
            } finally {
                excluded.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void outsideOnlyNeverReturnsABoardOverlappingOutlineWithoutUpscaling() {
        Mat photo = new Mat(400, 600, CvType.CV_8UC3, new Scalar(80, 145, 200));
        Mat boardMask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        Mat detectedMask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        Point[] region = corners(5, 5, 595, 395);
        Point[] board = corners(300, 120, 550, 350);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 80);
        MatOfPoint boardContour = new MatOfPoint(board);
        try {
            Scalar pale = new Scalar(205, 195, 200);
            Imgproc.rectangle(photo, new Point(80, 140), new Point(159, 219), pale, Imgproc.FILLED);
            Imgproc.rectangle(photo, new Point(270, 180), new Point(349, 259), pale, Imgproc.FILLED);
            Imgproc.fillPoly(boardMask, List.of(boardContour), new Scalar(255));
            List<MatOfPoint> outlines = LocalTablePieceDetector.detectOutside(photo, region, board, size)
                    .orElseThrow();
            try {
                assertTrue(outlines.stream().map(Imgproc::boundingRect)
                        .anyMatch(bounds -> bounds.contains(new Point(120, 180))));
                Imgproc.drawContours(detectedMask, outlines, -1, new Scalar(255), Imgproc.FILLED);
                Core.bitwise_and(boardMask, detectedMask, detectedMask);
                assertEquals(0, Core.countNonZero(detectedMask));
            } finally {
                outlines.forEach(MatOfPoint::release);
            }
        } finally {
            boardContour.release();
            photo.release();
            boardMask.release();
            detectedMask.release();
        }
    }

    @Test
    void distinguishesUnsuitableFromSuitableEmptyResult() {
        Point[] region = corners(5, 5, 395, 235);
        Point[] board = corners(260, 140, 320, 200);
        var size = new LoosePieceDetectionPipeline.PieceSizeEstimate(50, 50);
        Mat wood = new Mat(240, 400, CvType.CV_8UC3, new Scalar(80, 145, 200));
        Mat neutral = new Mat(240, 400, CvType.CV_8UC3, new Scalar(180, 180, 180));
        try {
            assertTrue(LocalTablePieceDetector.detect(wood, region, board, null).isEmpty());
            assertTrue(LocalTablePieceDetector.detect(neutral, region, board, size).isEmpty());
            assertTrue(LocalTablePieceDetector.detectOutside(wood, region, board, null).isEmpty());
            assertTrue(LocalTablePieceDetector.detectOutside(neutral, region, board, size).isEmpty());
            List<MatOfPoint> outlines = LocalTablePieceDetector.detect(wood, region, board, size).orElseThrow();
            try {
                assertTrue(outlines.isEmpty());
            } finally {
                outlines.forEach(MatOfPoint::release);
            }
            List<MatOfPoint> outside = LocalTablePieceDetector.detectOutside(wood, region, board, size).orElseThrow();
            try {
                assertTrue(outside.isEmpty());
            } finally {
                outside.forEach(MatOfPoint::release);
            }
        } finally {
            wood.release();
            neutral.release();
        }
    }

    private static Point[] corners(int x1, int y1, int x2, int y2) {
        return new Point[]{
                new Point(x1, y1), new Point(x2, y1), new Point(x2, y2), new Point(x1, y2)
        };
    }
}
