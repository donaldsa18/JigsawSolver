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
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.Videoio;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
        for (String removedCommand : List.of(
                "extract-reference", "analyze", "experiment-slots")) {
            IllegalArgumentException removed = assertThrows(
                    IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[] {removedCommand}));
            assertTrue(removed.getMessage().contains("Unknown command"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"annotate", "photo.png", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-gif", "-gif"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-no-flip", "-no-flip"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-score"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-score", "1.1"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "-min-margin", "NaN"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {
                        "solve", "annotations", "-min-score", "0.5", "-min-score", "0.6"
                }));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[] {"solve", "annotations", "one.png", "two.png"}));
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

        var console = new java.io.ByteArrayOutputStream();
        java.io.PrintStream originalOut = System.out;
        System.setOut(new java.io.PrintStream(console, true));
        try {
            assertEquals(0, JigsawSolverCli.run(new String[] {
                    "annotate", photoPath.toString(), outputDirectory.toString(), "-silent"
            }));
        } finally {
            System.setOut(originalOut);
        }
        assertTrue(console.toString().stripTrailing().lines()
                .reduce((first, last) -> last).orElse("").matches("Finished in (\\d+m )?\\d+\\.\\ds"));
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
    void solveReusesCanonicalPieceImagesAndSavedPolygons(@TempDir Path directory) throws Exception {
        Path annotationDirectory = directory.resolve("annotations");
        Path piecesDirectory = annotationDirectory.resolve("pieces");
        java.nio.file.Files.createDirectories(piecesDirectory);
        writeSolidImage(annotationDirectory.resolve("loose-pieces-rectified.jpg"),
                99, 80, new Scalar(30, 40, 50));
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
                        "estimatedPieceSize", Map.of("width", 10, "height", 10),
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
        List<DatasetAnnotationTool.PixelPoint> boardCorners = List.of(
                new DatasetAnnotationTool.PixelPoint(30, 5), new DatasetAnnotationTool.PixelPoint(90, 5),
                new DatasetAnnotationTool.PixelPoint(90, 85), new DatasetAnnotationTool.PixelPoint(30, 85));
        List<DatasetAnnotationTool.PixelPoint> looseCorners = List.of(
                new DatasetAnnotationTool.PixelPoint(0, 5), new DatasetAnnotationTool.PixelPoint(96, 5),
                new DatasetAnnotationTool.PixelPoint(96, 81), new DatasetAnnotationTool.PixelPoint(0, 81));
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(),
                new DatasetAnnotationTool.Annotations(
                        "photo.jpg", 100, 100, boardCorners, looseCorners, null, null,
                        new DatasetAnnotationTool.EstimatedPieceSize(20, 20), List.of(candidate)));

        Mat canonicalPiece = new Mat(20, 20, CvType.CV_8UC4, new Scalar(20, 30, 220, 255));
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
        assertFalse(report.has("suggestions"));
        assertFalse(report.has("piecesWithoutVisualMatch"));
        assertEquals(0, report.get("boardSlotSuggestions").size());
        assertFalse(java.nio.file.Files.exists(annotationDirectory.resolve("solve-suggestions.gif")));
        VideoCapture capture = new VideoCapture(annotationDirectory.resolve("solve-suggestions.mp4").toString());
        Mat decoded = new Mat();
        try {
            assertTrue(capture.isOpened());
            assertEquals(148, (int) capture.get(Videoio.CAP_PROP_FRAME_WIDTH));
            assertEquals(30, capture.get(Videoio.CAP_PROP_FPS), 0.01);
            assertTrue(capture.read(decoded));
        } finally {
            decoded.release();
            capture.release();
        }
        assertFalse(java.nio.file.Files.exists(annotationDirectory.resolve("guidance-preview.jpg")));
        JsonNode slotReport = JSON.readTree(annotationDirectory.resolve("board-slot-matches.json").toFile());
        assertEquals(0, slotReport.get("slotCount").asInt());
        assertEquals(0, slotReport.get("matches").size());
        assertTrue(slotReport.get("note").asText().contains("No saved grid"));
        assertFalse(java.nio.file.Files.exists(annotationDirectory.resolve("board-slot-matches.jpg")));

        Path correctedReferencePath = annotationDirectory.resolve("reference-image-board-corrected.jpg");
        java.nio.file.Files.copy(
                annotationDirectory.resolve("reference-image.jpg"), correctedReferencePath);
        var traces = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.readTree(
                annotationDirectory.resolve("board-piece-traces.json").toFile());
        traces.remove("estimatedPieceSize");
        traces.set("progress", JSON.valueToTree(Map.of("columns", 6, "rows", 8)));
        JSON.writeValue(annotationDirectory.resolve("board-piece-traces.json").toFile(), traces);
        assertEquals(0, JigsawSolverCli.run(new String[] {"solve", annotationDirectory.toString()}));
        JsonNode missingMaskReport = JSON.readTree(annotationDirectory.resolve("board-slot-matches.json").toFile());
        assertEquals(0, missingMaskReport.get("slotCount").asInt());
        assertTrue(missingMaskReport.get("note").asText().contains("completed-puzzle outline is missing"));
        Mat foreground = new Mat(80, 60, CvType.CV_8UC4, new Scalar(0, 0, 0, 255));
        try {
            Imgproc.rectangle(foreground, new org.opencv.core.Rect(10, 10, 20, 20),
                    new Scalar(0, 0, 0, 0), Imgproc.FILLED);
            OpenCvImages.writeImage(annotationDirectory.resolve("board-gap-outline.png"), foreground);
        } finally {
            foreground.release();
        }
        assertEquals(0, JigsawSolverCli.run(new String[] {"solve", annotationDirectory.toString()}));
        JsonNode correctedReport = JSON.readTree(annotationDirectory.resolve("matches.json").toFile());
        assertEquals(correctedReferencePath.toAbsolutePath().toString(),
                correctedReport.get("referenceImage").asText());
        var suggested = correctedReport.get("boardSlotSuggestions").get(0);
        assertEquals("piece-0001", suggested.get("pieceId").asText());
        assertTrue(suggested.has("flipped"));
        double targetX = suggested.get("targetX").asDouble();
        double targetY = suggested.get("targetY").asDouble();
        assertTrue(Math.abs(targetX - 20) > 2 || Math.abs(targetY - 20) > 2,
                "A four-cell opening must not be treated as one centered slot");
        JsonNode gridReport = JSON.readTree(annotationDirectory.resolve("board-slot-matches.json").toFile());
        assertEquals(4, gridReport.get("slotCount").asInt());
        assertEquals(1, correctedReport.get("boardSlotSuggestions").size());
        var mapping = PerspectiveCropper.boardToWorkspace(
                DatasetAnnotationTool.toOpenCvPoints(boardCorners),
                DatasetAnnotationTool.toOpenCvPoints(looseCorners), 60, 80, 99, 80);
        int frameX = (int) Math.round(12 + mapping.x() + targetX * mapping.scale());
        int frameY = (int) Math.round(42 + mapping.y() + targetY * mapping.scale());
        assertEquals(0, JigsawSolverCli.run(new String[] {
                "solve", annotationDirectory.toString(), "-gif", correctedReferencePath.toString(), "-no-flip",
                "-min-score", "0", "-min-margin", "0"
        }));
        JsonNode noFlipReport = JSON.readTree(annotationDirectory.resolve("board-slot-matches.json").toFile());
        assertTrue(noFlipReport.get("note").asText().contains("Flipped-piece matching is disabled"));
        assertTrue(noFlipReport.get("note").asText().contains("minimum score 0.0, minimum slot margin 0.0"));
        assertTrue(noFlipReport.get("matches").size() > 0);
        for (JsonNode candidateMatch : noFlipReport.get("matches")) {
            assertFalse(candidateMatch.get("flipped").asBoolean());
            assertTrue(candidateMatch.has("eligible"));
        }
        JsonNode noFlipSolve = JSON.readTree(annotationDirectory.resolve("matches.json").toFile());
        assertTrue(noFlipSolve.get("note").asText().contains("Flipped-piece matching is disabled"));
        try (var stream = javax.imageio.ImageIO.createImageInputStream(
                annotationDirectory.resolve("solve-suggestions.gif").toFile())) {
            var reader = javax.imageio.ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream);
                var frame = reader.read(reader.getNumImages(true) - 1);
                boolean redNearTarget = false;
                for (int y = frameY - 3; y <= frameY + 3; y++) {
                    for (int x = frameX - 3; x <= frameX + 3; x++) {
                        var color = new java.awt.Color(frame.getRGB(x, y));
                        redNearTarget |= color.getRed() > 120 && color.getRed() > color.getGreen() * 1.3;
                    }
                }
                assertTrue(redNearTarget, "Animation must use the refined board position");
            } finally {
                reader.dispose();
            }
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
