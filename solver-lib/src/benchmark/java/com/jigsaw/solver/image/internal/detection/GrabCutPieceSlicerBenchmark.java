package com.jigsaw.solver.image.internal.detection;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import nu.pattern.OpenCV;

@BenchmarkMode(Mode.SingleShotTime)
@Fork(1)
@Measurement(iterations = 5)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3)
public class GrabCutPieceSlicerBenchmark {
    private Mat mediumPhoto;
    private Mat largePhoto;
    private Point[] mediumRegion;
    private Point[] largeRegion;
    private Point[] mediumBoard;
    private Point[] largeBoard;
    private LoosePieceDetectionPipeline.PieceSizeEstimate mediumSize;
    private LoosePieceDetectionPipeline.PieceSizeEstimate largeSize;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        mediumPhoto = createFixture(1280, 960, 10, 8, 27);
        largePhoto = createFixture(2560, 1920, 30, 30, 17);
        mediumRegion = fullImageRegion(mediumPhoto);
        largeRegion = fullImageRegion(largePhoto);
        mediumBoard = boardAt(10, 10);
        largeBoard = boardAt(2520, 1880);
        mediumSize = new LoosePieceDetectionPipeline.PieceSizeEstimate(54, 54);
        largeSize = new LoosePieceDetectionPipeline.PieceSizeEstimate(34, 34);
        verifyFixture(
                "medium", mediumPhoto, mediumRegion, mediumBoard, mediumSize, 80,
                List.of(
                        "cfdc71ae194ecbdaa4d13cbd04ebfbb5dd4d85280895e3b271424ec3bcfa478b",
                        "be115735407b9836918ed0ecd508b2d9a0738a8e8c035bd9b2720b9f2b6e1940"));
        verifyFixture(
                "large", largePhoto, largeRegion, largeBoard, largeSize, 900,
                List.of(
                        "e947f56c9ccf69d1cbd18fa03cd0f87ec070af71af2cecdc80c0381111fce88d",
                        "5c63b9f78bb4e9d9143719817c9f4151c9572ad10a0b8b9f325bf65cdee6793d"));
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        mediumPhoto.release();
        largePhoto.release();
    }

    @Benchmark
    public int sliceMediumWarmTable() {
        return slice(mediumPhoto, mediumRegion, mediumBoard, mediumSize);
    }

    @Benchmark
    public int sliceLargeWarmTable() {
        return slice(largePhoto, largeRegion, largeBoard, largeSize);
    }

    private static int slice(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        List<MatOfPoint> pieces = GrabCutPieceSlicer.slice(photo, region, board, size).orElseThrow();
        try {
            return pieces.size();
        } finally {
            pieces.forEach(MatOfPoint::release);
        }
    }

    private static void verifyFixture(
            String name, Mat photo, Point[] region, Point[] board,
            LoosePieceDetectionPipeline.PieceSizeEstimate size, int expectedCount, List<String> expected) {
        List<MatOfPoint> pieces = GrabCutPieceSlicer.slice(photo, region, board, size).orElseThrow();
        try {
            if (pieces.size() != expectedCount) {
                throw new IllegalStateException(
                        "Expected " + expectedCount + " warm-table contours, got " + pieces.size() + ".");
            }
            try {
                List<String> actual = fingerprints(photo, pieces);
                if (!expected.equals(actual)) {
                    throw new IllegalStateException(name + " warm-table contour or mask fingerprint changed.");
                }
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException(exception);
            }
        } finally {
            pieces.forEach(MatOfPoint::release);
        }
    }

    private static List<String> fingerprints(Mat photo, List<MatOfPoint> pieces)
            throws NoSuchAlgorithmException {
        StringBuilder orderedContours = new StringBuilder();
        for (MatOfPoint piece : pieces) {
            if (piece.type() != CvType.CV_32SC2) {
                throw new IllegalStateException("Returned contours must retain integer photo coordinates.");
            }
            StringBuilder coordinates = new StringBuilder();
            for (Point point : piece.toArray()) {
                coordinates.append((int) point.x).append(',').append((int) point.y).append(';');
            }
            orderedContours.append(sha256(coordinates.toString()
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8))).append(';');
        }
        Mat mask = Mat.zeros(photo.size(), CvType.CV_8UC1);
        try {
            Imgproc.fillPoly(mask, pieces, new Scalar(255));
            byte[] pixels = new byte[(int) mask.total()];
            mask.get(0, 0, pixels);
            return List.of(sha256(orderedContours.toString()
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)), sha256(pixels));
        } finally {
            mask.release();
        }
    }

    private static String sha256(byte[] input) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
    }

    private static Mat createFixture(int width, int height, int columns, int rows, int radius) {
        Mat image = new Mat(height, width, CvType.CV_8UC3, new Scalar(80, 145, 200));
        for (int row = 1; row <= rows; row++) {
            for (int column = 1; column <= columns; column++) {
                Imgproc.circle(image,
                        new Point(column * width / (double) (columns + 1),
                                row * height / (double) (rows + 1)),
                        radius, new Scalar(205, 195, 200), Imgproc.FILLED);
            }
        }
        return image;
    }

    private static Point[] fullImageRegion(Mat image) {
        return new Point[]{
                new Point(0, 0),
                new Point(image.cols() - 1, 0),
                new Point(image.cols() - 1, image.rows() - 1),
                new Point(0, image.rows() - 1)
        };
    }

    private static Point[] boardAt(int left, int top) {
        return new Point[]{
                new Point(left, top),
                new Point(left + 40, top),
                new Point(left + 40, top + 40),
                new Point(left, top + 40)
        };
    }
}
