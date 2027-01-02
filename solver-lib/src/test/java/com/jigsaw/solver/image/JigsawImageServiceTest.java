package com.jigsaw.solver.image;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JigsawImageServiceTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    private static void writeAnnotationPhoto(Path photoPath) throws IOException {
        Mat photo = new Mat(160, 200, CvType.CV_8UC3, new Scalar(20, 70, 150));
        try {
            Imgproc.rectangle(photo, new org.opencv.core.Rect(40, 30, 121, 101),
                    new Scalar(220, 80, 30), Imgproc.FILLED);
            OpenCvImages.writeImage(photoPath, photo);
        } finally {
            photo.release();
        }
    }

    private static List<JigsawImageService.AnnotationPoint> boardRegion() {
        return List.of(
                new JigsawImageService.AnnotationPoint(40, 30),
                new JigsawImageService.AnnotationPoint(160, 30),
                new JigsawImageService.AnnotationPoint(160, 130),
                new JigsawImageService.AnnotationPoint(40, 130));
    }

    private static List<JigsawImageService.AnnotationPoint> looseRegion() {
        return List.of(
                new JigsawImageService.AnnotationPoint(10, 10),
                new JigsawImageService.AnnotationPoint(190, 10),
                new JigsawImageService.AnnotationPoint(190, 150),
                new JigsawImageService.AnnotationPoint(10, 150));
    }

    @Test
    void boxPreviewUsesOriginalPixelsMasksSurroundingsAndBoundsItsSize() throws Exception {
        Mat photo = new Mat(1200, 4000, CvType.CV_8UC3, new Scalar(10, 20, 30));
        try {
            var points = List.of(new JigsawImageService.AnnotationPoint(0, 600),
                    new JigsawImageService.AnnotationPoint(2000, 0),
                    new JigsawImageService.AnnotationPoint(3999, 600),
                    new JigsawImageService.AnnotationPoint(2000, 1199));
            var preview = JigsawImageService.boxPreview(photo, points);
            var encoded = new org.opencv.core.MatOfByte(preview.png());
            Mat image = org.opencv.imgcodecs.Imgcodecs.imdecode(encoded, org.opencv.imgcodecs.Imgcodecs.IMREAD_COLOR);
            try {
                assertTrue(image.cols() <= 2400);
                assertEquals(255, image.get(0, 0)[0]);
                assertEquals(10, image.get(image.rows() / 2, image.cols() / 2)[0]);
            } finally {
                image.release();
                encoded.release();
            }
            assertNull(JigsawImageService.boxPreview(photo, null));
        } finally {
            photo.release();
        }
    }

    @Test
    void validatesConcaveLoosePieceRegionThroughPublicApi() {
        var polygon = List.of(
                new JigsawImageService.AnnotationPoint(0, 0),
                new JigsawImageService.AnnotationPoint(9, 0),
                new JigsawImageService.AnnotationPoint(9, 9),
                new JigsawImageService.AnnotationPoint(5, 5),
                new JigsawImageService.AnnotationPoint(0, 9));
        assertDoesNotThrow(() -> JigsawImageService.validateLoosePieceRegion(polygon, 10, 10));
    }

    @Test
    void rejectsInvalidLoosePieceRegionsThroughPublicApi() {
        var a = new JigsawImageService.AnnotationPoint(0, 0);
        var b = new JigsawImageService.AnnotationPoint(9, 0);
        var c = new JigsawImageService.AnnotationPoint(9, 9);
        var crossing = List.of(a, c, b, new JigsawImageService.AnnotationPoint(0, 9));
        var nullVertex = java.util.Arrays.asList(a, b, null);
        var outOfBounds = List.of(a, b, new JigsawImageService.AnnotationPoint(10, 9));
        var repeatedVertex = List.of(a, b, c, a);
        for (var polygon : java.util.Arrays.asList(null, nullVertex, outOfBounds, repeatedVertex)) {
            IOException error = assertThrows(IOException.class,
                    () -> JigsawImageService.validateLoosePieceRegion(polygon, 10, 10));
            assertTrue(error.getMessage().contains("at least three distinct points in the photo"));
        }
        IOException error = assertThrows(IOException.class,
                () -> JigsawImageService.validateLoosePieceRegion(crossing, 10, 10));
        assertTrue(error.getMessage().contains("edges must not cross or touch"));
    }

    @Test
    void callerSuppliesRegionsWithoutDesktopUi(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        writeAnnotationPhoto(photoPath);
        var board = boardRegion();
        var loose = List.of(
                new JigsawImageService.AnnotationPoint(10, 10),
                new JigsawImageService.AnnotationPoint(190, 10),
                new JigsawImageService.AnnotationPoint(190, 90),
                new JigsawImageService.AnnotationPoint(175, 90),
                new JigsawImageService.AnnotationPoint(175, 150),
                new JigsawImageService.AnnotationPoint(10, 150));
        var reference = List.of(
                new JigsawImageService.AnnotationPoint(60, 50),
                new JigsawImageService.AnnotationPoint(120, 50),
                new JigsawImageService.AnnotationPoint(120, 90),
                new JigsawImageService.AnnotationPoint(60, 90));
        var referenceObject = List.of(
                new JigsawImageService.AnnotationPoint(10, 20),
                new JigsawImageService.AnnotationPoint(30, 20),
                new JigsawImageService.AnnotationPoint(30, 45),
                new JigsawImageService.AnnotationPoint(10, 45));
        var selection = new JigsawImageService.AnnotationRegions(board, loose, reference, referenceObject);
        var service = new JigsawImageService();
        AtomicReference<Integer> shownEstimate = new AtomicReference<>();
        JigsawImageService.RegionSelector selector = new JigsawImageService.RegionSelector() {
            @Override
            public JigsawImageService.AnnotationRegions select(
                    JigsawImageService.AnnotationPreview image,
                    java.util.Optional<JigsawImageService.AnnotationRegions> previous) {
                assertTrue(previous.isEmpty());
                assertEquals(200, image.sourceWidth());
                assertEquals(160, image.sourceHeight());
                assertTrue(image.png().length > 0);
                return selection;
            }

            @Override
            public boolean requiresPuzzlePieceCountConfirmation() {
                return true;
            }

            @Override
            public Integer confirmPuzzlePieceCount(Integer estimate) {
                shownEstimate.set(estimate);
                return 16;
            }
        };
        var result = service.annotate(photoPath, outputDirectory, selector);
        assertTrue(Files.isRegularFile(result.previewPath()));
        Path annotationPath = outputDirectory.resolve("annotations.json");
        JsonNode annotations = JSON.readTree(annotationPath.toFile());
        AnnotationData.Annotations savedAnnotations = JSON.treeToValue(annotations, AnnotationData.Annotations.class);
        assertEquals(JSON.valueToTree(board), annotations.get("board"));
        assertEquals(JSON.valueToTree(loose), annotations.get("loosePieceRegion"));
        assertEquals(JSON.valueToTree(reference), annotations.get("referenceCorners"));
        assertEquals(JSON.valueToTree(referenceObject), annotations.get("referenceObjectCorners"));
        assertEquals(16, annotations.path("confirmedPieceCount").asInt());
        assertEquals(16, savedAnnotations.confirmedPieceCount());
        JsonNode estimatedProgress = annotations.path("boardTrace").path("progress");
        assertNull(shownEstimate.get());
        assertEquals(16, estimatedProgress.path("totalPieces").asInt());
        assertTrue(Files.isRegularFile(outputDirectory.resolve(annotations.path("artifactDirectory").asText())
                .resolve("board-occlusion-mask.png")));
        assertTrue(annotations.path("referenceAvailable").asBoolean());
        AnnotationData.CoordinateMetadata coordinateMetadata = JSON.treeToValue(
                annotations.path("coordinateMetadata"), AnnotationData.CoordinateMetadata.class);
        assertEquals(200, coordinateMetadata.photoToWorkspace().sourceWidth());
        assertEquals(160, coordinateMetadata.photoToWorkspace().sourceHeight());
        assertTrue(coordinateMetadata.boardToWorkspaceScale() > 0);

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
    void changingKnownCountInvalidatesAnnotationAndUnknownCountCanBeReused(@TempDir Path directory)
            throws Exception {
        Path photo = directory.resolve("photo.png");
        Path output = directory.resolve("annotations");
        writeAnnotationPhoto(photo);
        var regions = new JigsawImageService.AnnotationRegions(boardRegion(), looseRegion(), null);
        AtomicReference<Integer> count = new AtomicReference<>(16);
        JigsawImageService.RegionSelector selector = new JigsawImageService.RegionSelector() {
            @Override
            public JigsawImageService.AnnotationRegions select(JigsawImageService.AnnotationPreview preview,
                    java.util.Optional<JigsawImageService.AnnotationRegions> previous) {
                return regions;
            }

            @Override
            public boolean requiresPuzzlePieceCountConfirmation() {
                return true;
            }

            @Override
            public Integer confirmPuzzlePieceCount(Integer previousCount) {
                return count.get();
            }
        };
        var service = new JigsawImageService();
        var known = service.annotate(photo, output, selector);
        JsonNode saved = JSON.readTree(output.resolve("annotations.json").toFile());
        assertEquals(16, saved.path("boardTrace").path("progress").path("totalPieces").asInt());
        assertThrows(IllegalArgumentException.class,
                () -> service.annotateSavedWithGrid(photo, output, false, 3, 5));
        assertEquals(16, JSON.readTree(output.resolve("annotations.json").toFile())
                .path("confirmedPieceCount").asInt());
        count.set(null);
        var unknown = service.annotate(photo, output, selector);
        assertNotEquals(known.previewPath(), unknown.previewPath());
        saved = JSON.readTree(output.resolve("annotations.json").toFile());
        assertFalse(saved.has("confirmedPieceCount"));
        assertEquals(unknown.previewPath(), service.annotate(photo, output, selector).previewPath());
    }

    @Test
    void nominalCountIsSavedSeparatelyAndInvalidatesCacheWhenChanged(@TempDir Path directory) throws Exception {
        Path photo = directory.resolve("photo.png");
        Path output = directory.resolve("annotations");
        writeAnnotationPhoto(photo);
        var box = List.of(
                new JigsawImageService.AnnotationPoint(10, 20),
                new JigsawImageService.AnnotationPoint(30, 20),
                new JigsawImageService.AnnotationPoint(30, 45),
                new JigsawImageService.AnnotationPoint(10, 45));
        var regions = new JigsawImageService.AnnotationRegions(boardRegion(), looseRegion(), null, box);
        AtomicReference<Integer> count = new AtomicReference<>(15);
        AtomicReference<Integer> previousCount = new AtomicReference<>();
        JigsawImageService.RegionSelector selector = new JigsawImageService.RegionSelector() {
            @Override
            public JigsawImageService.AnnotationRegions select(JigsawImageService.AnnotationPreview preview,
                    java.util.Optional<JigsawImageService.AnnotationRegions> previous) {
                return regions;
            }

            @Override
            public boolean requiresPuzzlePieceCountConfirmation() {
                return true;
            }

            @Override
            public boolean puzzlePieceCountIsNominal() {
                return true;
            }

            @Override
            public boolean requiresBoxPieceCountPreview() {
                return true;
            }

            @Override
            public Integer confirmPuzzlePieceCount(Integer previous, JigsawImageService.AnnotationPreview preview) {
                if (previous == null) {
                    assertTrue(preview.png().length > 0);
                    assertEquals(21, preview.sourceWidth());
                } else {
                    assertNull(preview);
                }
                previousCount.set(previous);
                return count.get();
            }
        };
        var service = new JigsawImageService();
        var first = service.annotate(photo, output, selector);
        JsonNode saved = JSON.readTree(output.resolve("annotations.json").toFile());
        assertEquals(15, saved.path("nominalPieceCount").asInt());
        assertFalse(saved.has("confirmedPieceCount"));
        assertEquals(first.previewPath(), service.annotate(photo, output, selector).previewPath());
        assertEquals(15, previousCount.get());
        var corrected = service.annotateSavedWithGrid(photo, output, false, 3, 5);
        assertNotEquals(first.previewPath(), corrected.previewPath());
        saved = JSON.readTree(output.resolve("annotations.json").toFile());
        assertEquals(3, saved.path("boardTrace").path("progress").path("rows").asInt());
        assertEquals(5, saved.path("boardTrace").path("progress").path("columns").asInt());
        assertEquals(15, saved.path("nominalPieceCount").asInt());
        var options = new JigsawImageService.SolveOptions(null, false, true, 0.55, 0.01,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, false, new JigsawImageService.GridHint(null, 3, 5));
        var readiness = service.inspectReadiness(output, options);
        assertEquals(15, readiness.cells().size());
        assertTrue(readiness.cells().stream().allMatch(cell -> cell.row() < 3 && cell.column() < 5));
        assertEquals(corrected.previewPath(), service.annotateSavedWithGrid(photo, output, false, 3, 5).previewPath());
        byte[] published = Files.readAllBytes(output.resolve("annotations.json"));
        assertThrows(IllegalArgumentException.class, () -> service.annotateSavedWithGrid(photo, output, false, 58, 2));
        assertTrue(java.util.Arrays.equals(published, Files.readAllBytes(output.resolve("annotations.json"))));
        count.set(16);
        var changed = service.annotate(photo, output, selector);
        assertNotEquals(first.previewPath(), changed.previewPath());
        assertEquals(16, JSON.readTree(output.resolve("annotations.json").toFile()).path("nominalPieceCount").asInt());
        count.set(null);
        service.annotate(photo, output, selector);
        assertFalse(JSON.readTree(output.resolve("annotations.json").toFile()).has("nominalPieceCount"));
    }

    @Test
    void separatesAnnotationAlgorithmCachesAndRecordsTheActualMethod(@TempDir Path directory) throws Exception {
        Path photo = directory.resolve("photo.png");
        Path output = directory.resolve("annotations");
        writeAnnotationPhoto(photo);
        var selection = new JigsawImageService.AnnotationRegions(boardRegion(), looseRegion(), null);
        var service = new JigsawImageService();
        var auto = service.annotate(photo, output, (preview, previous) -> selection, false,
                JigsawImageService.AnnotationAlgorithm.AUTO);
        var annotations = JSON.readTree(output.resolve("annotations.json").toFile());
        assertEquals("auto", annotations.path("annotationAlgorithm").asText());
        assertTrue(List.of("warm-table", "threshold").contains(annotations.path("annotationMethod").asText()));
        var threshold = service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.THRESHOLD);
        assertFalse(auto.previewPath().equals(threshold.previewPath()));
        annotations = JSON.readTree(output.resolve("annotations.json").toFile());
        assertEquals("threshold", annotations.path("annotationAlgorithm").asText());
        assertEquals("threshold", annotations.path("annotationMethod").asText());
        assertEquals(threshold.previewPath(),
                service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.THRESHOLD)
                        .previewPath());
        var autoAgain = service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.AUTO);
        assertFalse(threshold.previewPath().equals(autoAgain.previewPath()));
        assertEquals("auto", JSON.readTree(output.resolve("annotations.json").toFile())
                .path("annotationAlgorithm").asText());
        var noBoard = service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.AUTO,
                JigsawImageService.BoardAnnotationAlgorithm.NONE);
        assertFalse(autoAgain.previewPath().equals(noBoard.previewPath()));
        assertEquals("none", JSON.readTree(output.resolve("annotations.json").toFile())
                .path("boardAnnotationAlgorithm").asText());
        assertEquals(noBoard.previewPath(), service.annotateSaved(photo, output, false,
                JigsawImageService.AnnotationAlgorithm.AUTO, JigsawImageService.BoardAnnotationAlgorithm.NONE)
                .previewPath());
        org.opencv.core.Core.setRNGSeed(0);
        var withBoard = service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.AUTO,
                JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD);
        assertFalse(noBoard.previewPath().equals(withBoard.previewPath()));
        var standard = JSON.readTree(output.resolve("annotations.json").toFile());
        Path standardArtifacts = output.resolve(standard.path("artifactDirectory").asText());
        byte[] standardGap = Files.readAllBytes(standardArtifacts.resolve("board-gap-outline.png"));
        org.opencv.core.Core.setRNGSeed(0);
        var experimental = service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.AUTO,
                JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD,
                JigsawImageService.BoardOutlineAlgorithm.INTERLOCK_PHOTO);
        assertFalse(withBoard.previewPath().equals(experimental.previewPath()));
        var actual = JSON.readTree(output.resolve("annotations.json").toFile());
        Path experimentalArtifacts = output.resolve(actual.path("artifactDirectory").asText());
        assertTrue(Files.isRegularFile(experimentalArtifacts.resolve("board-interlock-outlines.json")));
        assertEquals(standard.path("boardTrace"), actual.path("boardTrace"));
        org.junit.jupiter.api.Assertions.assertArrayEquals(standardGap,
                Files.readAllBytes(experimentalArtifacts.resolve("board-gap-outline.png")));
        assertEquals(experimental.previewPath(),
                service.annotateSaved(photo, output, false, JigsawImageService.AnnotationAlgorithm.AUTO,
                        JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD,
                        JigsawImageService.BoardOutlineAlgorithm.INTERLOCK_PHOTO).previewPath());
    }

    @Test
    void annotatesAndSolvesWithoutAReferenceAndReusesTheSavedChoice(@TempDir Path directory) throws Exception {
        Path photoPath = directory.resolve("photo.png");
        Path outputDirectory = directory.resolve("annotations");
        writeAnnotationPhoto(photoPath);
        var board = boardRegion();
        var loose = looseRegion();
        var selection = new JigsawImageService.AnnotationRegions(board, loose, null);
        var service = new JigsawImageService();
        var result = service.annotate(photoPath, outputDirectory, (image, previous) -> selection);
        JsonNode annotations = JSON.readTree(outputDirectory.resolve("annotations.json").toFile());
        assertTrue(annotations.path("referenceAvailable").isBoolean());
        assertFalse(annotations.path("referenceAvailable").asBoolean());
        assertTrue(annotations.path("referenceCorners").isNull());
        assertFalse(Files.exists(result.previewPath().getParent().resolve("reference-image.jpg")));

        var error = assertThrows(PuzzleNotReadyException.class,
                () -> service.solveWithoutPublishing(outputDirectory, JigsawImageService.SolveOptions.defaults()));
        assertTrue(error.readiness().issues().stream()
                .anyMatch(issue -> issue.code() == PuzzleReadiness.IssueCode.INVALID_GRID));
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
        Files.createDirectories(outputDirectory);
        writeAnnotationPhoto(photoPath);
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
        assertTrue(annotations.path("coordinateMetadata").isObject(),
                "Reprocessing legacy selections should publish persisted coordinate transforms.");
        assertTrue(Files.isRegularFile(result.previewPath()));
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
                    Files.write(photoPath, new byte[]{1}, java.nio.file.StandardOpenOption.APPEND);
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
