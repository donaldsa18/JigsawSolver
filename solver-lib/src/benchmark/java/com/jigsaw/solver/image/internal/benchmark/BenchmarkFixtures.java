package com.jigsaw.solver.image.internal.benchmark;

import java.util.Random;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

public final class BenchmarkFixtures {
    private BenchmarkFixtures() {
    }

    public static void drawPieceCircles(Mat image, int pieceCount, Scalar color) {
        int width = image.cols();
        int height = image.rows();
        int columns = pieceCount == 80 ? 10 : 30;
        int rows = pieceCount / columns;
        double spacing = Math.min((double) width / (columns + 1), (double) height / (rows + 1));
        int radius = (int) Math.round(spacing * 0.28);
        for (int row = 1; row <= rows; row++) {
            for (int column = 1; column <= columns; column++) {
                Imgproc.circle(image,
                        new Point(column * width / (double) (columns + 1),
                                row * height / (double) (rows + 1)),
                        radius, color, Imgproc.FILLED);
            }
        }
    }

    /** Deterministic "printed artwork": many overlapping colored shapes, giving features and a wide color range. */
    public static Mat artwork(int width, int height) {
        Mat image = new Mat(height, width, CvType.CV_8UC3, new Scalar(90, 110, 130));
        Random random = new Random(42);
        for (int shape = 0; shape < 900; shape++) {
            Scalar color = new Scalar(random.nextInt(256), random.nextInt(256), random.nextInt(256));
            Point center = new Point(random.nextInt(width), random.nextInt(height));
            int size = 6 + random.nextInt(Math.max(8, width / 30));
            if (random.nextBoolean()) {
                Imgproc.circle(image, center, size / 2, color, Imgproc.FILLED);
            } else {
                Imgproc.rectangle(image, center, new Point(center.x + size, center.y + size), color, Imgproc.FILLED);
            }
        }
        return image;
    }
}
