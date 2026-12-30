package com.jigsaw.solver.image.internal.detection;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import nu.pattern.OpenCV;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

@State(Scope.Thread)
public class LoosePieceDetectionBenchmark {
    private Mat mediumImage;
    private Mat largeImage;
    private Point[] mediumRegion;
    private Point[] largeRegion;
    private LoosePieceDetectionPipeline pipeline;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        pipeline = new LoosePieceDetectionPipeline();
        mediumImage = createFixture(1280, 960, 80);
        largeImage = createFixture(2560, 1920, 900);
        mediumRegion = fullImageRegion(mediumImage);
        largeRegion = fullImageRegion(largeImage);
        if (detect(mediumImage, mediumRegion) != 80 || detect(largeImage, largeRegion) != 900) {
            throw new IllegalStateException("Benchmark fixtures did not yield their expected piece counts.");
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        mediumImage.release();
        largeImage.release();
    }

    @Benchmark
    public int detectMediumWorkspace() {
        return detect(mediumImage, mediumRegion);
    }

    @Benchmark
    public int detectLargeWorkspace() {
        return detect(largeImage, largeRegion);
    }

    private int detect(Mat image, Point[] region) {
        try (LoosePieceDetectionPipeline.DetectionResult result =
                     pipeline.detect(image, null, region)) {
            return result.candidates().size();
        }
    }

    private static Mat createFixture(int width, int height, int pieceCount) {
        Mat image = new Mat(height, width, CvType.CV_8UC3, new Scalar(35, 90, 150));
        int columns = pieceCount == 80 ? 10 : 30;
        int rows = pieceCount / columns;
        double spacing = Math.min((double) width / (columns + 1), (double) height / (rows + 1));
        int radius = (int) Math.round(spacing * 0.28);
        for (int row = 1; row <= rows; row++) {
            for (int column = 1; column <= columns; column++) {
                Imgproc.circle(
                        image,
                        new Point(column * width / (double) (columns + 1),
                                row * height / (double) (rows + 1)),
                        radius,
                        new Scalar(245, 245, 245),
                        Imgproc.FILLED);
            }
        }
        return image;
    }

    private static Point[] fullImageRegion(Mat image) {
        return new Point[] {
                new Point(0, 0),
                new Point(image.cols() - 1, 0),
                new Point(image.cols() - 1, image.rows() - 1),
                new Point(0, image.rows() - 1)
        };
    }
}
