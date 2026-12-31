package com.jigsaw.solver.image.internal.annotation;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionSeededGrabCutTest {
    private static final Point[] REGION = rectangle(5, 5, 194, 154);
    private static final Point[] BOARD = rectangle(75, 50, 125, 100);
    private static final Point[] REFERENCE = rectangle(145, 105, 185, 145);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void segmentsWholeRegionAndExcludesBoardAndReference() throws Exception {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 110, 150));
        Imgproc.circle(photo, new Point(35, 40), 14, new Scalar(220, 210, 210), -1);
        Imgproc.circle(photo, new Point(160, 40), 12, new Scalar(35, 30, 40), -1);
        Imgproc.rectangle(photo, new Point(80, 55), new Point(120, 95), new Scalar(230, 230, 230), -1);
        Imgproc.rectangle(photo, new Point(150, 110), new Point(180, 140), new Scalar(230, 230, 230), -1);
        try {
            List<MatOfPoint> contours = RegionSeededGrabCut.slice(photo, REGION, BOARD, REFERENCE);
            try {
                assertEquals(2, contours.size());
                assertTrue(contains(contours, new Point(35, 40)));
                assertTrue(contains(contours, new Point(160, 40)));
                assertTrue(!contains(contours, new Point(100, 75)));
                assertTrue(!contains(contours, new Point(165, 125)));
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void rejectsMissingForegroundAndNonuniformBackground() {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 110, 150));
        try {
            IOException noForeground = assertThrows(IOException.class,
                    () -> RegionSeededGrabCut.slice(photo, REGION, BOARD, null));
            assertTrue(noForeground.getMessage().contains("inadequate"));
            Imgproc.rectangle(photo, new Point(100, 0), new Point(199, 159), new Scalar(220, 220, 220), -1);
            IOException uneven = assertThrows(IOException.class,
                    () -> RegionSeededGrabCut.slice(photo, REGION, BOARD, null));
            assertTrue(uneven.getMessage().contains("boundary"));
        } finally {
            photo.release();
        }
    }

    @Test
    void toleratesBoundaryOutliersAndExcludedArtworkEdges() throws Exception {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 110, 150));
        Imgproc.rectangle(photo, new Point(5, 5), new Point(50, 18), new Scalar(220, 220, 220), -1);
        Imgproc.rectangle(photo, new Point(140, 100), new Point(190, 149), new Scalar(220, 220, 220), -1);
        Imgproc.circle(photo, new Point(35, 40), 14, new Scalar(220, 210, 210), -1);
        try {
            List<MatOfPoint> contours = RegionSeededGrabCut.slice(photo, REGION, BOARD, REFERENCE);
            try {
                assertTrue(contains(contours, new Point(35, 40)));
                assertTrue(!contains(contours, new Point(165, 125)));
                assertTrue(!contains(contours, new Point(100, 75)));
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void boundaryOutliersAloneDoNotBecomeForegroundSeeds() {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 110, 150));
        Imgproc.rectangle(photo, new Point(5, 5), new Point(50, 18), new Scalar(220, 220, 220), -1);
        try {
            IOException error = assertThrows(IOException.class,
                    () -> RegionSeededGrabCut.slice(photo, REGION, BOARD, null));
            assertTrue(error.getMessage().contains("inadequate"));
        } finally {
            photo.release();
        }
    }

    @Test
    void foregroundConnectedToExcludedBoardCannotSeedGrabCut() {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 110, 150));
        Imgproc.rectangle(photo, new Point(65, 40), new Point(135, 110), new Scalar(220, 220, 220), -1);
        try {
            IOException error = assertThrows(IOException.class,
                    () -> RegionSeededGrabCut.slice(photo, REGION, BOARD, null));
            assertTrue(error.getMessage().contains("inadequate"));
        } finally {
            photo.release();
        }
    }

    @Test
    void rejectsAContourThatWouldEncloseTheBoard() {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 110, 150));
        Imgproc.circle(photo, new Point(100, 75), 50, new Scalar(220, 210, 210), 6);
        try {
            IOException error = assertThrows(IOException.class,
                    () -> RegionSeededGrabCut.slice(photo, REGION, BOARD, null));
            assertTrue(error.getMessage().contains("no usable contours"));
        } finally {
            photo.release();
        }
    }

    private static boolean contains(List<MatOfPoint> contours, Point point) {
        for (MatOfPoint contour : contours) {
            org.opencv.core.MatOfPoint2f polygon = new org.opencv.core.MatOfPoint2f(contour.toArray());
            try {
                if (Imgproc.pointPolygonTest(polygon, point, false) >= 0) {
                    return true;
                }
            } finally {
                polygon.release();
            }
        }
        return false;
    }

    private static Point[] rectangle(int x1, int y1, int x2, int y2) {
        return new Point[] {new Point(x1, y1), new Point(x2, y1), new Point(x2, y2), new Point(x1, y2)};
    }
}
