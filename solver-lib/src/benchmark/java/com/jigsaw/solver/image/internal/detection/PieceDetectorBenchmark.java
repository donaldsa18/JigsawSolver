package com.jigsaw.solver.image.internal.detection;

import java.util.List;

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

import nu.pattern.OpenCV;

@State(Scope.Thread)
public class PieceDetectorBenchmark {
    private Mat mediumImage;
    private Mat largeImage;
    private PieceDetector detector;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        detector = new PieceDetector();
        mediumImage = createFixture(1280, 960, 80);
        largeImage = createFixture(2560, 1920, 900);
        if (detect(mediumImage) != 80 || detect(largeImage) != 900) {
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
        return detect(mediumImage);
    }

    @Benchmark
    public int detectLargeWorkspace() {
        return detect(largeImage);
    }

    private int detect(Mat image) {
        List<PieceCandidate> candidates = detector.detect(image);
        try {
            return candidates.size();
        } finally {
            candidates.forEach(PieceCandidate::close);
        }
    }

    private static Mat createFixture(int width, int height, int pieceCount) {
        Mat image = Mat.zeros(height, width, CvType.CV_8UC3);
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
                        new Scalar(255, 255, 255),
                        Imgproc.FILLED);
            }
        }
        return image;
    }
}
