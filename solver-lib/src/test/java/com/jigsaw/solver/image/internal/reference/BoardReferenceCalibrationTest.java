package com.jigsaw.solver.image.internal.reference;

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

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardReferenceCalibrationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void parallelLabMappingMatchesSequentialAcrossChunkBoundaries() {
        float[][] source = {{-10, 0, 0, 25, 100}, {-30, -1, 0, 1, 30}, {-20, 2, 2, 2, 20}};
        float[][] target = {{0, 12, 35, 70, 100}, {-50, -20, 0, 20, 50}, {-40, -10, 0, 10, 40}};
        BoardReferenceCalibration.ColorMapping mapping = new BoardReferenceCalibration.ColorMapping(
                new BoardReferenceCalibration.ChannelLookup[] {
                        BoardReferenceCalibration.ChannelLookup.of(source[0], target[0]),
                        BoardReferenceCalibration.ChannelLookup.of(source[1], target[1]),
                        BoardReferenceCalibration.ChannelLookup.of(source[2], target[2])});
        Random random = new Random(17);
        for (int pixels : new int[] {1, 8192, 8193, 32785}) {
            float[] original = new float[pixels * 3];
            float[] correction = new float[pixels];
            for (int pixel = 0; pixel < pixels; pixel++) {
                correction[pixel] = random.nextFloat() * 40 - 20;
                for (int channel = 0; channel < 3; channel++) {
                    original[pixel * 3 + channel] = pixel % 3 == 0
                            ? source[channel][pixel % 5] : random.nextFloat() * 240 - 120;
                }
            }
            float[] expected = original.clone();
            for (int offset = 0; offset < expected.length; offset++) {
                expected[offset] = mapping.map(offset % 3, expected[offset])
                        + (offset % 3 == 0 ? correction[offset / 3] : 0);
            }
            for (int repetition = 0; repetition < 3; repetition++) {
                float[] actual = original.clone();
                BoardReferenceCalibration.applyLabMapping(actual, correction, mapping);
                assertArrayEquals(expected, actual);
            }
        }
    }

    @Test
    void correctsColorDifferencesWithoutChangingForegroundMask() {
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
                assertTrue(Core.norm(board, result.correctedReference(), Core.NORM_L1)
                        < Core.norm(board, reference, Core.NORM_L1) * 0.5);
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
    void removesLocalDistortionAndUnevenLightingWithoutBlackBorders() {
        Mat reference = new Mat(300, 400, CvType.CV_8UC3, new Scalar(90, 100, 110));
        Random random = new Random(7);
        for (int index = 0; index < 500; index++) {
            Imgproc.circle(reference, new Point(random.nextInt(400), random.nextInt(300)), 3 + random.nextInt(9),
                    new Scalar(30 + random.nextInt(200), 30 + random.nextInt(200), 30 + random.nextInt(200)),
                    Imgproc.FILLED);
        }
        float[] map = new float[400 * 300 * 2];
        float[] shade = new float[400 * 300 * 3];
        for (int y = 0; y < 300; y++) {
            for (int x = 0; x < 400; x++) {
                int pixel = y * 400 + x;
                map[pixel * 2] = (float) (x + 4 * Math.sin(Math.PI * y / 150));
                map[pixel * 2 + 1] = (float) (y + 4 * Math.sin(Math.PI * x / 200));
                Arrays.fill(shade, pixel * 3, pixel * 3 + 3, 0.7f + 0.6f * x / 399);
            }
        }
        Mat distortion = new Mat(300, 400, CvType.CV_32FC2);
        distortion.put(0, 0, map);
        Mat lighting = new Mat(300, 400, CvType.CV_32FC3);
        lighting.put(0, 0, shade);
        Mat board = new Mat();
        Imgproc.remap(reference, board, distortion, new Mat(), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT);
        Core.multiply(board, lighting, board, 1, CvType.CV_8UC3);
        Mat foreground = new Mat();
        Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);

        BoardReferenceCalibration.Result result = BoardReferenceCalibration.correct(board, foreground, reference);

        assertTrue(result.reliable(), result.note());
        double error = Core.norm(board, result.correctedReference(), Core.NORM_L1) / (400 * 300 * 3);
        double uncorrected = Core.norm(board, reference, Core.NORM_L1) / (400 * 300 * 3);
        assertTrue(error < uncorrected * 0.45, "Mean channel error " + error + " from " + uncorrected);
        // The homography may not cover the board edge; flow must not enlarge that uncovered area.
        Mat homographyOnly = ReferenceRegistration.registerReference(board, reference).alignedReference();
        assertTrue(blackPixels(result.correctedReference()) <= blackPixels(homographyOnly),
                blackPixels(result.correctedReference()) + " > " + blackPixels(homographyOnly));
    }

    @Test
    void channelLookupMatchesBinarySearchOverAllSamples() {
        float[] special = {Float.NEGATIVE_INFINITY, -Float.MAX_VALUE, -1, -Float.MIN_VALUE, -0.0f, 0.0f,
                Float.MIN_VALUE, 1, Float.MAX_VALUE, Float.POSITIVE_INFINITY, Float.NaN};
        Random random = new Random(11);
        for (int round = 0; round < 2000; round++) {
            float[] source = new float[1 + random.nextInt(300)];
            float[] target = new float[source.length];
            float[] palette = new float[1 + random.nextInt(40)];
            for (int index = 0; index < palette.length; index++) {
                palette[index] = round % 4 == 0 && random.nextBoolean()
                        ? special[random.nextInt(special.length)]
                        // Clustered values put many distinct neighbors into one bucket.
                        : random.nextBoolean() ? 50 + random.nextInt(20) * Math.ulp(50f)
                        : random.nextFloat() * 355 - 128;
            }
            for (int index = 0; index < source.length; index++) {
                source[index] = palette[random.nextInt(palette.length)];
                target[index] = random.nextFloat() * 100;
            }
            Arrays.sort(source);
            Arrays.sort(target);
            BoardReferenceCalibration.ChannelLookup lookup =
                    BoardReferenceCalibration.ChannelLookup.of(source, target);

            for (float value : special) {
                assertSameMapping(source, target, lookup, value);
            }
            for (float value : palette) {
                assertSameMapping(source, target, lookup, value);
                assertSameMapping(source, target, lookup, Math.nextUp(value));
                assertSameMapping(source, target, lookup, Math.nextDown(value));
            }
            for (int query = 0; query < 100; query++) {
                assertSameMapping(source, target, lookup, random.nextFloat() * 600 - 300);
            }
        }
    }

    private static void assertSameMapping(
            float[] source, float[] target, BoardReferenceCalibration.ChannelLookup lookup, float value) {
        int below = 0;
        int notAbove = 0;
        for (float sample : source) {
            below += sample < value ? 1 : 0;
            notAbove += sample <= value ? 1 : 0;
        }
        float expected = target[Math.min(source.length - 1, (below + notAbove) / 2)];
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(lookup.map(value)),
                () -> "value " + value + " in " + Arrays.toString(source));
    }

    private static int blackPixels(Mat image) {
        Mat black = new Mat();
        Core.inRange(image, new Scalar(0, 0, 0), new Scalar(3, 3, 3), black);
        return Core.countNonZero(black);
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
