package com.jigsaw.solver.image.internal.reference;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardReferenceCalibrationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rejectsSpatiallyConcentratedOverlapEvenWhenColorMatches() {
        Mat board = new Mat(240, 320, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat foreground = new Mat();
        Mat alpha = Mat.zeros(board.size(), CvType.CV_8U);
        Mat area = alpha.submat(new Rect(0, 0, 80, 60));
        try {
            area.setTo(new Scalar(255));
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(alpha, foreground, 3);
            BoardReferenceCalibration.Result result = BoardReferenceCalibration.correct(board, foreground, board);
            assertFalse(result.reliable());
            assertTrue(result.note().contains("spatially"));
            assertTrue(((Number) result.metrics().get("preFlowOccupiedGridCells")).intValue() < 8);
        } finally {
            area.release();
            alpha.release();
            foreground.release();
            board.release();
        }
    }

    @Test
    void retainsAcceptedRegistrationTransformsInFullResolutionPixels() {
        Mat reference = new Mat(320, 400, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat board = new Mat();
        Mat translation = Mat.zeros(2, 3, CvType.CV_64F);
        Random random = new Random(87);
        try {
            for (int index = 0; index < 500; index++) {
                Imgproc.circle(reference, new Point(random.nextInt(400), random.nextInt(320)),
                        2 + random.nextInt(5),
                        new Scalar(random.nextInt(256), random.nextInt(256), random.nextInt(256)), -1);
            }
            translation.put(0, 0, 1, 0, 9);
            translation.put(1, 0, 0, 1, 7);
            Imgproc.warpAffine(reference, board, translation, reference.size());
            var registration = ReferenceRegistration.registerReference(board, reference);
            try {
                assertTrue(registration.colorAvailable(), registration.note());
                var forward = (List<?>) registration.metrics().get("boardToReferenceHomography");
                var inverse = (List<?>) registration.metrics().get("referenceToBoardHomography");
                assertEquals(9, forward.size());
                assertEquals(9, inverse.size());
                double[] h = forward.stream().mapToDouble(value -> ((Number) value).doubleValue()).toArray();
                double denominator = h[6] * 100 + h[7] * 100 + h[8];
                assertEquals(91, (h[0] * 100 + h[1] * 100 + h[2]) / denominator, 2);
                assertEquals(93, (h[3] * 100 + h[4] * 100 + h[5]) / denominator, 2);
                assertEquals("full-resolution pixels", registration.metrics().get("coordinateUnits"));
            } finally {
                registration.alignedReference().release();
            }
        } finally {
            translation.release();
            board.release();
            reference.release();
        }
    }

    @Test
    void registersArtworkWhenThePrintedReferenceIsMuchSmallerThanTheBoard() {
        Mat reference = new Mat(160, 200, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat board = new Mat();
        Random random = new Random(91);
        try {
            for (int index = 0; index < 200; index++) {
                Imgproc.circle(reference, new Point(random.nextInt(200), random.nextInt(160)),
                        2 + random.nextInt(4),
                        new Scalar(random.nextInt(256), random.nextInt(256), random.nextInt(256)), -1);
            }
            Imgproc.resize(reference, board, new Size(1600, 1280), 0, 0, Imgproc.INTER_CUBIC);
            var registration = ReferenceRegistration.registerReference(board, reference);
            try {
                assertTrue(registration.colorAvailable(), registration.note());
                var forward = (List<?>) registration.metrics().get("boardToReferenceHomography");
                double[] h = forward.stream().mapToDouble(value -> ((Number) value).doubleValue()).toArray();
                for (Point point : List.of(new Point(200, 200), new Point(800, 640), new Point(1400, 1100))) {
                    double denominator = h[6] * point.x + h[7] * point.y + h[8];
                    assertEquals(point.x / 8, (h[0] * point.x + h[1] * point.y + h[2]) / denominator, 2);
                    assertEquals(point.y / 8, (h[3] * point.x + h[4] * point.y + h[5]) / denominator, 2);
                }
            } finally {
                registration.alignedReference().release();
            }
        } finally {
            board.release();
            reference.release();
        }
    }

    @Test
    void rejectsUnsafeFlowDisplacementAndFolds() {
        Mat flow = Mat.zeros(80, 100, CvType.CV_32FC2);
        Map<String, Object> metrics = new LinkedHashMap<>();
        try {
            assertTrue(ReferenceFlowAligner.safeFlow(flow, metrics));
            flow.setTo(new Scalar(9, 0));
            assertFalse(ReferenceFlowAligner.safeFlow(flow, metrics));
            flow.setTo(new Scalar(0, 0));
            float[] row = new float[200];
            for (int x = 50; x < 100; x++)
                row[x * 2] = -2;
            for (int y = 0; y < 80; y++)
                flow.put(y, 0, row);
            assertFalse(ReferenceFlowAligner.safeFlow(flow, metrics));
            assertTrue(((Number) metrics.get("minimumJacobian")).doubleValue() < 0);
            for (int y = 0; y < 80; y++) {
                for (int x = 0; x < 100; x++) {
                    row[x * 2] = x;
                    row[x * 2 + 1] = y;
                }
                flow.put(y, 0, row);
            }
            assertTrue(ReferenceFlowAligner.safeMap(flow, metrics));
            flow.put(40, 50, new float[]{48, 40});
            assertFalse(ReferenceFlowAligner.safeMap(flow, metrics));
        } finally {
            flow.release();
        }
    }

    @Test
    void retainsValidatedHomographyWhenLocalFlowIsUnsafe() {
        Mat reference = new Mat(300, 400, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Mat board = null;
        Mat foreground = new Mat();
        Random random = new Random(53);
        try {
            for (int index = 0; index < 500; index++) {
                Imgproc.circle(reference, new Point(random.nextInt(400), random.nextInt(300)),
                        3 + random.nextInt(7),
                        new Scalar(random.nextInt(256), random.nextInt(256), random.nextInt(256)), -1);
            }
            board = reference.clone();
            Imgproc.rectangle(board, new Rect(100, 90, 160, 120), new Scalar(180, 160, 130), Imgproc.FILLED);
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
            var result = BoardReferenceCalibration.correct(board, foreground, reference);
            try {
                assertTrue(result.reliable(), result.note());
                assertEquals(false, result.metrics().get("flowApplied"));
                assertTrue(((Number) result.metrics().get("heldOutPreFlowMedianLabError")).doubleValue() <= 40);
                double error = ((Number) result.metrics().get("heldOutMedianLabError")).doubleValue();
                double score = ((Number) result.metrics().get("heldOutClosenessScore")).doubleValue();
                assertEquals(100.0 / (1.0 + error / 10.0), score, 1e-9);
                assertNotNull(result.correctedReference());
                assertTrue(result.note().contains("homography"), result.note());
            } finally {
                if (result.correctedReference() != null) {
                    result.correctedReference().release();
                }
            }
        } finally {
            foreground.release();
            if (board != null) {
                board.release();
            }
            reference.release();
        }
    }

    @Test
    void geometryChecksRejectConcentratedFeaturesAndHomographyPoles() {
        List<Point> points = List.of(new Point(10, 10), new Point(45, 10), new Point(90, 10),
                new Point(10, 40), new Point(90, 40), new Point(10, 70), new Point(45, 70), new Point(90, 70));
        Mat mask = new Mat(8, 1, CvType.CV_8U, new Scalar(1));
        Mat homography = Mat.eye(3, 3, CvType.CV_64F);
        Map<String, Object> metrics = new LinkedHashMap<>();
        try {
            assertNull(ReferenceRegistration.geometryFailure(points, points, mask, homography,
                    new Size(100, 80), new Size(100, 80), 1, metrics));
            assertTrue(ReferenceRegistration.geometryFailure(points, points, mask, homography,
                    new Size(1000, 800), new Size(100, 80), 1, metrics).contains("coverage"));
            homography.put(2, 0, -0.02);
            assertTrue(ReferenceRegistration.geometryFailure(points, points, mask, homography,
                    new Size(100, 80), new Size(100, 80), 1, metrics).contains("reprojection"));
            List<Point> projected = points.stream().map(p -> new Point(
                    p.x / (1 - 0.02 * p.x), p.y / (1 - 0.02 * p.x))).toList();
            assertTrue(ReferenceRegistration.geometryFailure(points, projected, mask, homography,
                    new Size(100, 80), new Size(100, 80), 1, metrics).contains("infinity"));
        } finally {
            mask.release();
            homography.release();
        }
    }
    @Test
    void rejectsHeldOutArtworkMismatchBeforeFlowCanExplainItAway() {
        Mat reference = new Mat(320, 400, CvType.CV_8UC3, new Scalar(20, 20, 210));
        Random random = new Random(87);
        for (int i = 0; i < 500; i++) {
            Imgproc.circle(reference, new Point(random.nextInt(400), random.nextInt(320)), 2 + random.nextInt(5),
                    new Scalar(20 + random.nextInt(50), 20 + random.nextInt(50), 150 + random.nextInt(100)), -1);
        }
        Mat board = reference.clone();
        Mat foreground = new Mat();
        try {
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    if ((x + 2 * y) % 4 == 0) {
                        Mat tile = board.submat(new Rect(x * 50, y * 40, 50, 40));
                        tile.setTo(new Scalar(20, 240, 20));
                        tile.release();
                    }
                }
            }
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
            BoardReferenceCalibration.Result result = BoardReferenceCalibration.correct(board, foreground, reference);
            try {
                assertFalse(result.reliable(), result.note());
                assertTrue(result.note().contains("held-out pre-flow"), result.note());
                assertTrue(((Number) result.metrics().get("heldOutPreFlowMedianLabError")).doubleValue() > 40);
            } finally {
                if (result.correctedReference() != null)
                    result.correctedReference().release();
            }
        } finally {
            foreground.release();
            board.release();
            reference.release();
        }
    }

    @Test
    void parallelLabMappingMatchesSequentialAcrossChunkBoundaries() {
        float[][] source = {{-10, 0, 0, 25, 100}, {-30, -1, 0, 1, 30}, {-20, 2, 2, 2, 20}};
        float[][] target = {{0, 12, 35, 70, 100}, {-50, -20, 0, 20, 50}, {-40, -10, 0, 10, 40}};
        BoardReferenceCalibration.ColorMapping mapping = new BoardReferenceCalibration.ColorMapping(
                new BoardReferenceCalibration.ChannelLookup[]{
                        BoardReferenceCalibration.ChannelLookup.of(source[0], target[0]),
                        BoardReferenceCalibration.ChannelLookup.of(source[1], target[1]),
                        BoardReferenceCalibration.ChannelLookup.of(source[2], target[2])});
        Random random = new Random(17);
        for (int pixels : new int[]{1, 8192, 8193, 32785}) {
            float[] original = new float[pixels * 3];
            float[] correction = new float[pixels];
            for (int pixel = 0; pixel < pixels; pixel++) {
                correction[pixel] = random.nextFloat() * 40 - 20;
                for (int channel = 0; channel < 3; channel++) {
                    original[pixel * 3 + channel] = pixel % 3 == 0
                            ? source[channel][pixel % 5]
                            : random.nextFloat() * 240 - 120;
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
                    new double[]{0.92, 1.07, 0.95},
                    new double[]{14, -10, 8});
            Imgproc.rectangle(board, new org.opencv.core.Rect(0, 0, 30, 30),
                    new Scalar(240, 10, 240), Imgproc.FILLED);
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
            Core.extractChannel(foreground, alpha, 3);
            missingArea = alpha.submat(new Rect(115, 90, 100, 100));
            missingArea.setTo(new Scalar(0));
            Core.insertChannel(alpha, foreground, 3);

            BoardReferenceCalibration.Result result = BoardReferenceCalibration.correct(board, foreground, reference);
            try {
                assertTrue(result.reliable(), result.note());
                assertNotNull(result.correctedReference());
                assertTrue(((Number) result.metrics().get("heldOutPreFlowMedianLabError")).doubleValue() <= 40);
                Map<?, ?> registration = (Map<?, ?>) result.metrics().get("registration");
                assertTrue(((Number) registration.get("heldOutReprojectionMatches")).intValue() >= 3);
                assertTrue(result.correctedReference().cols() == board.cols());
                assertTrue(result.correctedReference().rows() == board.rows());
                assertTrue(Core.norm(board, result.correctedReference(),
                        Core.NORM_L1) < Core.norm(board, reference, Core.NORM_L1) * 0.5);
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
                        : random.nextBoolean()
                                ? 50 + random.nextInt(20) * Math.ulp(50f)
                                : random.nextFloat() * 355 - 128;
            }
            for (int index = 0; index < source.length; index++) {
                source[index] = palette[random.nextInt(palette.length)];
                target[index] = random.nextFloat() * 100;
            }
            Arrays.sort(source);
            Arrays.sort(target);
            BoardReferenceCalibration.ChannelLookup lookup = BoardReferenceCalibration.ChannelLookup.of(source, target);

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
