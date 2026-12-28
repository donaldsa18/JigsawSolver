package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class PieceBoundaryProposerTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void returnsExistingForegroundComponentAroundClickedPiece() {
        Mat image = new Mat(120, 160, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat foreground = Mat.zeros(image.rows(), image.cols(), CvType.CV_8UC1);
        Imgproc.circle(foreground, new Point(80, 60), 20, new Scalar(255), Imgproc.FILLED);

        try {
            List<Point> outline = new PieceBoundaryProposer().propose(
                    image, foreground, new Point(80, 60), 40, 40);

            Rect bounds = boundsOf(outline);
            assertTrue(outline.size() >= 3);
            assertTrue(Math.abs(bounds.x - 60) <= 2);
            assertTrue(Math.abs(bounds.y - 40) <= 2);
            assertTrue(Math.abs(bounds.width - 41) <= 3);
            assertTrue(Math.abs(bounds.height - 41) <= 3);
        } finally {
            image.release();
            foreground.release();
        }
    }

    @Test
    void usesClickSeededGrabCutWhenForegroundMaskMissesPiece() {
        Mat image = new Mat(120, 160, CvType.CV_8UC3, new Scalar(90, 90, 90));
        Imgproc.circle(image, new Point(80, 60), 18, new Scalar(20, 20, 230), Imgproc.FILLED);
        Mat foreground = Mat.zeros(image.rows(), image.cols(), CvType.CV_8UC1);

        try {
            List<Point> outline = new PieceBoundaryProposer().propose(
                    image, foreground, new Point(80, 60), 36, 36);

            assertTrue(outline.size() >= 3);
            Rect bounds = boundsOf(outline);
            assertTrue(bounds.width >= 25 && bounds.width <= 60);
            assertTrue(bounds.height >= 25 && bounds.height <= 60);
        } finally {
            image.release();
            foreground.release();
        }
    }

    private static Rect boundsOf(List<Point> points) {
        MatOfPoint contour = new MatOfPoint(points.toArray(Point[]::new));
        try {
            return Imgproc.boundingRect(contour);
        } finally {
            contour.release();
        }
    }
}
