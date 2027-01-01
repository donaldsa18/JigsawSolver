package com.jigsaw.solver.cli;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CutoutCleanupExperimentTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void writesIndependentCutoutsWithoutChangingTheInput(@TempDir Path directory) throws Exception {
        Path input = fixture(directory);
        byte[] before = Files.readAllBytes(input.resolve("runs/base/pieces/piece-0001.png"));
        Path output = directory.resolve("comparison");

        CutoutCleanupExperiment.run(input, output);

        assertArrayEquals(before, Files.readAllBytes(input.resolve("runs/base/pieces/piece-0001.png")));
        assertArrayEquals(before, Files.readAllBytes(output.resolve("before/piece-0001.png")));
        var report = new ObjectMapper().readTree(output.resolve("cleanup-report.json").toFile());
        assertEquals("experimental", report.required("status").asText());
        assertEquals(1, report.required("pieces").size());
        Mat baseline = Imgcodecs.imread(output.resolve("before/piece-0001.png").toString(),
                Imgcodecs.IMREAD_UNCHANGED);
        Mat after = Imgcodecs.imread(output.resolve("after/piece-0001.png").toString(),
                Imgcodecs.IMREAD_UNCHANGED);
        Mat originalAlpha = new Mat();
        Mat refinedAlpha = new Mat();
        Mat grew = new Mat();
        try {
            assertEquals(baseline.size(), after.size());
            Core.extractChannel(baseline, originalAlpha, 3);
            Core.extractChannel(after, refinedAlpha, 3);
            Core.compare(refinedAlpha, originalAlpha, grew, Core.CMP_GT);
            assertEquals(0, Core.countNonZero(grew));
            assertTrue(Core.sumElems(originalAlpha).val[0]
                    - Core.sumElems(refinedAlpha).val[0] <= Core.sumElems(originalAlpha).val[0] * 0.015);
        } finally {
            grew.release();
            refinedAlpha.release();
            originalAlpha.release();
            after.release();
            baseline.release();
        }
        assertThrows(java.io.IOException.class, () -> CutoutCleanupExperiment.run(input, output));
        assertThrows(java.io.IOException.class,
                () -> CutoutCleanupExperiment.run(input, input.resolve("nested-comparison")));
    }

    @Test
    void rejectsMissingCoordinateMetadataInsteadOfInventingGeometry(@TempDir Path directory) throws Exception {
        Path input = fixture(directory);
        var mapper = new ObjectMapper();
        var report = (com.fasterxml.jackson.databind.node.ObjectNode) mapper
                .readTree(input.resolve("annotations.json").toFile());
        report.remove("coordinateMetadata");
        mapper.writeValue(input.resolve("annotations.json").toFile(), report);
        assertThrows(java.io.IOException.class,
                () -> CutoutCleanupExperiment.run(input, directory.resolve("invalid")));
    }

    private static Path fixture(Path directory) throws Exception {
        Path input = directory.resolve("input");
        Files.createDirectories(input);
        Mat photo = new Mat(80, 80, CvType.CV_8UC3, new Scalar(205, 180, 150));
        Mat alpha = Mat.zeros(80, 80, CvType.CV_8UC1);
        Mat rgba = new Mat();
        List<Mat> channels = new java.util.ArrayList<>();
        try {
            Imgproc.rectangle(alpha, new org.opencv.core.Point(20, 20),
                    new org.opencv.core.Point(59, 59), new Scalar(255), Imgproc.FILLED);
            photo.setTo(new Scalar(35, 55, 205), alpha);
            OpenCvImages.writeImage(input.resolve("photo.png"), photo);
            Core.split(photo, channels);
            channels.add(alpha.clone());
            Core.merge(channels, rgba);
            OpenCvImages.writeImage(input.resolve("runs/base/pieces/piece-0001.png"), rgba);
        } finally {
            channels.forEach(Mat::release);
            rgba.release();
            alpha.release();
            photo.release();
        }
        String identity = """
                {"sourceWidth":80,"sourceHeight":80,"targetWidth":80,"targetHeight":80,
                 "matrix":[1,0,0,0,1,0,0,0,1]}
                """;
        Files.writeString(input.resolve("annotations.json"), """
                {"photo":"%s","artifactDirectory":"runs/base",
                 "coordinateMetadata":{"photoToWorkspace":%s},
                 "pieceCandidates":[{"id":"piece-0001","imageFile":"pieces/piece-0001.png",
                   "canonicalToWorkspace":%s}]}
                """.formatted(input.resolve("photo.png").toString().replace("\\", "\\\\"), identity, identity));
        return input;
    }
}
