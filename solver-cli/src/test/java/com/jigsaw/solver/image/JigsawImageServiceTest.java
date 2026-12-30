package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.client.ExternalRendererProbe;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationTool;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JigsawImageServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void callerSuppliesRegionsWithoutDesktopUi(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(20, 70, 150));
        try {
            Imgproc.rectangle(photo, new org.opencv.core.Rect(40, 30, 121, 101),
                    new Scalar(220, 80, 30), Imgproc.FILLED);
            OpenCvImages.writeImage(photoPath, photo);
        } finally {
            photo.release();
        }
        var board = List.of(
                new JigsawImageService.AnnotationPoint(40, 30),
                new JigsawImageService.AnnotationPoint(160, 30),
                new JigsawImageService.AnnotationPoint(160, 130),
                new JigsawImageService.AnnotationPoint(40, 130));
        var loose = List.of(
                new JigsawImageService.AnnotationPoint(10, 10),
                new JigsawImageService.AnnotationPoint(190, 10),
                new JigsawImageService.AnnotationPoint(190, 150),
                new JigsawImageService.AnnotationPoint(10, 150));
        var reference = List.of(
                new JigsawImageService.AnnotationPoint(60, 50),
                new JigsawImageService.AnnotationPoint(120, 50),
                new JigsawImageService.AnnotationPoint(120, 90),
                new JigsawImageService.AnnotationPoint(60, 90));
        var selection = new JigsawImageService.AnnotationRegions(board, loose, reference);
        var service = new JigsawImageService();
        var result = service.annotate(photoPath, outputDirectory, (image, previous) -> {
            assertTrue(previous.isEmpty());
            assertEquals(200, image.sourceWidth());
            assertEquals(160, image.sourceHeight());
            assertTrue(image.png().length > 0);
            return selection;
        });
        assertTrue(Files.isRegularFile(result.previewPath()));
        Path annotationPath = outputDirectory.resolve("annotations.json");
        JsonNode annotations = JSON.readTree(annotationPath.toFile());
        assertEquals(JSON.valueToTree(board), annotations.get("board"));
        assertEquals(JSON.valueToTree(loose), annotations.get("loosePieceRegion"));
        assertEquals(JSON.valueToTree(reference), annotations.get("referenceCorners"));
        assertTrue(annotations.path("referenceAvailable").asBoolean());

        byte[] before = Files.readAllBytes(annotationPath);
        var cached = service.annotate(photoPath, outputDirectory, (image, previous) -> {
            assertEquals(selection, previous.orElseThrow());
            return selection;
        });
        assertEquals(result.previewPath(), cached.previewPath());
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(annotationPath)));
        IOException error = assertThrows(IOException.class, () -> service.annotate(
                photoPath, outputDirectory, (image, previous) -> {
                    assertEquals(selection, previous.orElseThrow());
                    return new JigsawImageService.AnnotationRegions(List.of(), loose, reference);
                }));
        assertTrue(error.getMessage().contains("board corners"));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(annotationPath)));
        var changedBoard = List.of(
                new JigsawImageService.AnnotationPoint(41, 30),
                new JigsawImageService.AnnotationPoint(160, 30),
                new JigsawImageService.AnnotationPoint(160, 130),
                new JigsawImageService.AnnotationPoint(41, 130));
        var changed = new JigsawImageService.AnnotationRegions(changedBoard, loose, reference);
        var rerun = service.annotate(photoPath, outputDirectory, (image, previous) -> changed);
        assertFalse(result.previewPath().equals(rerun.previewPath()));
    }

    @Test
    void annotatesAndSolvesWithoutAReferenceAndReusesTheSavedChoice(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(20, 70, 150));
        try {
            Imgproc.rectangle(photo, new org.opencv.core.Rect(40, 30, 121, 101),
                    new Scalar(220, 80, 30), Imgproc.FILLED);
            OpenCvImages.writeImage(photoPath, photo);
        } finally {
            photo.release();
        }
        var board = List.of(
                new JigsawImageService.AnnotationPoint(40, 30), new JigsawImageService.AnnotationPoint(160, 30),
                new JigsawImageService.AnnotationPoint(160, 130), new JigsawImageService.AnnotationPoint(40, 130));
        var loose = List.of(
                new JigsawImageService.AnnotationPoint(10, 10), new JigsawImageService.AnnotationPoint(190, 10),
                new JigsawImageService.AnnotationPoint(190, 150), new JigsawImageService.AnnotationPoint(10, 150));
        var selection = new JigsawImageService.AnnotationRegions(board, loose, null);
        var service = new JigsawImageService();
        var result = service.annotate(photoPath, outputDirectory, (image, previous) -> selection);
        JsonNode annotations = JSON.readTree(outputDirectory.resolve("annotations.json").toFile());
        assertTrue(annotations.path("referenceAvailable").isBoolean());
        assertFalse(annotations.path("referenceAvailable").asBoolean());
        assertTrue(annotations.path("referenceCorners").isNull());
        assertFalse(Files.exists(result.previewPath().getParent().resolve("reference-image.jpg")));

        var solve = service.solveWithoutPublishing(outputDirectory, JigsawImageService.SolveOptions.defaults());
        assertNull(solve.referenceImage());
        assertFalse(solve.colorAvailable());
        assertTrue(solve.note().contains("No reference image"));
        assertEquals(result.previewPath(), service.annotateSaved(photoPath, outputDirectory).previewPath());
        var rerun = service.annotateSaved(photoPath, outputDirectory, true);
        assertTrue(Files.isRegularFile(rerun.previewPath()));
        assertFalse(JSON.readTree(outputDirectory.resolve("annotations.json").toFile())
                .path("referenceAvailable").asBoolean());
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
        List<AnnotationData.PixelPoint> board = List.of(
                new AnnotationData.PixelPoint(40, 30),
                new AnnotationData.PixelPoint(160, 30),
                new AnnotationData.PixelPoint(160, 130),
                new AnnotationData.PixelPoint(40, 130));
        List<AnnotationData.PixelPoint> looseRegion = List.of(
                new AnnotationData.PixelPoint(10, 10),
                new AnnotationData.PixelPoint(190, 10),
                new AnnotationData.PixelPoint(190, 150),
                new AnnotationData.PixelPoint(10, 150));
        List<AnnotationData.PixelPoint> referenceCorners = List.of(
                new AnnotationData.PixelPoint(60, 50),
                new AnnotationData.PixelPoint(120, 50),
                new AnnotationData.PixelPoint(120, 90),
                new AnnotationData.PixelPoint(60, 90));
        JSON.writeValue(outputDirectory.resolve("annotations.json").toFile(),
                new AnnotationData.Annotations(
                        photoPath.toAbsolutePath().toString(),
                        200,
                        160,
                        board,
                        looseRegion,
                        new AnnotationData.PixelBounds(60, 50, 61, 41),
                        referenceCorners,
                        null,
                        List.of(), 1, "runs/annotation-seed", null));

        var result = new JigsawImageService().annotateSaved(photoPath, outputDirectory);
        JsonNode annotations = JSON.readTree(outputDirectory.resolve("annotations.json").toFile());
        assertEquals(JSON.valueToTree(board), annotations.get("board"));
        assertEquals(JSON.valueToTree(referenceCorners), annotations.get("referenceCorners"));
        assertTrue(java.nio.file.Files.isRegularFile(result.previewPath()));
        assertTrue(annotations.path("boardTrace").path("gaps").isArray());
        assertFalse(Files.exists(result.previewPath().getParent().resolve("board-piece-traces.json")));

        byte[] previous = Files.readAllBytes(outputDirectory.resolve("annotations.json"));
        var messages = new java.util.ArrayList<String>();
        var cached = new JigsawImageService(messages::add).annotateSaved(photoPath, outputDirectory);
        assertEquals(result.previewPath(), cached.previewPath());
        assertTrue(messages.stream().anyMatch(message -> message.startsWith("Reusing cached annotation results")));
        assertTrue(java.util.Arrays.equals(previous, Files.readAllBytes(outputDirectory.resolve("annotations.json"))));
        byte[] originalPhoto = Files.readAllBytes(photoPath);
        var changingInput = new JigsawImageService(message -> {
            if (message.startsWith("Saving board crop")) {
                try {
                    Files.write(photoPath, new byte[] {1}, java.nio.file.StandardOpenOption.APPEND);
                } catch (IOException exception) {
                    throw new java.io.UncheckedIOException(exception);
                }
            }
        });
        IOException changed = assertThrows(IOException.class,
                () -> changingInput.annotateSaved(photoPath, outputDirectory, true));
        assertTrue(changed.getMessage().contains("changed during processing"));
        assertTrue(java.util.Arrays.equals(previous, Files.readAllBytes(outputDirectory.resolve("annotations.json"))));
        Files.write(photoPath, originalPhoto);
        var failing = new JigsawImageService(message -> {
            if (message.startsWith("Saving board crop")) {
                throw new IllegalStateException("Simulated processing failure");
            }
        });
        assertThrows(IllegalStateException.class, () -> failing.annotateSaved(photoPath, outputDirectory, true));
        assertTrue(java.util.Arrays.equals(previous, Files.readAllBytes(outputDirectory.resolve("annotations.json"))));
        assertTrue(Files.isRegularFile(result.previewPath()));
        var next = new JigsawImageService().annotateSaved(photoPath, outputDirectory, true);
        assertTrue(Files.isRegularFile(next.previewPath()));
        assertTrue(Files.isRegularFile(result.previewPath()));
        assertFalse(result.previewPath().equals(next.previewPath()));
        JsonNode updated = JSON.readTree(outputDirectory.resolve("annotations.json").toFile());
        JsonNode previousRun = updated.path("previousRuns").get(1);
        assertEquals(result.previewPath().getParent(),
                outputDirectory.resolve(previousRun.path("artifactDirectory").asText()));
        Files.writeString(next.previewPath(), "modified");
        var regenerated = new JigsawImageService().annotateSaved(photoPath, outputDirectory);
        assertFalse(next.previewPath().equals(regenerated.previewPath()));
        writeSolidImage(photoPath, 200, 160, new Scalar(25, 75, 155));
        var changedPhoto = new JigsawImageService().annotateSaved(photoPath, outputDirectory);
        assertFalse(regenerated.previewPath().equals(changedPhoto.previewPath()));
    }

    @Test
    void annotateSilentRequiresExistingSavedCoordinates(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        writeSolidImage(photoPath, 100, 80, new Scalar(100, 100, 100));

        IOException exception = assertThrows(
                IOException.class, () -> new JigsawImageService().annotateSaved(photoPath, outputDirectory));
        assertTrue(exception.getMessage().contains("Silent annotation requires existing regions"));
    }

    @Test
    void solveReusesCanonicalPieceImagesAndSavedPolygons(@TempDir Path directory) throws Exception {
        Path annotationDirectory = directory.resolve("annotations");
        Path artifacts = annotationDirectory.resolve("runs").resolve("annotation-test");
        Path piecesDirectory = artifacts.resolve("pieces");
        java.nio.file.Files.createDirectories(piecesDirectory);
        writeSolidImage(artifacts.resolve("loose-pieces-rectified.jpg"),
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
            OpenCvImages.writeImage(artifacts.resolve("reference-image.jpg"), reference);
        } finally {
            reference.release();
        }
        java.nio.file.Files.copy(
                artifacts.resolve("reference-image.jpg"),
                artifacts.resolve("board-region.jpg"));
        var traces = JSON.valueToTree(Map.of(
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

        AnnotationData.PixelBounds bounds = new AnnotationData.PixelBounds(10, 10, 20, 20);
        List<AnnotationData.PixelPoint> polygon = List.of(
                new AnnotationData.PixelPoint(10, 10),
                new AnnotationData.PixelPoint(30, 10),
                new AnnotationData.PixelPoint(30, 30),
                new AnnotationData.PixelPoint(10, 30));
        AnnotationData.PieceCandidateAnnotation candidate =
                new AnnotationData.PieceCandidateAnnotation(
                        "piece-0001", bounds, polygon, bounds, polygon, 0.8, 4,
                        "pieces/piece-0001.png", -90);
        List<AnnotationData.PixelPoint> boardCorners = List.of(
                new AnnotationData.PixelPoint(30, 5), new AnnotationData.PixelPoint(90, 5),
                new AnnotationData.PixelPoint(90, 85), new AnnotationData.PixelPoint(30, 85));
        List<AnnotationData.PixelPoint> looseCorners = List.of(
                new AnnotationData.PixelPoint(0, 5), new AnnotationData.PixelPoint(96, 5),
                new AnnotationData.PixelPoint(96, 81), new AnnotationData.PixelPoint(0, 81));
        var annotationDocument = (com.fasterxml.jackson.databind.node.ObjectNode) JSON.valueToTree(
                new AnnotationData.Annotations(
                        "photo.jpg", 100, 100, boardCorners, looseCorners, null, null,
                        new AnnotationData.EstimatedPieceSize(20, 20), List.of(candidate),
                        1, "runs/annotation-test", null));
        annotationDocument.set("boardTrace", traces);
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(), annotationDocument);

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

        JigsawImageService independent = new JigsawImageService(message -> { }, stage -> { }, request -> {
            throw new AssertionError("A renderer must not run for an unpublished solve.");
        });
        var savedCandidate = (com.fasterxml.jackson.databind.node.ObjectNode)
                annotationDocument.withArray("pieceCandidates").get(0);
        savedCandidate.withArray("polygon").addNull();
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(), annotationDocument);
        IOException malformed = assertThrows(IOException.class, () -> independent.solveWithoutPublishing(
                annotationDirectory, JigsawImageService.SolveOptions.defaults()));
        assertTrue(malformed.getMessage().contains("incomplete piece candidate"));
        savedCandidate.set("polygon", JSON.valueToTree(polygon));
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(), annotationDocument);
        var unpublished = independent.solveWithoutPublishing(
                annotationDirectory, JigsawImageService.SolveOptions.defaults());
        assertEquals(1, unpublished.detectedPieces().size());
        assertEquals(0, unpublished.suggestions().size());
        assertFalse(Files.exists(annotationDirectory.resolve("matches.json")));

        JigsawImageService service = new JigsawImageService();
        var firstSolve = service.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults());
        assertEquals(0, firstSolve.suggestionCount());

        JsonNode report = JSON.readTree(annotationDirectory.resolve("matches.json").toFile());
        assertEquals(1, report.get("detectedPieces").size());
        assertFalse(report.has("suggestions"));
        assertFalse(report.has("piecesWithoutVisualMatch"));
        assertEquals(0, report.get("boardSlotSuggestions").size());
        assertFalse(Files.exists(annotationDirectory.resolve("board-slot-matches.json")));
        VideoCapture capture = new VideoCapture(firstSolve.animation().toString());
        Mat decoded = new Mat();
        try {
            assertTrue(capture.isOpened());
            assertEquals(280, (int) capture.get(Videoio.CAP_PROP_FRAME_WIDTH));
            assertEquals(15, capture.get(Videoio.CAP_PROP_FPS), 0.01);
            assertTrue(capture.read(decoded));
        } finally {
            decoded.release();
            capture.release();
        }
        assertFalse(java.nio.file.Files.exists(annotationDirectory.resolve("guidance-preview.jpg")));
        JsonNode slotReport = report.get("boardSlotReport");
        assertEquals(0, slotReport.get("slotCount").asInt());
        assertEquals(0, slotReport.get("matches").size());
        assertTrue(slotReport.get("note").asText().contains("No saved grid"));
        assertFalse(java.nio.file.Files.exists(annotationDirectory.resolve("board-slot-matches.jpg")));
        byte[] previousMatches = Files.readAllBytes(annotationDirectory.resolve("matches.json"));
        var cachedSolve = service.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults());
        assertEquals(firstSolve.animation(), cachedSolve.animation());
        assertTrue(java.util.Arrays.equals(previousMatches, Files.readAllBytes(annotationDirectory.resolve("matches.json"))));
        var failingSolve = new JigsawImageService(message -> {
            if (message.startsWith("Board-slot matches:")) {
                throw new IllegalStateException("Simulated solve failure");
            }
        });
        assertThrows(IllegalStateException.class,
                () -> failingSolve.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults(), true));
        assertTrue(java.util.Arrays.equals(previousMatches, Files.readAllBytes(annotationDirectory.resolve("matches.json"))));
        assertTrue(Files.isRegularFile(firstSolve.animation()));
        var failingRenderer = new JigsawImageService(message -> { }, stage -> { }, request -> {
            assertEquals(1, request.result().detectedPieces().size());
            assertEquals(JigsawImageService.SolveAlgorithm.BASELINE, request.algorithm());
            throw new IOException("Simulated renderer failure");
        });
        IOException renderError = assertThrows(IOException.class,
                () -> failingRenderer.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults(), true));
        assertEquals("Simulated renderer failure", renderError.getMessage());
        var histogramRenderer = new JigsawImageService(message -> { }, stage -> { }, request -> {
            assertEquals(JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM, request.algorithm());
            throw new IOException("Histogram renderer inspected");
        });
        var histogramOptions = new JigsawImageService.SolveOptions(
                null, false, true, 0.55, 0.01, JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM);
        IOException histogramError = assertThrows(IOException.class,
                () -> histogramRenderer.solve(annotationDirectory, histogramOptions, true));
        assertEquals("Histogram renderer inspected", histogramError.getMessage());
        assertTrue(java.util.Arrays.equals(previousMatches, Files.readAllBytes(annotationDirectory.resolve("matches.json"))));

        Path correctedReferencePath = artifacts.resolve("reference-image-board-corrected.jpg");
        java.nio.file.Files.copy(
                artifacts.resolve("reference-image.jpg"), correctedReferencePath);
        annotationDocument.set("referenceAlignment", JSON.valueToTree(Map.of(
                "boardFingerprint", RunCache.fileFingerprint(artifacts.resolve("board-region.jpg")),
                "referenceFingerprint", RunCache.fileFingerprint(correctedReferencePath))));
        var traceObject = (com.fasterxml.jackson.databind.node.ObjectNode) traces;
        traceObject.remove("estimatedPieceSize");
        traceObject.set("progress", JSON.valueToTree(Map.of("columns", 6, "rows", 8)));
        annotationDocument.set("boardTrace", traceObject);
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(), annotationDocument);
        assertEquals(0, service.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults())
                .suggestionCount());
        JsonNode missingMaskReport = JSON.readTree(annotationDirectory.resolve("matches.json").toFile())
                .get("boardSlotReport");
        assertEquals(0, missingMaskReport.get("slotCount").asInt());
        assertTrue(missingMaskReport.get("note").asText().contains("completed-puzzle outline is missing"));
        Mat foreground = new Mat(80, 60, CvType.CV_8UC4, new Scalar(0, 0, 0, 255));
        try {
            Imgproc.rectangle(foreground, new org.opencv.core.Rect(10, 10, 20, 20),
                    new Scalar(0, 0, 0, 0), Imgproc.FILLED);
            OpenCvImages.writeImage(artifacts.resolve("board-gap-outline.png"), foreground);
        } finally {
            foreground.release();
        }
        assertEquals(1, service.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults())
                .suggestionCount());
        JsonNode correctedReport = JSON.readTree(annotationDirectory.resolve("matches.json").toFile());
        assertEquals(correctedReferencePath.toAbsolutePath().toString(),
                correctedReport.get("referenceImage").asText());
        assertTrue(correctedReport.get("boardSlotReport").get("note").asText().contains("previously aligned"));
        ExternalRendererProbe probe = new ExternalRendererProbe();
        var rendererService = new JigsawImageService(message -> { }, stage -> { }, probe);
        IOException probeResult = assertThrows(IOException.class,
                () -> rendererService.solve(annotationDirectory, JigsawImageService.SolveOptions.defaults(), true));
        assertEquals("Renderer contract inspected", probeResult.getMessage());
        var geometry = probe.geometry();
        assertEquals("piece-0001", geometry.pieces().get(0).pieceId());
        assertEquals(piecesDirectory.resolve("piece-0001.png").toAbsolutePath(),
                geometry.pieces().get(0).canonicalImage().orElseThrow());
        assertEquals("slot-0001", geometry.board().orElseThrow().slots().get(0).slotId());
        assertThrows(UnsupportedOperationException.class, () -> geometry.pieces().clear());
        var suggested = correctedReport.get("boardSlotSuggestions").get(0);
        assertEquals("piece-0001", suggested.get("pieceId").asText());
        byte[] reportBeforeUnpublishedSolve = Files.readAllBytes(annotationDirectory.resolve("matches.json"));
        var typed = independent.solveWithoutPublishing(annotationDirectory, JigsawImageService.SolveOptions.defaults());
        assertEquals(1, typed.suggestions().size());
        assertEquals(suggested.get("pieceId").asText(), typed.suggestions().get(0).pieceId());
        assertEquals(suggested.get("score").asDouble(), typed.suggestions().get(0).score());
        assertEquals(correctedReport.get("boardSlotReport").get("matches").size(), typed.candidates().size());
        assertThrows(UnsupportedOperationException.class, () -> typed.suggestions().clear());
        var comparison = independent.compareAlgorithms(annotationDirectory, JigsawImageService.SolveOptions.defaults());
        assertEquals(2, comparison.size());
        assertEquals(JigsawImageService.SolveAlgorithm.BASELINE, comparison.get(0).algorithm());
        assertEquals(typed.candidates(), comparison.get(0).data().candidates());
        assertEquals(JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM, comparison.get(1).algorithm());
        assertEquals(typed.candidates().size(), comparison.get(1).data().candidates().size());
        assertTrue(java.util.Arrays.equals(reportBeforeUnpublishedSolve,
                Files.readAllBytes(annotationDirectory.resolve("matches.json"))));
        ObjectNode alignment = (ObjectNode) annotationDocument.get("referenceAlignment");
        String originalFingerprint = alignment.path("referenceFingerprint").asText();
        alignment.put("referenceFingerprint", "stale");
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(), annotationDocument);
        var notices = new java.util.ArrayList<String>();
        var unverified = new JigsawImageService(notices::add).solveWithoutPublishing(
                annotationDirectory, JigsawImageService.SolveOptions.defaults());
        assertTrue(notices.stream().anyMatch(message -> message.contains("alignment could not be verified")));
        assertFalse(unverified.note().contains("previously aligned"));
        alignment.put("referenceFingerprint", originalFingerprint);
        JSON.writeValue(annotationDirectory.resolve("annotations.json").toFile(), annotationDocument);
        assertTrue(suggested.has("flipped"));
        double targetX = suggested.get("targetX").asDouble();
        double targetY = suggested.get("targetY").asDouble();
        assertTrue(Math.abs(targetX - 20) > 2 || Math.abs(targetY - 20) > 2,
                "A four-cell opening must not be treated as one centered slot");
        JsonNode gridReport = correctedReport.get("boardSlotReport");
        assertEquals(4, gridReport.get("slotCount").asInt());
        assertEquals(1, correctedReport.get("boardSlotSuggestions").size());
        var mapping = PerspectiveCropper.boardToWorkspace(
                DatasetAnnotationTool.toOpenCvPoints(boardCorners),
                DatasetAnnotationTool.toOpenCvPoints(looseCorners), 60, 80, 99, 80);
        int frameX = (int) Math.round(12 + mapping.x() + targetX * mapping.scale());
        int frameY = (int) Math.round(42 + mapping.y() + targetY * mapping.scale());
        var gifSolve = service.solve(annotationDirectory, new JigsawImageService.SolveOptions(
                correctedReferencePath, true, false, 0, 0));
        assertEquals(1, gifSolve.suggestionCount());
        JsonNode noFlipReport = JSON.readTree(annotationDirectory.resolve("matches.json").toFile())
                .get("boardSlotReport");
        assertTrue(noFlipReport.get("note").asText().contains("Flipped-piece matching is disabled"));
        assertTrue(noFlipReport.get("note").asText().contains("minimum score 0.0, minimum slot margin 0.0"));
        assertTrue(noFlipReport.get("matches").size() > 0);
        for (JsonNode candidateMatch : noFlipReport.get("matches")) {
            assertFalse(candidateMatch.get("flipped").asBoolean());
            assertTrue(candidateMatch.has("eligible"));
        }
        JsonNode noFlipSolve = JSON.readTree(annotationDirectory.resolve("matches.json").toFile());
        assertTrue(noFlipSolve.get("note").asText().contains("Flipped-piece matching is disabled"));
        assertEquals("runs/annotation-test", noFlipSolve.path("annotationArtifacts").asText());
        assertEquals(gifSolve.animation(), annotationDirectory.resolve(noFlipSolve.path("animation").asText()));
        assertEquals(firstSolve.animation(), annotationDirectory.resolve(
                noFlipSolve.path("previousRuns").get(0).path("animation").asText()));
        assertTrue(Files.isRegularFile(annotationDirectory.resolve(noFlipSolve.path("report").asText())));
        assertTrue(Files.isRegularFile(annotationDirectory.resolve(
                noFlipSolve.path("previousRuns").get(0).path("report").asText())));
        try (var files = Files.list(annotationDirectory)) {
            assertEquals(2, files.filter(path -> path.toString().endsWith(".json")).count());
        }
        try (var stream = javax.imageio.ImageIO.createImageInputStream(
                gifSolve.animation().toFile())) {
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

    @Test
    void rejectsLegacyAnnotations(@TempDir Path directory) throws Exception {
        JSON.writeValue(directory.resolve("annotations.json").toFile(), Map.of("pieceCandidates", List.of()));
        IOException error = assertThrows(IOException.class,
                () -> new JigsawImageService().solve(directory, JigsawImageService.SolveOptions.defaults()));
        assertTrue(error.getMessage().contains("Unsupported or incomplete annotation format"));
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
