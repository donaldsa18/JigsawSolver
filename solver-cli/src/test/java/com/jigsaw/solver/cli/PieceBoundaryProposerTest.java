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
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
    void findsForegroundComponentWhenClickIsJustOutsideIt() {
        Mat image = new Mat(120, 160, CvType.CV_8UC3, new Scalar(80, 80, 80));
        Mat foreground = Mat.zeros(image.rows(), image.cols(), CvType.CV_8UC1);
        Imgproc.circle(foreground, new Point(80, 60), 20, new Scalar(255), Imgproc.FILLED);

        try {
            List<Point> outline = new PieceBoundaryProposer().propose(
                    image, foreground, new Point(56, 60), 40, 40);
            assertTrue(outline.size() >= 3);
            Rect bounds = boundsOf(outline);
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

    @Test
    void nearestLabelPreservesSearchBoundsAndTieOrder() {
        Mat labels = Mat.zeros(5, 6, CvType.CV_32SC1);
        try {
            assertEquals(0, PieceBoundaryProposer.nearestLabel(labels, new Point(0, 0), 2));
            labels.put(0, 2, new int[] {7});
            labels.put(1, 1, new int[] {9});
            labels.put(4, 5, new int[] {11});
            assertEquals(7, PieceBoundaryProposer.nearestLabel(labels, new Point(1, 0), 1));
            assertEquals(9, PieceBoundaryProposer.nearestLabel(labels, new Point(0.7, 0.8), 1));
            assertEquals(0, PieceBoundaryProposer.nearestLabel(labels, new Point(4, 0), 1));
            assertEquals(11, PieceBoundaryProposer.nearestLabel(labels, new Point(5, 4), 1));
        } finally {
            labels.release();
        }
    }

    @Test
    void nearestLabelMatchesOriginalSearchOnRandomMasks() {
        Random random = new Random(3821);
        Mat labels = new Mat(19, 23, CvType.CV_32SC1);
        try {
            for (int iteration = 0; iteration < 100; iteration++) {
                int[] values = new int[labels.rows() * labels.cols()];
                for (int index = 0; index < values.length; index++) {
                    values[index] = random.nextInt(5) == 0 ? 1 + random.nextInt(100) : 0;
                }
                labels.put(0, 0, values);
                Point seed = new Point(random.nextInt(labels.cols()) + 0.25,
                        random.nextInt(labels.rows()) + 0.25);
                int radius = 1 + random.nextInt(10);
                assertEquals(originalNearestLabel(labels, seed, radius),
                        PieceBoundaryProposer.nearestLabel(labels, seed, radius));
            }
        } finally {
            labels.release();
        }
    }

    private static int originalNearestLabel(Mat labels, Point seed, int radius) {
        int centerX = (int) Math.round(seed.x);
        int centerY = (int) Math.round(seed.y);
        int bestLabel = 0;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int y = Math.max(0, centerY - radius); y <= Math.min(labels.rows() - 1, centerY + radius); y++) {
            for (int x = Math.max(0, centerX - radius); x <= Math.min(labels.cols() - 1, centerX + radius); x++) {
                int label = (int) labels.get(y, x)[0];
                double distance = Math.hypot(seed.x - x, seed.y - y);
                if (label > 0 && distance < bestDistance) {
                    bestDistance = distance;
                    bestLabel = label;
                }
            }
        }
        return bestLabel;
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
