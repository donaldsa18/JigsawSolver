package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardReferenceCalibrationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void correctsAffineColorDifferencesWithoutChangingForegroundMask() {
        Mat reference = new Mat(280, 360, CvType.CV_8UC3, new Scalar(35, 40, 50));
        Mat board = new Mat();
        Mat foreground = new Mat();
        Mat alpha = new Mat();
        Mat missingArea = null;
        try {
            for (int index = 0; index < 24; index++) {
                int x = 20 + (index % 6) * 55;
                int y = 20 + (index / 6) * 60;
                Imgproc.circle(reference, new Point(x, y), 12 + index % 7,
                        new Scalar(45 + index * 7, 220 - index * 5, 65 + index * 6), Imgproc.FILLED);
                Imgproc.line(reference, new Point(x - 15, y + 20), new Point(x + 25, y + 32),
                        new Scalar(220 - index * 5, 30 + index * 7, 180), 3);
            }
            applyAffineTransform(reference, board,
                    new double[] {0.92, 1.07, 0.95},
                    new double[] {14, -10, 8});
            Imgproc.rectangle(board, new org.opencv.core.Rect(0, 0, 30, 30),
                    new Scalar(240, 10, 240), Imgproc.FILLED);
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
            Core.extractChannel(foreground, alpha, 3);
            missingArea = alpha.submat(new Rect(115, 90, 100, 100));
            missingArea.setTo(new Scalar(0));
            Core.insertChannel(alpha, foreground, 3);

            BoardReferenceCalibration.Result result =
                    BoardReferenceCalibration.correct(board, foreground, reference);
            try {
                assertTrue(result.reliable(), result.note());
                assertNotNull(result.correctedReference());
                assertTrue(result.correctedReference().cols() == board.cols());
                assertTrue(result.correctedReference().rows() == board.rows());
                assertTrue(result.colorGains().length == 3);
                assertTrue(result.colorBiases().length == 3);
                assertEquals(0.92, result.colorGains()[0], 0.15);
                assertEquals(1.07, result.colorGains()[1], 0.15);
                assertEquals(0.95, result.colorGains()[2], 0.15);
                assertEquals(14, result.colorBiases()[0], 15);
                assertEquals(-10, result.colorBiases()[1], 15);
                assertEquals(8, result.colorBiases()[2], 15);
                assertTrue(Core.norm(board, result.correctedReference(), Core.NORM_L1)
                        < Core.norm(board, reference, Core.NORM_L1));
                assertTrue(foreground.get(130, 155)[3] == 0);
            } finally {
                if (result.correctedReference() != null) {
                    result.correctedReference().release();
                }
            }
        } finally {
            if (missingArea != null) {
                missingArea.release();
            }
            alpha.release();
            foreground.release();
            board.release();
            reference.release();
        }
    }

    @Test
    void correctsSmoothSpatialLabDriftAfterAffineCalibration() {
        Mat reference = new Mat(280, 360, CvType.CV_8UC3, new Scalar(35, 40, 50));
        Mat affineBoard = new Mat();
        Mat board = new Mat();
        Mat foreground = new Mat();
        try {
            for (int index = 0; index < 24; index++) {
                int x = 20 + (index % 6) * 55;
                int y = 20 + (index / 6) * 60;
                Imgproc.circle(reference, new Point(x, y), 12 + index % 7,
                        new Scalar(45 + index * 7, 220 - index * 5, 65 + index * 6), Imgproc.FILLED);
                Imgproc.line(reference, new Point(x - 15, y + 20), new Point(x + 25, y + 32),
                        new Scalar(220 - index * 5, 30 + index * 7, 180), 3);
            }

            double[] gains = {0.92, 1.07, 0.95};
            double[] biases = {14, -10, 8};
            applyAffineTransform(reference, affineBoard, gains, biases);
            applySmoothLabDrift(affineBoard, board);
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);

            BoardReferenceCalibration.Result result =
                    BoardReferenceCalibration.correct(board, foreground, reference);
            try {
                assertTrue(result.reliable(), result.note());
                assertTrue(result.spatialApplied(), result.note());
                assertTrue(
                        Core.norm(board, result.correctedReference(), Core.NORM_L1)
                                < Core.norm(board, affineBoard, Core.NORM_L1) * 0.8,
                        "Spatial correction should improve over the global affine transform.");
            } finally {
                if (result.correctedReference() != null) {
                    result.correctedReference().release();
                }
            }
        } finally {
            foreground.release();
            board.release();
            affineBoard.release();
            reference.release();
        }
    }

    private static void applySmoothLabDrift(Mat source, Mat destination) {
        Mat bgrFloat = new Mat();
        Mat lab = new Mat();
        Mat correctedBgrFloat = new Mat();
        try {
            source.convertTo(bgrFloat, CvType.CV_32FC3, 1.0 / 255.0);
            Imgproc.cvtColor(bgrFloat, lab, Imgproc.COLOR_BGR2Lab);
            float[] values = new float[Math.toIntExact(source.total()) * 3];
            lab.get(0, 0, values);
            for (int y = 0; y < source.rows(); y++) {
                double normalizedY = 2.0 * y / (source.rows() - 1) - 1;
                for (int x = 0; x < source.cols(); x++) {
                    double normalizedX = 2.0 * x / (source.cols() - 1) - 1;
                    int offset = (y * source.cols() + x) * 3;
                    values[offset] += (float) (
                            7 * normalizedX + 4 * normalizedY + 2 * normalizedX * normalizedY);
                    values[offset + 1] += (float) (1.5 * normalizedX - normalizedY);
                    values[offset + 2] += (float) (-normalizedX + 2 * normalizedY);
                }
            }
            lab.put(0, 0, values);
            Imgproc.cvtColor(lab, correctedBgrFloat, Imgproc.COLOR_Lab2BGR);
            correctedBgrFloat.convertTo(destination, CvType.CV_8UC3, 255);
        } finally {
            correctedBgrFloat.release();
            lab.release();
            bgrFloat.release();
        }
    }

    private static void applyAffineTransform(
            Mat source, Mat destination, double[] gains, double[] biases) {
        int pixels = Math.toIntExact(source.total());
        byte[] image = new byte[pixels * 3];
        source.get(0, 0, image);
        for (int pixel = 0; pixel < pixels; pixel++) {
            int offset = pixel * 3;
            for (int channel = 0; channel < 3; channel++) {
                int value = (int) Math.round(
                        gains[channel] * (image[offset + channel] & 0xff) + biases[channel]);
                image[offset + channel] = (byte) Math.max(0, Math.min(255, value));
            }
        }
        destination.create(source.rows(), source.cols(), source.type());
        destination.put(0, 0, image);
    }
}
