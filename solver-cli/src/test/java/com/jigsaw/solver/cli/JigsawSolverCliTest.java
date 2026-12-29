package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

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
        assertEquals(0, JigsawSolverCli.run(new String[] {"help"}));
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {"unknown"}));
        assertTrue(exception.getMessage().contains("Unknown command"));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"analyze"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"annotate", "photo.png", "-unknown"}));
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
    void annotateSilentReusesSavedCoordinatesWithoutShowingSelectionWindows(@TempDir Path directory)
            throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        java.nio.file.Files.createDirectories(outputDirectory);
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(20, 70, 150));
        try {
            Imgproc.rectangle(photo, new org.opencv.core.Rect(40, 30, 121, 101),
                    new Scalar(220, 80, 30), Imgproc.FILLED);
            OpenCvImages.writeImage(photoPath, photo);
        } finally {
            photo.release();
        }
        List<DatasetAnnotationTool.PixelPoint> board = List.of(
                new DatasetAnnotationTool.PixelPoint(40, 30),
                new DatasetAnnotationTool.PixelPoint(160, 30),
                new DatasetAnnotationTool.PixelPoint(160, 130),
                new DatasetAnnotationTool.PixelPoint(40, 130));
        List<DatasetAnnotationTool.PixelPoint> looseRegion = List.of(
                new DatasetAnnotationTool.PixelPoint(10, 10),
                new DatasetAnnotationTool.PixelPoint(190, 10),
                new DatasetAnnotationTool.PixelPoint(190, 150),
                new DatasetAnnotationTool.PixelPoint(10, 150));
        List<DatasetAnnotationTool.PixelPoint> referenceCorners = List.of(
                new DatasetAnnotationTool.PixelPoint(60, 50),
                new DatasetAnnotationTool.PixelPoint(120, 50),
                new DatasetAnnotationTool.PixelPoint(120, 90),
                new DatasetAnnotationTool.PixelPoint(60, 90));
        JSON.writeValue(outputDirectory.resolve("annotations.json").toFile(),
                new DatasetAnnotationTool.Annotations(
                        photoPath.toAbsolutePath().toString(),
                        200,
                        160,
                        board,
                        looseRegion,
                        new DatasetAnnotationTool.PixelBounds(60, 50, 61, 41),
                        referenceCorners,
                        null,
                        List.of()));

        assertEquals(0, JigsawSolverCli.run(new String[] {
                "annotate", photoPath.toString(), outputDirectory.toString(), "-silent"
        }));

        JsonNode annotations = JSON.readTree(outputDirectory.resolve("annotations.json").toFile());
        assertEquals(JSON.valueToTree(board), annotations.get("board"));
        assertEquals(JSON.valueToTree(referenceCorners), annotations.get("referenceCorners"));
        assertTrue(java.nio.file.Files.isRegularFile(outputDirectory.resolve("annotations-preview.jpg")));
    }

    @Test
    void annotateSilentRequiresExistingSavedCoordinates(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        writeSolidImage(photoPath, 100, 80, new Scalar(100, 100, 100));

        IOException exception = assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[] {
                "annotate", photoPath.toString(), outputDirectory.toString(), "-silent"
        }));
        assertTrue(exception.getMessage().contains("Silent annotation requires existing regions"));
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
                        "piece-0001", bounds, polygon, bounds, polygon, 0.9, 4, null, 0);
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

    @Test
    void solveReusesCanonicalPieceImagesAndSavedPolygons(@TempDir Path directory) throws Exception {
        Path annotationDirectory = directory.resolve("annotations");
        Path piecesDirectory = annotationDirectory.resolve("pieces");
        java.nio.file.Files.createDirectories(piecesDirectory);
        writeSolidImage(annotationDirectory.resolve("loose-pieces-rectified.jpg"),
                100, 80, new Scalar(30, 40, 50));
        Mat reference = new Mat(80, 60, CvType.CV_8UC3, new Scalar(245, 245, 245));
        try {
            for (int row = 5; row < 70; row += 12) {
                for (int column = 5; column < 50; column += 12) {
                    Imgproc.rectangle(reference,
                            new Point(column, row), new Point(column + 5, row + 5),
                            new Scalar((row + column) % 2 == 0 ? 10 : 80, 20, 200), Imgproc.FILLED);
                }
            }
            OpenCvImages.writeImage(annotationDirectory.resolve("reference-image.jpg"), reference);
        } finally {
            reference.release();
        }
        java.nio.file.Files.copy(
                annotationDirectory.resolve("reference-image.jpg"),
                annotationDirectory.resolve("board-region.jpg"));
        JSON.writeValue(annotationDirectory.resolve("board-piece-traces.json").toFile(),
                Map.of(
                        "boardWidth", 60,
                        "boardHeight", 80,
                        "gaps", List.of(Map.of(
                                "id", "missing-slot-0001",
                                "bounds", Map.of("x", 10, "y", 10, "width", 20, "height", 20),
                                "polygon", List.of(
                                        Map.of("x", 10, "y", 10),
                                        Map.of("x", 29, "y", 10),
                                        Map.of("x", 29, "y", 29),
                                        Map.of("x", 10, "y", 29)),
                                "confidence", 1.0))));

        DatasetAnnotationTool.PixelBounds bounds = new DatasetAnnotationTool.PixelBounds(10, 10, 20, 20);
        List<DatasetAnnotationTool.PixelPoint> polygon = List.of(
                new DatasetAnnotationTool.PixelPoint(10, 10),
                new DatasetAnnotationTool.PixelPoint(30, 10),
                new DatasetAnnotationTool.PixelPoint(30, 30),
                new DatasetAnnotationTool.PixelPoint(10, 30));
        DatasetAnnotationTool.PieceCandidateAnnotation candidate =
                new DatasetAnnotationTool.PieceCandidateAnnotation(
                        "piece-0001", bounds, polygon, bounds, polygon, 0.8, 4,
                        "pieces/piece-0001.png", -90);
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(),
                new DatasetAnnotationTool.Annotations(
                        "photo.jpg", 100, 80, polygon, polygon, null, null,
                        new DatasetAnnotationTool.EstimatedPieceSize(20, 20), List.of(candidate)));

        Mat canonicalPiece = new Mat(20, 20, CvType.CV_8UC4, new Scalar(20, 30, 40, 255));
        try {
            for (int row = 2; row < 18; row += 5) {
                for (int column = 2; column < 18; column += 5) {
                    Imgproc.rectangle(canonicalPiece,
                            new Point(column, row), new Point(column + 2, row + 2),
                            new Scalar((row + column) % 2 == 0 ? 200 : 40, 180, 10, 255),
                            Imgproc.FILLED);
                }
            }
            OpenCvImages.writeImage(piecesDirectory.resolve("piece-0001.png"), canonicalPiece);
        } finally {
            canonicalPiece.release();
        }

        assertEquals(0, JigsawSolverCli.run(new String[] {"solve", annotationDirectory.toString()}));

        JsonNode report = JSON.readTree(annotationDirectory.resolve("matches.json").toFile());
        assertEquals(1, report.get("detectedPieces").size());
        assertEquals(0, report.get("suggestions").size());
        assertEquals(1, report.get("boardSlotSuggestions").size());
        assertEquals("piece-0001", report.get("boardSlotSuggestions").get(0).get("pieceId").asText());
        assertTrue(java.nio.file.Files.isRegularFile(annotationDirectory.resolve("guidance-preview.jpg")));
        JsonNode slotReport = JSON.readTree(annotationDirectory.resolve("board-slot-matches.json").toFile());
        assertEquals(1, slotReport.get("slotCount").asInt());
        assertEquals(1, slotReport.get("matches").size());
        assertTrue(slotReport.get("matches").get(0).get("globallyAssigned").asBoolean());
        assertTrue(slotReport.get("colorAvailable").asBoolean());
        assertTrue(java.nio.file.Files.isRegularFile(annotationDirectory.resolve("board-slot-matches.jpg")));
        Mat boardPreview = OpenCvImages.readColor(annotationDirectory.resolve("board-region.jpg"));
        Mat slotPreview = OpenCvImages.readColor(annotationDirectory.resolve("board-slot-matches.jpg"));
        try {
            boolean candidateVisible = false;
            for (int row = 20; row < 28 && !candidateVisible; row++) {
                for (int column = 12; column < 28; column++) {
                    double[] boardPixel = boardPreview.get(row, column);
                    double[] slotPixel = slotPreview.get(row, column);
                    if (slotPixel[2] > boardPixel[2] + 8) {
                        candidateVisible = true;
                        break;
                    }
                }
            }
            assertTrue(candidateVisible,
                    "The slot preview should show the predicted piece silhouette over the board.");
        } finally {
            boardPreview.release();
            slotPreview.release();
        }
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
