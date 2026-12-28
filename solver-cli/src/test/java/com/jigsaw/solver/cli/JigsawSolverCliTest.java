package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class JigsawSolverCliTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rejectsMissingAndUnknownCommands() throws Exception {
        assertEquals(2, JigsawSolverCli.run(new String[0]));
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {"unknown"}));
        assertTrue(exception.getMessage().contains("Unknown command"));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"analyze"}));
    }

    @Test
    void analyzeWritesReportAndPreviewForAnImageWithNoLoosePieces(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path referencePath = directory.resolve("reference.png");
        Path outputDirectory = directory.resolve("output");
        writeSolidImage(photoPath, 200, 160, new Scalar(0, 0, 0));
        writeSolidImage(referencePath, 100, 80, new Scalar(50, 100, 150));

        assertEquals(0, JigsawSolverCli.run(new String[] {
                "analyze", photoPath.toString(), referencePath.toString(), outputDirectory.toString()
        }));

        JsonNode report = JSON.readTree(outputDirectory.resolve("matches.json").toFile());
        assertEquals(0, report.get("detectedPieces").size());
        assertEquals(0, report.get("suggestions").size());
        assertTrue(java.nio.file.Files.isRegularFile(outputDirectory.resolve("guidance-preview.jpg")));
    }

    @Test
    void extractReferenceWritesAnEmptyCandidateReportForAFlatImage(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("output");
        writeSolidImage(photoPath, 180, 120, new Scalar(100, 100, 100));

        assertEquals(0, JigsawSolverCli.run(new String[] {
                "extract-reference", photoPath.toString(), outputDirectory.toString()
        }));

        JsonNode report = JSON.readTree(outputDirectory.resolve("reference-candidates.json").toFile());
        assertEquals(0, report.get("candidates").size());
        assertTrue(java.nio.file.Files.isRegularFile(outputDirectory.resolve("reference-candidates.jpg")));
    }

    @Test
    void evaluateLabelsWritesMetricsAndRejectsOutputCollisions(@TempDir Path directory) throws Exception {
        DatasetAnnotationTool.PixelBounds bounds = new DatasetAnnotationTool.PixelBounds(1, 1, 20, 20);
        List<DatasetAnnotationTool.PixelPoint> polygon = List.of(
                new DatasetAnnotationTool.PixelPoint(1, 1),
                new DatasetAnnotationTool.PixelPoint(20, 1),
                new DatasetAnnotationTool.PixelPoint(20, 20),
                new DatasetAnnotationTool.PixelPoint(1, 20));
        DatasetAnnotationTool.PieceCandidateAnnotation candidate =
                new DatasetAnnotationTool.PieceCandidateAnnotation(
                        "piece-0001", bounds, polygon, bounds, polygon, 0.9, 4);
        Path annotationDirectory = directory.resolve("annotations");
        java.nio.file.Files.createDirectories(annotationDirectory);
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(),
                new DatasetAnnotationTool.Annotations(
                        "photo.jpg", 100, 100, polygon, polygon, bounds, polygon,
                        new DatasetAnnotationTool.EstimatedPieceSize(20, 20), List.of(candidate)));
        Path imagePath = annotationDirectory.resolve("loose-pieces-rectified.jpg")
                .toAbsolutePath().normalize();
        GroundTruthAnnotationTool.Review review = new GroundTruthAnnotationTool.Review(
                imagePath.toString(),
                100,
                100,
                List.of(new GroundTruthAnnotationTool.Outline(
                        candidate.id(),
                        GroundTruthAnnotationTool.Source.OPENCV,
                        GroundTruthAnnotationTool.Status.CONFIRMED,
                        polygon.stream().map(point -> new GroundTruthAnnotationTool.PixelPoint(
                                point.x(), point.y())).toList())));
        Path reviewPath = annotationDirectory.resolve("ground-truth.json");
        JSON.writeValue(reviewPath.toFile(), review);

        assertEquals(0, JigsawSolverCli.run(new String[] {"evaluate-labels", annotationDirectory.toString()}));
        JsonNode metrics = JSON.readTree(annotationDirectory.resolve("ground-truth-metrics.json").toFile());
        assertEquals(1, metrics.get("truePositives").asInt());
        assertEquals(1.0, metrics.get("precision").asDouble());
        IOException exception = assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[] {
                "evaluate-labels", annotationDirectory.toString(), reviewPath.toString(),
                annotationDirectory.resolve("annotations.json").toString()
        }));
        assertTrue(exception.getMessage().contains("must not overwrite"));
    }

    @Test
    void manualAnalyzeExplainsDesktopRequirementInHeadlessMode(@TempDir Path directory) throws Exception {
        assumeTrue(GraphicsEnvironment.isHeadless());
        Path photoPath = directory.resolve("photo.png");
        writeSolidImage(photoPath, 120, 100, new Scalar(0, 0, 0));

        IOException exception = assertThrows(IOException.class, () ->
                JigsawSolverCli.run(new String[] {"analyze", photoPath.toString(), "manual"}));
        assertTrue(exception.getMessage().contains("desktop"));
    }

    private static void writeSolidImage(Path path, int width, int height, Scalar color) throws IOException {
        Mat image = new Mat(height, width, CvType.CV_8UC3, color);
        try {
            OpenCvImages.writeImage(path, image);
        } finally {
            image.release();
        }
    }
}
