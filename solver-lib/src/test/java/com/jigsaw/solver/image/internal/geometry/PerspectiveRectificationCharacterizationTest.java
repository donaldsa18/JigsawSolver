package com.jigsaw.solver.image.internal.geometry;

import java.lang.reflect.Method;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PerspectiveRectificationCharacterizationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void preservesPixelsAndSizingForBothRectifiers() throws Exception {
        Mat source = new Mat(110, 150, CvType.CV_8UC3);
        byte[] pixels = new byte[110 * 150 * 3];
        for (int i = 0; i < pixels.length; i++) {
            pixels[i] = (byte) (i * 37 + i / 17);
        }
        source.put(0, 0, pixels);
        Method referenceRectify = Class.forName("com.jigsaw.solver.image.internal.reference.ReferenceArtworkExtractor")
                .getDeclaredMethod("rectify", Mat.class, Point[].class);
        referenceRectify.setAccessible(true);
        try {
            for (Point[] corners : new Point[][]{
                    {new Point(3, 5), new Point(43, 7), new Point(45, 37), new Point(2, 35)},
                    {new Point(5, 6), new Point(137, 11), new Point(130, 100), new Point(10, 104)}
            }) {
                check(source, corners, false, PerspectiveCropper.rectify(source, corners));
                check(source, corners, true, (Mat) referenceRectify.invoke(null, source, corners));
            }
        } finally {
            source.release();
        }
    }

    private static void check(Mat source, Point[] corners, boolean reference, Mat actual) {
        double width = Math.max(distance(corners[0], corners[1]), distance(corners[3], corners[2]));
        double height = Math.max(distance(corners[0], corners[3]), distance(corners[1], corners[2]));
        Size size = reference
                ? new Size(Math.max(64, width), Math.max(64, height))
                : new Size(Math.max(1, Math.round(width)), Math.max(1, Math.round(height)));
        MatOfPoint2f input = new MatOfPoint2f(corners);
        MatOfPoint2f output = new MatOfPoint2f(new Point(0, 0), new Point(size.width - 1, 0),
                new Point(size.width - 1, size.height - 1), new Point(0, size.height - 1));
        Mat transform = Imgproc.getPerspectiveTransform(input, output);
        Mat expected = new Mat();
        try {
            Imgproc.warpPerspective(source, expected, transform, size);
            assertEquals(expected.rows(), actual.rows());
            assertEquals(expected.cols(), actual.cols());
            assertEquals(0, Core.norm(expected, actual, Core.NORM_INF));
        } finally {
            input.release();
            output.release();
            transform.release();
            expected.release();
            actual.release();
        }
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }
}
