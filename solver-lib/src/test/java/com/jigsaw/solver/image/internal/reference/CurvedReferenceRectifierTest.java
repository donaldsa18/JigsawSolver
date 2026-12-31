package com.jigsaw.solver.image.internal.reference;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CurvedReferenceRectifierTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void fitsCurvedPrintedArtworkBoundaryToEveryOutputEdge() {
        Mat source = new Mat(500, 500, org.opencv.core.CvType.CV_8UC3, new Scalar(0, 0, 0));
        Point[] pageCorners = {
                new Point(50, 50),
                new Point(450, 50),
                new Point(450, 450),
                new Point(50, 450)
        };
        MatOfPoint printedArtwork = new MatOfPoint(curvedArtworkBoundary());
        try {
            Imgproc.rectangle(source, new org.opencv.core.Rect(50, 50, 401, 401),
                    new Scalar(245, 245, 245), Imgproc.FILLED);
            Imgproc.fillPoly(source, List.of(printedArtwork), new Scalar(70, 100, 180));
            CurvedReferenceRectifier.Result result = CurvedReferenceRectifier.rectify(source, pageCorners);
            try {
                assertTrue(result.dewarped());
                assertEquals(4, result.reliableEdges());
                assertTrue(result.image().cols() < 350);
                assertTrue(result.image().rows() < 350);
                assertArtworkReachesAllEdges(result.image());
            } finally {
                result.image().release();
            }
        } finally {
            printedArtwork.release();
            source.release();
        }
    }

    @Test
    void keepsPerspectiveCropWhenPrintedArtworkBoundaryIsNotVisible() {
        Mat source = new Mat(500, 500, org.opencv.core.CvType.CV_8UC3, new Scalar(0, 0, 0));
        Point[] pageCorners = {
                new Point(50, 50),
                new Point(450, 50),
                new Point(450, 450),
                new Point(50, 450)
        };
        try {
            Imgproc.rectangle(source, new org.opencv.core.Rect(50, 50, 401, 401),
                    new Scalar(245, 245, 245), Imgproc.FILLED);
            Mat perspective = PerspectiveCropper.rectify(source, pageCorners);
            CurvedReferenceRectifier.Result result = CurvedReferenceRectifier.rectify(source, pageCorners);
            try {
                assertFalse(result.dewarped());
                assertEquals(0, result.reliableEdges());
                assertEquals(0, Core.norm(perspective, result.image(), Core.NORM_INF));
            } finally {
                perspective.release();
                result.image().release();
            }
        } finally {
            source.release();
        }
    }

    private static Point[] curvedArtworkBoundary() {
        List<Point> points = new ArrayList<>();
        for (int index = 0; index <= 40; index++) {
            double parameter = index / 40.0;
            points.add(new Point(
                    100 + parameter * 300,
                    100 + 14 * Math.sin(Math.PI * parameter)));
        }
        for (int index = 0; index <= 40; index++) {
            double parameter = index / 40.0;
            points.add(new Point(
                    400 - 12 * Math.sin(Math.PI * parameter),
                    100 + parameter * 300));
        }
        for (int index = 40; index >= 0; index--) {
            double parameter = index / 40.0;
            points.add(new Point(
                    100 + parameter * 300,
                    400 - 14 * Math.sin(Math.PI * parameter)));
        }
        for (int index = 40; index >= 0; index--) {
            double parameter = index / 40.0;
            points.add(new Point(
                    100 + 12 * Math.sin(Math.PI * parameter),
                    100 + parameter * 300));
        }
        return points.toArray(Point[]::new);
    }

    private static void assertArtworkReachesAllEdges(Mat image) {
        int samples = 20;
        for (int index = 2; index < samples - 2; index++) {
            double parameter = (double) index / (samples - 1);
            int x = (int) Math.round(parameter * (image.cols() - 1));
            int y = (int) Math.round(parameter * (image.rows() - 1));
            assertTrue(isPrinted(image.get(0, x)), "Printed artwork should reach the top edge.");
            assertTrue(isPrinted(image.get(image.rows() - 1, x)), "Printed artwork should reach the bottom edge.");
            assertTrue(isPrinted(image.get(y, 0)), "Printed artwork should reach the left edge.");
            assertTrue(isPrinted(image.get(y, image.cols() - 1)), "Printed artwork should reach the right edge.");
        }
    }

    private static boolean isPrinted(double[] color) {
        return Math.abs(color[0] - 245) + Math.abs(color[1] - 245) + Math.abs(color[2] - 245) > 90;
    }
}
