package com.jigsaw.solver.image.internal.detection;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.opencv.ml.RTrees;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RefinedForestDetectorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void packagedCheckpointHasOriginalBytes() throws Exception {
        try (InputStream resource = RefinedForestDetectorTest.class.getResourceAsStream(PackagedForestModel.RESOURCE)) {
            assertTrue(resource != null);
            byte[] bytes = resource.readAllBytes();
            assertEquals(2_009_088, bytes.length);
            assertEquals("24b286f3566cdf414616a029d68eec5d850c59662380161ecb7fdd29bb26ed16",
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        }
    }

    @Test
    void loadsVerifiedClasspathModelAndCleansUp(@TempDir Path directory) throws Exception {
        RTrees trees = PackagedForestModel.load(directory, PackagedForestModel.RESOURCE);
        try {
            assertTrue(trees.isTrained());
            assertTrue(trees.isClassifier());
            assertEquals(6, trees.getVarCount());
        } finally {
            trees.clear();
        }
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    void reportsMissingOrCorruptResourcesAndRemovesStagingFiles(@TempDir Path directory) throws Exception {
        assertThrows(IOException.class, () -> PackagedForestModel.load(directory, "/missing-model.xml"));
        assertThrows(IOException.class, () -> PackagedForestModel.load(directory, "/META-INF/NOTICE-wood-table.txt"));
        try (Stream<Path> files = Files.list(directory)) {
            assertEquals(0, files.count());
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void activatesDetectorWithoutAnExternalModelAndHonorsExclusions(@TempDir Path directory) throws Exception {
        String oldHome = System.getProperty("user.home");
        String oldModel = System.getProperty("jigsaw.annotation.rtreesModel");
        System.setProperty("user.home", directory.toString());
        System.setProperty("jigsaw.annotation.rtreesModel", "not-a-model");
        Mat photo = new Mat(240, 320, CvType.CV_8UC3, new Scalar(103, 142, 188));
        Imgproc.rectangle(photo, new Point(35, 40), new Point(70, 75), new Scalar(235, 235, 235), -1);
        Imgproc.rectangle(photo, new Point(220, 40), new Point(255, 75), new Scalar(235, 235, 235), -1);
        Mat original = photo.clone();
        List<MatOfPoint> outlines = List.of();
        List<MatOfPoint> unrefined = List.of();
        try {
            outlines = RefinedForestDetector.detectRefined(photo, null, rectangle(190, 20, 280, 100), null);
            unrefined = RefinedForestDetector.detectUnrefined(photo, null, rectangle(190, 20, 280, 100), null);
            assertFalse(outlines.isEmpty());
            assertEquals(outlines.size(), unrefined.size());
            assertTrue(
                    outlines.stream().anyMatch(outline -> Imgproc.boundingRect(outline).contains(new Point(52, 57))));
            assertTrue(
                    outlines.stream().noneMatch(outline -> Imgproc.boundingRect(outline).contains(new Point(237, 57))));
            assertEquals(0, Core.norm(photo, original, Core.NORM_INF));
            assertTrue(Files.isDirectory(directory.resolve(".jigsaw-solver").resolve("model-cache")));
        } finally {
            outlines.forEach(MatOfPoint::release);
            unrefined.forEach(MatOfPoint::release);
            photo.release();
            original.release();
            restore("user.home", oldHome);
            restore("jigsaw.annotation.rtreesModel", oldModel);
        }
    }

    @Test
    void surfacesOpenCvInferenceFailure() {
        Mat image = new Mat(32, 32, CvType.CV_8UC3, new Scalar(30, 50, 70));
        RTrees untrained = RTrees.create();
        try {
            for (boolean refined : new boolean[]{true, false}) {
                IOException error = assertThrows(IOException.class,
                        () -> RefinedForestDetector.infer(image, null, null, null, untrained, refined));
                assertTrue(error.getMessage().contains("inference failed"));
            }
        } finally {
            image.release();
            untrained.clear();
        }
    }

    @Test
    void reportsOnlyEligibleCandidatesBeyondTheLimit() throws Exception {
        Mat photo = new Mat(100, 100, CvType.CV_8UC3);
        MatOfPoint eligible = new MatOfPoint(rectangle(10, 10, 20, 20));
        MatOfPoint tooSmall = new MatOfPoint(rectangle(0, 0, 2, 2));
        List<MatOfPoint> result = new ArrayList<>();
        try {
            RefinedForestDetector.appendCandidates(Collections.nCopies(1500, eligible), photo, photo, result);
            assertEquals(1500, result.size());
            RefinedForestDetector.appendCandidates(List.of(tooSmall), photo, photo, result);
            assertEquals(1500, result.size());
            assertThrows(RefinedForestDetector.CandidateLimitExceededException.class,
                    () -> RefinedForestDetector.appendCandidates(List.of(eligible), photo, photo, result));
            assertEquals(1500, result.size());
        } finally {
            result.forEach(MatOfPoint::release);
            eligible.release();
            tooSmall.release();
            photo.release();
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void reportsStorageFailureAndInvalidArgumentsInBothModes(@TempDir Path directory) throws Exception {
        String oldHome = System.getProperty("user.home");
        Path homeFile = Files.createFile(directory.resolve("not-a-directory"));
        Mat photo = new Mat(32, 32, CvType.CV_8UC3, new Scalar(30, 50, 70));
        try {
            System.setProperty("user.home", homeFile.toString());
            assertThrows(IOException.class, () -> RefinedForestDetector.detectRefined(photo, null, null, null));
            assertThrows(IOException.class, () -> RefinedForestDetector.detectUnrefined(photo, null, null, null));
            Point[] invalid = {new Point(0, 0), new Point(1, 1)};
            assertThrows(IllegalArgumentException.class,
                    () -> RefinedForestDetector.detectRefined(photo, invalid, null, null));
            assertThrows(IllegalArgumentException.class,
                    () -> RefinedForestDetector.detectUnrefined(photo, invalid, null, null));
        } finally {
            photo.release();
            restore("user.home", oldHome);
        }
    }

    private static Point[] rectangle(int x1, int y1, int x2, int y2) {
        return new Point[]{new Point(x1, y1), new Point(x2, y1),
                new Point(x2, y2), new Point(x1, y2)};
    }

    private static void restore(String key, String value) {
        if (value == null) {
            System.clearProperty(key);
        } else {
            System.setProperty(key, value);
        }
    }
}
