package com.jigsaw.solver.image.internal.detection;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PieceImageExporterTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rejectsOversizedCutoutBeforeExport(@TempDir Path outputDirectory) {
        Mat workspace = new Mat(1401, 1601, CvType.CV_8UC3, new Scalar(0));
        MatOfPoint contour = new MatOfPoint(new Point(0, 0), new Point(1600, 0),
                new Point(1600, 1400), new Point(0, 1400));
        PuzzlePiece piece = new PuzzlePiece("oversized", new NormalizedBounds(0, 0, 1, 1), 4, 1);
        try (PieceCandidate candidate = new PieceCandidate(piece, contour, Imgproc.boundingRect(contour))) {
            IOException error = assertThrows(IOException.class,
                    () -> PieceImageExporter.write(workspace, candidate, piece.id(), outputDirectory));
            assertTrue(error.getMessage().contains("oversized"));
            assertTrue(error.getMessage().contains("1601x1401"));
            assertTrue(error.getMessage().contains("review"));
            assertTrue(Files.notExists(outputDirectory.resolve("oversized.png")));
        } finally {
            workspace.release();
        }
    }

    @Test
    void rejectsOversizedWorkspaceMaskBeforeSupersampling() {
        Mat workspace = new Mat(1401, 1601, CvType.CV_8UC3, new Scalar(0));
        MatOfPoint contour = new MatOfPoint(new Point(0, 0), new Point(1600, 0),
                new Point(1600, 1400), new Point(0, 1400));
        PuzzlePiece piece = new PuzzlePiece("workspace-large", new NormalizedBounds(0, 0, 1, 1), 4, 1);
        try (PieceCandidate candidate = new PieceCandidate(piece, contour, Imgproc.boundingRect(contour))) {
            IOException error = assertThrows(IOException.class, () -> {
                Mat mask = PieceImageExporter.tracePiecesMask(workspace, List.of(candidate));
                mask.release();
            });
            assertTrue(error.getMessage().contains("workspace-large"));
            assertTrue(error.getMessage().contains("workspace mask"));
            assertTrue(error.getMessage().contains("1601x1401"));
        } finally {
            workspace.release();
        }
    }

    @Test
    void checksRotatedCutoutSizeAndAllowsOrdinaryTouchingGroups() throws Exception {
        MatOfPoint diagonal = new MatOfPoint(new Point(0, 10), new Point(10, 0),
                new Point(1200, 1190), new Point(1190, 1200));
        MatOfPoint touching = new MatOfPoint(new Point(0, 0), new Point(799, 0),
                new Point(799, 399), new Point(0, 399));
        MatOfPoint atLimit = new MatOfPoint(new Point(0, 0), new Point(1999, 0),
                new Point(1999, 999), new Point(0, 999));
        try {
            IOException error = assertThrows(IOException.class,
                    () -> PieceImageExporter.validateCutoutSize(diagonal, Imgproc.boundingRect(diagonal), "diagonal"));
            assertTrue(error.getMessage().contains("diagonal"));
            PieceImageExporter.validateCutoutSize(touching, Imgproc.boundingRect(touching), "touching");
            PieceImageExporter.validateCutoutSize(atLimit, Imgproc.boundingRect(atLimit), "at-limit");
        } finally {
            diagonal.release();
            touching.release();
            atLimit.release();
        }
    }

    @Test
    void rejectsExtremeDimensionsWithoutIntegerOverflow() {
        MatOfPoint contour = new MatOfPoint(new Point(0, 0), new Point(1, 0),
                new Point(1, 1), new Point(0, 1));
        try {
            IOException error = assertThrows(IOException.class,
                    () -> PieceImageExporter.validateCutoutSize(
                            contour, new Rect(0, 0, 100_000, 100_000), "extreme"));
            assertTrue(error.getMessage().contains("100000x100000"));
        } finally {
            contour.release();
        }
    }

    @Test
    void exportsSmoothedTransparentPiecesInCanonicalOrientation(@TempDir Path outputDirectory)
            throws Exception {
        Mat workspace = new Mat(64, 64, CvType.CV_8UC3, new Scalar(20, 30, 40));
        MatOfPoint contour = new MatOfPoint(
                new Point(32, 10), new Point(36, 12), new Point(36, 18),
                new Point(40, 18), new Point(40, 26), new Point(36, 26),
                new Point(36, 43), new Point(32, 48), new Point(28, 43),
                new Point(28, 26), new Point(24, 26), new Point(24, 18),
                new Point(28, 18), new Point(28, 12));
        Rect bounds = Imgproc.boundingRect(contour);
        PuzzlePiece piece = new PuzzlePiece(
                "piece-0001",
                new NormalizedBounds(
                        (double) bounds.x / workspace.cols(),
                        (double) bounds.y / workspace.rows(),
                        (double) bounds.width / workspace.cols(),
                        (double) bounds.height / workspace.rows()),
                contour.toArray().length,
                0.8);
        PieceCandidate candidate = new PieceCandidate(piece, contour, bounds);
        Mat tracedMask = null;
        Mat cutout = null;
        try {
            Imgproc.fillPoly(workspace, List.of(contour), new Scalar(220, 180, 80));
            tracedMask = PieceImageExporter.tracePiecesMask(workspace, List.of(candidate));
            PieceImageExporter.Metadata metadata = PieceImageExporter.write(workspace, candidate, piece.id(),
                    outputDirectory.resolve("pieces"));
            cutout = Imgcodecs.imread(outputDirectory.resolve(metadata.imageFile()).toString(),
                    Imgcodecs.IMREAD_UNCHANGED);

            assertTrue(metadata.canonicalRotationDegrees() < -45 || metadata.canonicalRotationDegrees() > 45);
            assertTrue(metadata.canonicalToSource().matrix().get(1) != 0);
            assertTrue(metadata.canonicalToSource().matrix().get(3) != 0);
            assertEquals(1, metadata.canonicalToSource().similarityScale(), 0.02);
            assertTrue(cutout.cols() > cutout.rows());
            assertEquals(4, cutout.channels());
            assertEquals(0, (int) cutout.get(0, 0)[3]);
            assertEquals(255, (int) cutout.get(cutout.rows() / 2, cutout.cols() / 2)[3]);
            assertHasAntialiasedEdge(cutout);
            assertHasAntialiasedEdge(tracedMask);
        } finally {
            if (cutout != null) {
                cutout.release();
            }
            if (tracedMask != null) {
                tracedMask.release();
            }
            candidate.close();
            workspace.release();
        }
    }

    private static void assertHasAntialiasedEdge(Mat image) {
        int channel = image.channels() == 4 ? 3 : 0;
        boolean partialAlpha = false;
        for (int row = 0; row < image.rows() && !partialAlpha; row++) {
            for (int column = 0; column < image.cols(); column++) {
                int value = (int) image.get(row, column)[channel];
                if (value > 0 && value < 255) {
                    partialAlpha = true;
                    break;
                }
            }
        }
        assertTrue(partialAlpha, "Expected smooth, partially transparent edge pixels");
    }

    @Test
    void fourChannelMergePreservesPixelsAndLeavesAlphaUnchanged() {
        Mat crop = new Mat(32, 32, CvType.CV_8UC3);
        Mat alpha = new Mat(32, 32, CvType.CV_8UC1, new Scalar(17));
        Mat piece = new Mat();
        Mat baseline = new Mat();
        byte[] alphaBefore = new byte[32 * 32];
        alpha.get(0, 0, alphaBefore);
        try {
            for (int y = 0; y < crop.rows(); y++) {
                for (int x = 0; x < crop.cols(); x++) {
                    crop.put(y, x, x * 3.0, y * 2.0, (x + y) % 256);
                }
            }
            alpha.get(0, 0, alphaBefore);
            PieceImageExporter.mergeChannels(crop, alpha, piece);
            java.util.List<Mat> channels = new java.util.ArrayList<>();
            Core.split(crop, channels);
            channels.add(alpha.clone());
            try {
                Core.merge(channels, baseline);
            } finally {
                channels.forEach(Mat::release);
            }
            byte[] alphaAfter = new byte[32 * 32];
            alpha.get(0, 0, alphaAfter);
            assertArrayEquals(alphaBefore, alphaAfter);
            assertEquals(4, piece.channels());
            byte[] pieceBytes = new byte[32 * 32 * 4];
            byte[] baselineBytes = new byte[32 * 32 * 4];
            piece.get(0, 0, pieceBytes);
            baseline.get(0, 0, baselineBytes);
            assertArrayEquals(baselineBytes, pieceBytes);
            for (int y = 0; y < piece.rows(); y++) {
                for (int x = 0; x < piece.cols(); x++) {
                    double[] pixel = piece.get(y, x);
                    assertEquals(x * 3.0, pixel[0], 0);
                    assertEquals(y * 2.0, pixel[1], 0);
                    assertEquals((x + y) % 256, pixel[2], 0);
                    assertEquals(17, pixel[3], 0);
                }
            }
        } finally {
            crop.release();
            alpha.release();
            piece.release();
            baseline.release();
        }
    }

    @Test
    void supersamplingKeepsSourcePixelCenters() throws IOException {
        Mat workspace = Mat.zeros(64, 64, CvType.CV_8UC3);
        MatOfPoint contour = new MatOfPoint(new Point(20, 20), new Point(40, 20),
                new Point(40, 40), new Point(20, 40));
        PuzzlePiece piece = new PuzzlePiece("small", new NormalizedBounds(20.0 / 64, 20.0 / 64,
                21.0 / 64, 21.0 / 64), 4, 1);
        try (PieceCandidate candidate = new PieceCandidate(piece, contour, Imgproc.boundingRect(contour))) {
            Mat mask = PieceImageExporter.tracePiecesMask(workspace, List.of(candidate));
            try {
                Imgproc.threshold(mask, mask, 127, 255, Imgproc.THRESH_BINARY);
                var moments = Imgproc.moments(mask, true);
                assertEquals(30, moments.get_m10() / moments.get_m00(), 0.1);
                assertEquals(30, moments.get_m01() / moments.get_m00(), 0.1);
                assertTrue(Core.countNonZero(mask) >= 0.99 * 21 * 21, "Only antialiased corners may lose coverage");
            } finally {
                mask.release();
            }
        } finally {
            workspace.release();
        }
    }
}
