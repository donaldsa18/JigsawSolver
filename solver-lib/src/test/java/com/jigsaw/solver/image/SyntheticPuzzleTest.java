package com.jigsaw.solver.image;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyntheticPuzzleTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    @EnabledIfSystemProperty(named = "jigsaw.test.highResolution", matches = "true")
    void generatesMaximumResolutionScene(@TempDir Path directory) throws Exception {
        Path output = directory.resolve("large");
        SyntheticPuzzle.generate(output, new SyntheticPuzzle.Options(2, 2, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 48));
        Path artifacts = artifactDirectory(output);
        var truth = new ObjectMapper().readTree(artifacts.resolve("scene-ground-truth.json").toFile());
        assertEquals(8000, truth.path("width").asInt());
        assertEquals(6000, truth.path("height").asInt());
        try (var stream = javax.imageio.ImageIO.createImageInputStream(artifacts.resolve("scene.png").toFile())) {
            var reader = javax.imageio.ImageIO.getImageReaders(stream).next();
            try {
                reader.setInput(stream);
                assertEquals(8000, reader.getWidth(0));
                assertEquals(6000, reader.getHeight(0));
            } finally {
                reader.dispose();
            }
        }
    }

    @Test
    void sceneRecordsPhysicalTableConstructionAndPreservesReplay(@TempDir Path directory) throws Exception {
        Path first = directory.resolve("table-first");
        Path second = directory.resolve("table-repeat");
        var options = new SyntheticPuzzle.Options(3, 3, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1);
        var generated = SyntheticPuzzle.generate(first, options);
        Path firstRun = artifactDirectory(first);
        var truth = new ObjectMapper().readTree(firstRun.resolve("scene-ground-truth.json").toFile());
        var model = truth.path("tableModel");
        assertTrue(model.isObject(), "the selected construction must be saved for scene replay");
        assertTrue(model.path("heightCm").asDouble() >= 40 && model.path("heightCm").asDouble() <= 80);
        var table = truth.path("tablePlane");
        double ppc = 64 / 4.2;
        int depth = (int) Math.round(model.path("depthCm").asDouble() * ppc);
        int width = (int) Math.round(depth * model.path("widthCm").asDouble()
                / model.path("depthCm").asDouble());
        assertEquals(width, table.get(1).path("x").asInt() - table.get(0).path("x").asInt(),
                "rasterized physical width");
        assertEquals(depth, table.get(2).path("y").asInt() - table.get(1).path("y").asInt(),
                "rasterized physical depth");
        assertTrue(model.path("thicknessCm").asDouble() > 0);
        SyntheticPuzzle.generate(second, options);
        Path secondRun = artifactDirectory(second);
        for (String name : List.of("scene.png", "scene-ground-truth.json")) {
            assertEquals(-1, Files.mismatch(firstRun.resolve(name), secondRun.resolve(name)), name);
        }
        var clean = SyntheticPuzzle.generate(directory.resolve("table-clean"),
                new SyntheticPuzzle.Options(3, 3, 42, null, 50, false, SyntheticPuzzle.CutStyle.CLASSIC));
        assertEquals(clean, generated, "table selection must not consume the clean puzzle's random stream");
    }

    @Test
    void randomCutsAreSeededAndSelectAllConcreteStyles() {
        var selected = java.util.EnumSet.noneOf(SyntheticPuzzle.CutStyle.class);
        for (long seed = 0; seed < 128; seed++) {
            var style = SyntheticPuzzle.CutStyle.RANDOM.resolve(seed);
            assertFalse(style == SyntheticPuzzle.CutStyle.RANDOM);
            assertEquals(style, SyntheticPuzzle.CutStyle.RANDOM.resolve(seed));
            selected.add(style);
        }
        assertEquals(java.util.EnumSet.of(SyntheticPuzzle.CutStyle.CLASSIC,
                SyntheticPuzzle.CutStyle.JITTERED_GRID, SyntheticPuzzle.CutStyle.ROUNDED), selected);
    }

    @Test
    void retainsLegacyCutMetadata(@TempDir Path directory) throws Exception {
        Path legacy = directory.resolve("legacy");
        SyntheticPuzzle.generate(legacy, new SyntheticPuzzle.Options(2, 2, 42, null, 50, false,
                SyntheticPuzzle.CutStyle.ROUNDED));
        var json = new ObjectMapper();
        Path truth = artifactDirectory(legacy).resolve("ground-truth.json");
        var dataset = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(truth.toFile());
        dataset.remove("cutStyle");
        json.writeValue(truth.toFile(), dataset);
        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode) json
                .readTree(legacy.resolve("annotations.json").toFile());
        annotations.remove("cutStyle");
        json.writeValue(legacy.resolve("annotations.json").toFile(), annotations);
        assertEquals(SyntheticPuzzle.CutStyle.ROUNDED, SyntheticPuzzle.readGenerated(legacy).dataset().cutStyle());
    }

    @Test
    void generatedAnnotationsPersistBoardAndCanonicalCutoutTransforms(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("transforms");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 13, null, 50));
        var json = new ObjectMapper();
        var saved = json.readTree(puzzle.resolve("annotations.json").toFile());
        var coordinates = json.treeToValue(
                saved.path("coordinateMetadata"),
                com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateMetadata.class);
        assertEquals("rectified-board", coordinates.boardToWorkspace().sourceSpace());
        assertEquals(1, coordinates.boardToWorkspaceScale(), 1e-9);
        var piece = saved.path("pieceCandidates").get(0);
        var cutout = json.treeToValue(
                piece.path("canonicalToWorkspace"),
                CoordinateTransform.class);
        assertEquals("canonical-cutout", cutout.sourceSpace());
        assertEquals("rectified-workspace", cutout.targetSpace());
        assertTrue(cutout.targetWidth() > 0 && cutout.targetHeight() > 0);
        assertTrue(cutout.similarityScale() > 0);
    }

    @Test
    void publicTransformReadsPreviouslyPersistedJsonShape() throws Exception {
        var json = new ObjectMapper();
        var saved = json.readTree("""
                {"sourceSpace":"photo","targetSpace":"rectified-workspace","units":"pixel",
                 "sourceWidth":100,"sourceHeight":80,"targetWidth":50,"targetHeight":40,
                 "matrix":[0.5,0.0,2.0,0.0,0.5,3.0,0.0,0.0,1.0]}
                """);
        CoordinateTransform transform = json.treeToValue(saved, CoordinateTransform.class);
        assertEquals(7, transform.map(10, 0).x(), 1e-9);
        assertEquals(saved, json.valueToTree(transform));
    }

    @Test
    void touchingScenesHaveRepeatableUnoccludedSilhouetteContact(@TempDir Path directory) throws Exception {
        var options = new SyntheticPuzzle.Options(3, 3, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 3, SyntheticPuzzle.SceneArrangement.TOUCHING);
        Path first = directory.resolve("touching-first");
        Path second = directory.resolve("touching-second");
        SyntheticPuzzle.generate(first, options);
        SyntheticPuzzle.generate(second, options);
        Path firstRun = artifactDirectory(first);
        Path secondRun = artifactDirectory(second);
        for (String name : List.of("scene.png", "scene-ground-truth.json")) {
            assertTrue(java.util.Arrays.equals(Files.readAllBytes(firstRun.resolve(name)),
                    Files.readAllBytes(secondRun.resolve(name))));
        }
        var truth = new ObjectMapper().readTree(firstRun.resolve("scene-ground-truth.json").toFile());
        assertEquals("touching", truth.path("arrangement").asText());
        assertEquals(1, truth.path("contacts").size());
        var contact = truth.path("contacts").get(0);
        assertTrue(contact.path("adjacentPixelPairs").asInt() > 0);
        assertEquals(0, contact.path("overlapPixels").asInt());
        var pieces = truth.path("loosePieces");
        Rect table = polygonBounds(truth.path("tablePlane"));
        int width = table.x + table.width + 2;
        int height = table.y + table.height + 2;
        List<Mat> masks = new ArrayList<>();
        Mat overlap = new Mat();
        Mat dilated = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3));
        try {
            int firstIndex = -1;
            int secondIndex = -1;
            for (int i = 0; i < pieces.size(); i++) {
                var piece = pieces.get(i);
                assertProjected(piece.path("planePolygon"), piece.path("polygon"), truth.path("planeToPhoto"));
                masks.add(polygonMask(piece.path("planePolygon"), width, height));
                if (piece.path("id").asText().equals(contact.path("firstPieceId").asText())) {
                    firstIndex = i;
                }
                if (piece.path("id").asText().equals(contact.path("secondPieceId").asText())) {
                    secondIndex = i;
                }
            }
            assertTrue(firstIndex >= 0 && secondIndex >= 0 && firstIndex != secondIndex);
            for (int i = 0; i < masks.size(); i++) {
                for (int j = i + 1; j < masks.size(); j++) {
                    Core.bitwise_and(masks.get(i), masks.get(j), overlap);
                    assertEquals(0, Core.countNonZero(overlap), "loose pieces must not overlap");
                }
            }
            Imgproc.dilate(masks.get(firstIndex), dilated, kernel);
            Core.bitwise_and(dilated, masks.get(secondIndex), overlap);
            assertTrue(Core.countNonZero(overlap) > 0, "silhouettes must actually touch");
            var a = contact.path("firstPlanePixel");
            var b = contact.path("secondPlanePixel");
            assertEquals(1, Math.abs(a.path("x").asInt() - b.path("x").asInt())
                    + Math.abs(a.path("y").asInt() - b.path("y").asInt()));
            assertTrue(masks.get(firstIndex).get(a.path("y").asInt(), a.path("x").asInt())[0] > 0);
            assertTrue(masks.get(secondIndex).get(b.path("y").asInt(), b.path("x").asInt())[0] > 0);
            for (String obstacle : List.of("boardPlane", "paperPlane")) {
                Mat mask = polygonMask(truth.path(obstacle), width, height);
                try {
                    for (Mat piece : masks) {
                        Core.bitwise_and(piece, mask, overlap);
                        assertEquals(0, Core.countNonZero(overlap), "loose pieces must clear " + obstacle);
                    }
                } finally {
                    mask.release();
                }
            }
        } finally {
            masks.forEach(Mat::release);
            overlap.release();
            dilated.release();
            kernel.release();
        }
        assertDeskGeometry(truth);
    }

    private static Mat polygonMask(com.fasterxml.jackson.databind.JsonNode polygon, int width, int height) {
        Mat mask = Mat.zeros(height, width, CvType.CV_8UC1);
        MatOfPoint points = new MatOfPoint();
        List<Point> values = new ArrayList<>();
        for (var point : polygon) {
            values.add(new Point(point.path("x").asInt(), point.path("y").asInt()));
        }
        points.fromList(values);
        try {
            Imgproc.fillPoly(mask, List.of(points), new Scalar(255));
            return mask;
        } finally {
            points.release();
        }
    }

    @Test
    void clusteredScenesPreserveFullTruthAndBoundOcclusion(@TempDir Path directory) throws Exception {
        var arrangement = SyntheticPuzzle.SceneArrangement.fromCliName("clustered");
        var options = new SyntheticPuzzle.Options(4, 4, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1, arrangement);
        Path first = directory.resolve("cluster-first");
        Path second = directory.resolve("cluster-second");
        SyntheticPuzzle.generate(first, options);
        SyntheticPuzzle.generate(second, options);
        for (String name : List.of("scene.png", "scene-ground-truth.json")) {
            assertTrue(java.util.Arrays.equals(Files.readAllBytes(artifactDirectory(first).resolve(name)),
                    Files.readAllBytes(artifactDirectory(second).resolve(name))));
        }
        var truth = new ObjectMapper().readTree(artifactDirectory(first).resolve("scene-ground-truth.json").toFile());
        assertEquals("clustered", truth.path("arrangement").asText());
        assertTrue(truth.path("clusters").size() > 0);
        var grouped = new HashSet<String>();
        for (var group : truth.path("clusters")) {
            assertTrue(group.size() >= 2 && group.size() <= 4);
            for (var id : group) {
                assertTrue(grouped.add(id.asText()));
            }
        }
        assertTrue(grouped.size() >= truth.path("loosePieces").size() / 2);
        assertEquals(8, truth.path("loosePieces").size());
        assertEquals(8, truth.path("occlusions").size());
        Rect table = polygonBounds(truth.path("tablePlane"));
        List<Mat> masks = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        Mat intersection = new Mat();
        Mat dilated = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(3, 3));
        Mat covered = Mat.zeros(table.y + table.height + 2, table.x + table.width + 2, CvType.CV_8UC1);
        boolean hasOverlap = false;
        try {
            for (var piece : truth.path("loosePieces")) {
                ids.add(piece.path("id").asText());
                assertProjected(piece.path("planePolygon"), piece.path("polygon"), truth.path("planeToPhoto"));
                masks.add(polygonMask(piece.path("planePolygon"), covered.cols(), covered.rows()));
            }
            for (var group : truth.path("clusters")) {
                for (int member = 1; member < group.size(); member++) {
                    boolean connected = false;
                    for (int previous = 0; previous < member; previous++) {
                        Imgproc.dilate(masks.get(ids.indexOf(group.get(previous).asText())), dilated, kernel);
                        Core.bitwise_and(dilated, masks.get(ids.indexOf(group.get(member).asText())), intersection);
                        connected |= Core.countNonZero(intersection) > 0;
                    }
                    assertTrue(connected, "clumps must connect through real silhouette contact or overlap");
                }
            }
            for (int i = masks.size() - 1; i >= 0; i--) {
                var evidence = truth.path("occlusions").get(i);
                assertEquals(truth.path("loosePieces").get(i).path("id"), evidence.path("pieceId"));
                assertEquals(i, evidence.path("drawOrder").asInt());
                int area = Core.countNonZero(masks.get(i));
                Core.bitwise_and(masks.get(i), covered, intersection);
                int hidden = Core.countNonZero(intersection);
                assertEquals(area, evidence.path("fullAreaPixels").asInt());
                assertEquals(hidden, evidence.path("occludedPixels").asInt());
                assertEquals(area - hidden, evidence.path("visiblePixels").asInt());
                assertTrue(hidden <= area * 0.15, "at least 85% of every full silhouette stays visible");
                hasOverlap |= hidden > 0;
                for (var id : evidence.path("occludingPieceIds")) {
                    boolean later = false;
                    for (int j = i + 1; j < masks.size(); j++) {
                        later |= id.equals(truth.path("loosePieces").get(j).path("id"));
                    }
                    assertTrue(later, "only later-drawn pieces can occlude");
                }
                Core.bitwise_or(covered, masks.get(i), covered);
            }
            assertTrue(hasOverlap, "natural scatter includes a few mild overlaps");
            for (String obstacle : List.of("boardPlane", "paperPlane")) {
                Mat mask = polygonMask(truth.path(obstacle), covered.cols(), covered.rows());
                try {
                    Core.bitwise_and(mask, covered, intersection);
                    assertEquals(0, Core.countNonZero(intersection));
                } finally {
                    mask.release();
                }
            }
        } finally {
            masks.forEach(Mat::release);
            intersection.release();
            dilated.release();
            kernel.release();
            covered.release();
        }
    }

    @Test
    void clusteredInputErrorsAreExplicit(@TempDir Path directory) {
        var arrangement = SyntheticPuzzle.SceneArrangement.fromCliName("clustered");
        assertThrows(IllegalArgumentException.class, () -> SyntheticPuzzle.SceneArrangement.fromCliName("scatter"));
        assertThrows(IllegalArgumentException.class, () -> new SyntheticPuzzle.Options(2, 2, 42, null, 50, false,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1, arrangement));
        for (int completion : List.of(75, 100)) {
            assertThrows(IOException.class, () -> SyntheticPuzzle.generate(directory.resolve("invalid-" + completion),
                    new SyntheticPuzzle.Options(2, 2, 42, null, completion, true,
                            SyntheticPuzzle.CutStyle.CLASSIC, 0.1, arrangement)));
        }
    }
    @Test
    void spacedDefaultAndTouchingInputValidation(@TempDir Path directory) throws Exception {
        var implicit = new SyntheticPuzzle.Options(2, 2, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1);
        var explicit = new SyntheticPuzzle.Options(2, 2, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1, SyntheticPuzzle.SceneArrangement.SPACED);
        assertEquals(SyntheticPuzzle.SceneArrangement.SPACED, implicit.sceneArrangement());
        Path first = directory.resolve("default");
        Path second = directory.resolve("spaced");
        SyntheticPuzzle.generate(first, implicit);
        SyntheticPuzzle.generate(second, explicit);
        for (String name : List.of("scene.png", "scene-ground-truth.json")) {
            assertTrue(java.util.Arrays.equals(Files.readAllBytes(artifactDirectory(first).resolve(name)),
                    Files.readAllBytes(artifactDirectory(second).resolve(name))));
        }
        var truth = new ObjectMapper().readTree(artifactDirectory(first).resolve("scene-ground-truth.json").toFile());
        assertFalse(truth.has("arrangement"));
        assertFalse(truth.has("contacts"));
        assertThrows(IllegalArgumentException.class, () -> new SyntheticPuzzle.Options(2, 2, 1, null, 50, false,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1, SyntheticPuzzle.SceneArrangement.TOUCHING));
        for (int completion : List.of(75, 100)) {
            var options = new SyntheticPuzzle.Options(2, 2, 1, null, completion, true,
                    SyntheticPuzzle.CutStyle.CLASSIC, 0.1, SyntheticPuzzle.SceneArrangement.TOUCHING);
            assertThrows(IOException.class, () -> SyntheticPuzzle.generate(directory.resolve("invalid-" + completion),
                    options));
        }
    }

    @Test
    void clusteredArrangementRetainsExplicitBoardPiecesAndOracle(@TempDir Path directory) throws Exception {
        Path spaced = directory.resolve("board-spaced");
        Path clustered = directory.resolve("board-clustered");
        for (Path output : List.of(spaced, clustered)) {
            SyntheticPuzzle.generate(output, new SyntheticPuzzle.Options(8, 8, 42, null, 50, true,
                    SyntheticPuzzle.CutStyle.CLASSIC, 0.1, output.equals(spaced)
                            ? SyntheticPuzzle.SceneArrangement.SPACED
                            : SyntheticPuzzle.SceneArrangement.CLUSTERED,
                    true));
        }
        assertEquals(new ObjectMapper().readTree(artifactDirectory(spaced).resolve("ground-truth.json").toFile()),
                new ObjectMapper().readTree(artifactDirectory(clustered).resolve("ground-truth.json").toFile()));
        var before = new ObjectMapper().readTree(artifactDirectory(spaced).resolve("scene-ground-truth.json").toFile());
        var after = new ObjectMapper()
                .readTree(artifactDirectory(clustered).resolve("scene-ground-truth.json").toFile());
        Rect board = polygonBounds(before.path("boardPlane"));
        int boardPieces = 0;
        for (int i = 0; i < before.path("loosePieces").size(); i++) {
            if (contains(board, polygonBounds(before.path("loosePieces").get(i).path("planePolygon")))) {
                boardPieces++;
                assertEquals(before.path("loosePieces").get(i), after.path("loosePieces").get(i));
                assertEquals(0, after.path("occlusions").get(i).path("occludedPixels").asInt());
            }
        }
        assertTrue(boardPieces > 0);
        assertEquals(before.path("placedPieces"), after.path("placedPieces"));
    }

    @Test
    void sceneProvidesRepeatablePhotoSpaceGroundTruth(@TempDir Path directory) throws Exception {
        Path first = directory.resolve("first");
        Path second = directory.resolve("second");
        var options = boxScene(3, 3, 42, null, 50);
        SyntheticPuzzle.generate(first, options);
        SyntheticPuzzle.generate(second, options);
        Path firstRun = artifactDirectory(first);
        Path secondRun = artifactDirectory(second);
        assertTrue(java.util.Arrays.equals(Files.readAllBytes(firstRun.resolve("scene.png")),
                Files.readAllBytes(secondRun.resolve("scene.png"))));
        assertTrue(java.util.Arrays.equals(Files.readAllBytes(firstRun.resolve("scene-ground-truth.json")),
                Files.readAllBytes(secondRun.resolve("scene-ground-truth.json"))));
        var truth = new ObjectMapper().readTree(firstRun.resolve("scene-ground-truth.json").toFile());
        assertEquals(4000, truth.path("width").asInt());
        assertEquals(3000, truth.path("height").asInt());
        assertEquals(4, truth.path("board").size());
        assertEquals(4, truth.path("reference").size());
        assertEquals(4, truth.path("loosePieceRegion").size());
        assertEquals(4, truth.path("loosePieces").size());
        assertEquals(5, truth.path("placedPieces").size());
        assertTrue(truth.path("loosePieces").get(0).path("polygon").size() >= 4);
        assertProjected(truth.path("boardPlane"), truth.path("board"), truth.path("planeToPhoto"));
        assertProjected(truth.path("tablePlane"), truth.path("table"), truth.path("planeToPhoto"));
        assertEquals(2, truth.path("formatVersion").asInt());
        assertProjected(truth.path("referencePlane"), truth.path("reference"), truth.path("boxTopToPhoto"));
        assertProjected(truth.path("paperPlane"), truth.path("paper"), truth.path("boxTopToPhoto"));
        assertProjected(truth.path("paperPlane"), truth.path("boxBase"), truth.path("planeToPhoto"));
        assertTrue(truth.path("boxHeight").asInt() > 0);
        assertFalse(truth.path("planeToPhoto").equals(truth.path("boxTopToPhoto")));
        assertBoxCamera(truth);
        assertDeskGeometry(truth);
        assertProjected(truth.path("loosePieceRegionPlane"), truth.path("loosePieceRegion"),
                truth.path("planeToPhoto"));
        for (String group : new String[]{"loosePieces", "placedPieces"}) {
            for (var piece : truth.path(group)) {
                assertProjected(piece.path("planePolygon"), piece.path("polygon"), truth.path("planeToPhoto"));
            }
        }
        var transform = truth.path("planeToPhoto");
        double width = truth.path("tablePlane").get(1).path("x").asDouble();
        double height = truth.path("tablePlane").get(2).path("y").asDouble();
        double farWidth = projectX(transform, width * 0.6, height * 0.2)
                - projectX(transform, width * 0.4, height * 0.2);
        double nearWidth = projectX(transform, width * 0.6, height * 0.8)
                - projectX(transform, width * 0.4, height * 0.8);
        assertTrue(nearWidth > farWidth * 1.05);
        double leftConvergence = projectX(transform, width * 0.1, height * 0.8)
                - projectX(transform, width * 0.1, height * 0.2);
        double rightConvergence = projectX(transform, width * 0.9, height * 0.8)
                - projectX(transform, width * 0.9, height * 0.2);
        assertTrue(leftConvergence < 0 && rightConvergence > 0);
        int topWidth = truth.path("board").get(1).path("x").asInt()
                - truth.path("board").get(0).path("x").asInt();
        int bottomWidth = truth.path("board").get(2).path("x").asInt()
                - truth.path("board").get(3).path("x").asInt();
        assertTrue(bottomWidth > topWidth);
        Mat photo = Imgcodecs.imread(firstRun.resolve("scene.png").toString());
        try {
            assertEquals(truth.path("width").asInt(), photo.cols());
            assertEquals(truth.path("height").asInt(), photo.rows());
            for (String name : new String[]{"table", "board", "reference", "paper", "boxBase", "loosePieceRegion"}) {
                assertInPhoto(truth.path(name), photo);
            }
            for (String group : new String[]{"loosePieces", "placedPieces"}) {
                for (var piece : truth.path(group)) {
                    assertInPhoto(piece.path("polygon"), photo);
                }
            }
            var table = truth.path("table");
            assertTrue(table.get(2).path("x").asInt() - table.get(3).path("x").asInt() > table.get(1).path("x").asInt()
                    - table.get(0).path("x").asInt());
        } finally {
            photo.release();
        }

        assertTrue(Files.exists(firstRun.resolve("ground-truth.json")));
        assertTrue(Files.exists(first.resolve("annotations.json")));
    }

    private static void assertInPhoto(com.fasterxml.jackson.databind.JsonNode points, Mat photo) {
        for (var point : points) {
            assertTrue(point.path("x").asInt() >= 0 && point.path("x").asInt() < photo.cols());
            assertTrue(point.path("y").asInt() >= 0 && point.path("y").asInt() < photo.rows());
        }
    }

    private static void assertDeskGeometry(com.fasterxml.jackson.databind.JsonNode truth) {
        var table = truth.path("tablePlane");
        int deskWidth = table.get(1).path("x").asInt() - table.get(0).path("x").asInt();
        int deskDepth = table.get(2).path("y").asInt() - table.get(1).path("y").asInt();
        var model = truth.path("tableModel");
        assertEquals(model.path("widthCm").asDouble() / model.path("depthCm").asDouble(),
                (double) deskWidth / deskDepth, 0.002, "selected table proportions");
        Rect desk = polygonBounds(table);
        Rect workspace = polygonBounds(truth.path("loosePieceRegionPlane"));
        Rect box = polygonBounds(truth.path("paperPlane"));
        assertTrue(contains(desk, workspace));
        assertTrue(contains(desk, box));
        var image = truth.path("referencePlane");
        var board = truth.path("boardPlane");
        int iw = image.get(1).path("x").asInt() - image.get(0).path("x").asInt();
        int ih = image.get(2).path("y").asInt() - image.get(1).path("y").asInt();
        int bw = board.get(1).path("x").asInt() - board.get(0).path("x").asInt();
        int bh = board.get(2).path("y").asInt() - board.get(1).path("y").asInt();
        assertTrue(Math.abs((long) iw * bh - (long) ih * bw) <= (long) bw + bh,
                "reference aspect ratio differs only by pixel rounding");

        var top = truth.path("paper");
        var base = truth.path("boxBase");
        List<MatOfPoint2f> covered = new ArrayList<>(List.of(polygon(top)));
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4;
            covered.add(new MatOfPoint2f(point(top.get(i)), point(top.get(j)), point(base.get(j)),
                    point(base.get(i))));
        }
        try {
            for (var piece : truth.path("loosePieces")) {
                for (var vertex : piece.path("polygon")) {
                    for (MatOfPoint2f area : covered) {
                        assertTrue(Imgproc.pointPolygonTest(area, point(vertex), false) < 0,
                                "loose piece clear of the box");
                    }
                }
            }
        } finally {
            covered.forEach(Mat::release);
        }
    }

    private static MatOfPoint2f polygon(com.fasterxml.jackson.databind.JsonNode points) {
        List<Point> values = new ArrayList<>();
        points.forEach(item -> values.add(point(item)));
        return new MatOfPoint2f(values.toArray(Point[]::new));
    }

    private static Point point(com.fasterxml.jackson.databind.JsonNode point) {
        return new Point(point.path("x").asDouble(), point.path("y").asDouble());
    }

    @Test
    void rotatedLoosePiecesStayInOnePart(@TempDir Path directory) throws IOException {
        Path puzzle = directory.resolve("puzzle");
        // Without the cleanup, this seed leaves stray pixels on several rotated pieces.
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(31, 33, 2, null, null, false,
                SyntheticPuzzle.CutStyle.JITTERED_GRID));
        try (var files = Files.list(artifactDirectory(puzzle).resolve("pieces"))) {
            for (Path file : files.toList()) {
                Mat piece = Imgcodecs.imread(file.toString(), Imgcodecs.IMREAD_UNCHANGED);
                Mat alpha = new Mat();
                Mat labels = new Mat();
                try {
                    Core.extractChannel(piece, alpha, 3);
                    assertEquals(2, Imgproc.connectedComponents(alpha, labels), file.toString());
                } finally {
                    piece.release();
                    alpha.release();
                    labels.release();
                }
            }
        }
    }

    @Test
    void rectangularScenesKeepBoxAndTableInOneCamera(@TempDir Path directory) throws Exception {
        for (int[] shape : new int[][]{{2, 8}, {8, 2}}) {
            for (int completion : new int[]{0, 100}) {
                Path puzzle = directory.resolve(shape[0] + "-" + shape[1] + "-" + completion);
                SyntheticPuzzle.generate(puzzle, boxScene(shape[0], shape[1], 42, null, completion));
                Path run = artifactDirectory(puzzle);
                var truth = new ObjectMapper().readTree(run.resolve("scene-ground-truth.json").toFile());
                assertBoxCamera(truth);
                assertDeskGeometry(truth);
                Mat photo = Imgcodecs.imread(run.resolve("scene.png").toString());
                try {
                    for (String polygon : List.of("table", "board", "reference", "paper", "boxBase",
                            "loosePieceRegion")) {
                        assertInPhoto(truth.path(polygon), photo);
                    }
                    for (String group : List.of("loosePieces", "placedPieces")) {
                        for (var piece : truth.path(group)) {
                            assertInPhoto(piece.path("polygon"), photo);
                            assertProjected(piece.path("planePolygon"), piece.path("polygon"),
                                    truth.path("planeToPhoto"));
                        }
                    }
                    assertProjected(truth.path("paperPlane"), truth.path("boxBase"), truth.path("planeToPhoto"));
                    assertProjected(truth.path("paperPlane"), truth.path("paper"), truth.path("boxTopToPhoto"));
                } finally {
                    photo.release();
                }
            }
        }
    }

    @Test
    void sceneShowsBoxAroundSmallerImageAndSeamsInsideBoard(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("art.png");
        Mat solid = new Mat(128, 128, CvType.CV_8UC3, new Scalar(80, 140, 200));
        try {
            assertTrue(Imgcodecs.imwrite(artwork.toString(), solid));
        } finally {
            solid.release();
        }
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, boxScene(2, 2, 42, artwork, 100));
        Path run = artifactDirectory(puzzle);
        var truth = new ObjectMapper().readTree(run.resolve("scene-ground-truth.json").toFile());
        var paper = truth.path("paperPlane");
        var reference = truth.path("referencePlane");
        var board = truth.path("boardPlane");
        assertProjected(paper, truth.path("paper"), truth.path("boxTopToPhoto"));
        assertTrue(polygonBounds(reference).width < polygonBounds(board).width * 0.7);
        assertTrue(polygonBounds(reference).height < polygonBounds(board).height * 0.7);
        assertTrue(paper.get(0).path("x").asInt() < reference.get(0).path("x").asInt());
        assertTrue(paper.get(0).path("y").asInt() < reference.get(0).path("y").asInt());
        assertTrue(paper.get(2).path("x").asInt() > reference.get(2).path("x").asInt());
        assertTrue(paper.get(2).path("y").asInt() > reference.get(2).path("y").asInt());
        for (String polygon : List.of("reference", "paper")) {
            for (var point : truth.path(polygon)) {
                assertTrue(point.path("x").asInt() >= 0 && point.path("x").asInt() < truth.path("width").asInt());
                assertTrue(point.path("y").asInt() >= 0 && point.path("y").asInt() < truth.path("height").asInt());
            }
        }

        Mat photo = Imgcodecs.imread(run.resolve("scene.png").toString());
        Mat transform = new Mat(3, 3, CvType.CV_64F);
        Mat plane = new Mat();
        try {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    transform.put(row, col, truth.path("boxTopToPhoto").get(row).get(col).asDouble());
                }
            }
            Rect tableBounds = polygonBounds(truth.path("tablePlane"));
            Size planeSize = new Size(tableBounds.x + tableBounds.width, tableBounds.y + tableBounds.height);
            Imgproc.warpPerspective(photo, plane, transform, planeSize,
                    Imgproc.INTER_LINEAR | Imgproc.WARP_INVERSE_MAP);
            int ix = reference.get(0).path("x").asInt() + 4;
            int iy = reference.get(0).path("y").asInt() + 4;
            double[] printedArtwork = plane.get(iy, ix);
            assertTrue(printedArtwork[0] < 130, "artwork begins inside annotated image");
            assertTrue(Math.abs(printedArtwork[1] - printedArtwork[2]) > 30,
                    "printed artwork remains inside its reference bounds");
            Rect imageBounds = polygonBounds(reference);
            int midX = imageBounds.x + imageBounds.width / 2;
            int midY = imageBounds.y + imageBounds.height / 2;
            for (int[] sample : new int[][]{
                    {imageBounds.x + 3, midY}, {imageBounds.x + imageBounds.width - 3, midY},
                    {midX, imageBounds.y + 3}, {midX, imageBounds.y + imageBounds.height - 3}}) {
                assertTrue(plane.get(sample[1], sample[0])[0] < 130, "inside printed image");
            }
            for (int[] sample : new int[][]{
                    {imageBounds.x - 2, midY}, {imageBounds.x + imageBounds.width + 1, midY},
                    {midX, imageBounds.y - 2}, {midX, imageBounds.y + imageBounds.height + 1}}) {
                assertTrue(plane.get(sample[1], sample[0])[0] < 75,
                        "border outside reference image at " + sample[0] + "," + sample[1]
                                + ": " + plane.get(sample[1], sample[0])[0]);
            }
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    transform.put(row, col, truth.path("planeToPhoto").get(row).get(col).asDouble());
                }
            }
            Imgproc.warpPerspective(photo, plane, transform, planeSize,
                    Imgproc.INTER_LINEAR | Imgproc.WARP_INVERSE_MAP);
            int bx = board.get(0).path("x").asInt();
            int by = board.get(0).path("y").asInt();
            int scale = (board.get(1).path("x").asInt() - bx) / 128;
            int darkPixels = 0;
            for (int y = by + 8 * scale; y < by + 120 * scale; y++) {
                for (int x = bx + 8 * scale; x < bx + 120 * scale; x++) {
                    if (plane.get(y, x)[0] < 82) {
                        darkPixels++;
                    }
                }
            }
            assertTrue(darkPixels > 50 * scale * scale && darkPixels < 1500 * scale * scale,
                    "thin visible seams: " + darkPixels);
            assertTrue(plane.get(by + 24 * scale, bx + 24 * scale)[0] > 75, "unaffected piece face");
        } finally {
            photo.release();
            transform.release();
            plane.release();
        }
    }

    @Test
    void referenceArtworkStaysInsideInsetBoundsAcrossSeeds(@TempDir Path directory) throws Exception {
        Path orange = directory.resolve("orange.png");
        Path blue = directory.resolve("blue.png");
        Mat first = new Mat(128, 128, CvType.CV_8UC3, new Scalar(80, 140, 200));
        Mat second = new Mat(128, 128, CvType.CV_8UC3, new Scalar(200, 140, 80));
        try {
            assertTrue(Imgcodecs.imwrite(orange.toString(), first));
            assertTrue(Imgcodecs.imwrite(blue.toString(), second));
        } finally {
            first.release();
            second.release();
        }

        for (long seed : new long[]{5235602387639883825L, 42, 123, 2026}) {
            Path orangeScene = directory.resolve("orange-" + seed);
            SyntheticPuzzle.generate(orangeScene, boxScene(2, 2, seed, orange, 100));
            Path blueScene = directory.resolve("blue-" + seed);
            SyntheticPuzzle.generate(blueScene, boxScene(2, 2, seed, blue, 100));

            double[][] expected = referenceSamples(artifactDirectory(orangeScene));
            double[][] actual = referenceSamples(artifactDirectory(blueScene));

            for (int side = 0; side < 2; side++) {
                assertArrayEquals(expected[side], actual[side], 12,
                        "lid outside the inset reference depends on the artwork at seed " + seed);
            }
            assertTrue(expected[2][2] - expected[2][0] > 30 && actual[2][0] - actual[2][2] > 30,
                    "artwork remains inside the inset reference at seed " + seed);
        }
    }

    /** Lid pixels left and right of the reference, then the centre of the printed artwork. */
    private static double[][] referenceSamples(Path run) throws Exception {
        var truth = new ObjectMapper().readTree(run.resolve("scene-ground-truth.json").toFile());
        assertProjected(truth.path("referencePlane"), truth.path("reference"), truth.path("boxTopToPhoto"));
        var paper = truth.path("paperPlane");
        var reference = truth.path("referencePlane");
        Mat photo = Imgcodecs.imread(run.resolve("scene.png").toString());
        Mat transform = new Mat(3, 3, CvType.CV_64F);
        Mat plane = new Mat();
        try {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) {
                    transform.put(row, col, truth.path("boxTopToPhoto").get(row).get(col).asDouble());
                }
            }
            Rect tableBounds = polygonBounds(truth.path("tablePlane"));
            Size planeSize = new Size(tableBounds.x + tableBounds.width, tableBounds.y + tableBounds.height);
            Imgproc.warpPerspective(photo, plane, transform, planeSize,
                    Imgproc.INTER_LINEAR | Imgproc.WARP_INVERSE_MAP);

            int y = (reference.get(0).path("y").asInt() + reference.get(2).path("y").asInt()) / 2;
            int leftX = (paper.get(0).path("x").asInt() + reference.get(0).path("x").asInt()) / 2;
            int rightX = (paper.get(1).path("x").asInt() + reference.get(1).path("x").asInt()) / 2;
            int x = (reference.get(0).path("x").asInt() + reference.get(2).path("x").asInt()) / 2;
            return new double[][]{plane.get(y, leftX), plane.get(y, rightX), plane.get(y, x)};
        } finally {
            photo.release();
            transform.release();
            plane.release();
        }
    }

    private static double projectX(com.fasterxml.jackson.databind.JsonNode matrix, double x, double y) {
        return (matrix.get(0).get(0).asDouble() * x + matrix.get(0).get(1).asDouble() * y
                + matrix.get(0).get(2).asDouble())
                / (matrix.get(2).get(0).asDouble() * x + matrix.get(2).get(1).asDouble() * y
                        + matrix.get(2).get(2).asDouble());
    }

    /** Both planes share intrinsics and roll, while height changes pinhole perspective depth. */
    private static void assertBoxCamera(com.fasterxml.jackson.databind.JsonNode truth) {
        var plane = truth.path("planeToPhoto");
        var top = truth.path("boxTopToPhoto");
        double scale = plane.get(0).get(0).asDouble();
        double topScale = top.get(0).get(0).asDouble();
        assertTrue(Math.abs(plane.get(1).get(0).asDouble() / scale) <= Math.tan(Math.toRadians(1.5)));
        assertEquals(0, plane.get(2).get(0).asDouble(), 1e-12, "no yaw");
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 2; column++) {
                assertEquals(plane.get(row).get(column).asDouble() / scale,
                        top.get(row).get(column).asDouble() / topScale, 1e-12);
            }
        }
        assertTrue(topScale > scale, "elevated box is closer to the camera");
        for (int corner = 0; corner < 4; corner++) {
            assertTrue(truth.path("paper").get(corner).path("y").asInt() < truth.path("boxBase").get(corner).path("y")
                    .asInt(), "box top rises above its footprint");
        }
    }

    private static void assertProjected(com.fasterxml.jackson.databind.JsonNode plane,
            com.fasterxml.jackson.databind.JsonNode photo, com.fasterxml.jackson.databind.JsonNode matrix) {
        assertEquals(plane.size(), photo.size());
        for (int i = 0; i < plane.size(); i++) {
            double x = plane.get(i).path("x").asDouble();
            double y = plane.get(i).path("y").asDouble();
            double denominator = matrix.get(2).get(0).asDouble() * x
                    + matrix.get(2).get(1).asDouble() * y + matrix.get(2).get(2).asDouble();
            double projectedX = (matrix.get(0).get(0).asDouble() * x
                    + matrix.get(0).get(1).asDouble() * y + matrix.get(0).get(2).asDouble()) / denominator;
            double projectedY = (matrix.get(1).get(0).asDouble() * x
                    + matrix.get(1).get(1).asDouble() * y + matrix.get(1).get(2).asDouble()) / denominator;
            assertEquals(projectedX, photo.get(i).path("x").asInt(), 0.51);
            assertEquals(projectedY, photo.get(i).path("y").asInt(), 0.51);
        }
    }

    @Test
    void sceneEvaluationCountsMissesAndFalseDetections(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 42, null, 50, true));
        Path run = artifactDirectory(puzzle);
        Path truthFile = run.resolve("scene-ground-truth.json");
        var json = new ObjectMapper();
        var truth = json.readTree(truthFile.toFile());
        var annotation = json.createObjectNode();
        annotation.put("photo", run.resolve("scene.png").toString());
        annotation.put("imageWidth", truth.path("width").asInt());
        annotation.put("imageHeight", truth.path("height").asInt());
        annotation.set("board", truth.path("board"));
        var pieces = annotation.putArray("pieceCandidates");
        for (int i = 0; i < 3; i++) {
            pieces.addObject().put("id", "detected-" + i)
                    .set("polygon", truth.path("loosePieces").get(i).path("polygon"));
        }
        pieces.addObject().put("id", "false-positive")
                .set("polygon", truth.path("placedPieces").get(0).path("polygon"));
        Path annotationFile = directory.resolve("annotations.json");
        json.writeValue(annotationFile.toFile(), annotation);
        var result = SyntheticPuzzle.evaluateScene(truthFile, annotationFile);
        assertEquals(4, result.expectedPieces());
        assertEquals(4, result.detectedPieces());
        assertEquals(3, result.matchedPieces());
        assertEquals(0.75, result.precision());
        assertEquals(0.75, result.recall());
        assertEquals(0, result.meanBoardCornerErrorPixels(), 0.0001);
        assertEquals(1, result.meanMatchedIntersectionOverUnion(), 0.0001);
        var detailed = SyntheticPuzzle.evaluateSceneDetailed(truthFile, annotationFile);
        assertEquals(3, detailed.detectedToExpected().size());
        assertEquals(1, detailed.missedPieceIds().size());
        assertEquals(List.of("false-positive"), detailed.extraDetectionIds());
        assertEquals(0.5, detailed.matchIouThreshold());
        assertEquals(2, detailed.boundaryTolerancePixels());
        assertEquals(1, detailed.boundaryF1());
        assertEquals(3, detailed.matches().size());
        for (var match : detailed.matches()) {
            assertEquals(detailed.detectedToExpected().get(match.detectedId()), match.expectedId());
            assertEquals(1, match.intersectionOverUnion(), 0.0001);
            assertEquals(1, match.boundaryF1(), 0.0001);
        }

        var distorted = (com.fasterxml.jackson.databind.node.ArrayNode) pieces.get(0).path("polygon");
        double centerX = 0;
        double centerY = 0;
        for (var point : distorted) {
            centerX += point.path("x").asDouble();
            centerY += point.path("y").asDouble();
        }
        centerX /= distorted.size();
        centerY /= distorted.size();
        for (var point : distorted) {
            var coordinates = (com.fasterxml.jackson.databind.node.ObjectNode) point;
            coordinates.put("x", (int) Math.round(centerX + 0.85 * (point.path("x").asDouble() - centerX)));
            coordinates.put("y", (int) Math.round(centerY + 0.85 * (point.path("y").asDouble() - centerY)));
        }
        json.writeValue(annotationFile.toFile(), annotation);
        var ranked = SyntheticPuzzle.evaluateSceneDetailed(truthFile, annotationFile);
        assertEquals("detected-0", ranked.matches().get(0).detectedId());
        assertTrue(ranked.matches().get(0).intersectionOverUnion() < 1);
        assertTrue(ranked.matches().get(0).intersectionOverUnion() >= 0.5);

        var expectedRectangles = ((com.fasterxml.jackson.databind.node.ObjectNode) truth).putArray("loosePieces");
        var expectedPolygon = expectedRectangles.addObject().put("id", "expected").putArray("polygon");
        var detectedRectangles = annotation.putArray("pieceCandidates");
        var detectedPolygon = detectedRectangles.addObject().put("id", "detected").putArray("polygon");
        for (int[] point : new int[][]{{10, 10}, {110, 10}, {110, 110}, {10, 110}}) {
            expectedPolygon.addObject().put("x", point[0]).put("y", point[1]);
        }
        for (int[] point : new int[][]{{20, 20}, {100, 20}, {100, 100}, {20, 100}}) {
            detectedPolygon.addObject().put("x", point[0]).put("y", point[1]);
        }
        json.writeValue(truthFile.toFile(), truth);
        json.writeValue(annotationFile.toFile(), annotation);
        var noBoundaryOverlap = SyntheticPuzzle.evaluateSceneDetailed(truthFile, annotationFile);
        assertEquals(1, noBoundaryOverlap.matches().size());
        assertEquals(0, noBoundaryOverlap.boundaryF1());
        assertEquals(0, noBoundaryOverlap.matches().get(0).boundaryF1());

        annotation.put("photo", run.resolve("workspace.png").toString());
        json.writeValue(annotationFile.toFile(), annotation);
        assertThrows(IOException.class, () -> SyntheticPuzzle.evaluateScene(truthFile, annotationFile));
    }

    @Test
    void sceneCanBeAnnotatedWithKnownRegionsAndEvaluated(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 42, null, 50, true));
        Path truth = artifactDirectory(puzzle).resolve("scene-ground-truth.json");
        Path annotations = directory.resolve("annotation");
        SyntheticPuzzle.annotateScene(truth, annotations);
        var result = SyntheticPuzzle.evaluateScene(truth, annotations.resolve("annotations.json"));
        assertEquals(4, result.expectedPieces());
        assertEquals(0, result.meanBoardCornerErrorPixels(), 0.0001);
        assertTrue(Files.isRegularFile(annotations.resolve("annotations.json")));
        var json = new ObjectMapper();
        var legacy = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(truth.toFile());
        legacy.put("formatVersion", 1);
        legacy.remove(List.of("boxTopToPhoto", "boxHeight"));
        Path legacyTruth = truth.resolveSibling("legacy-scene-ground-truth.json");
        json.writeValue(legacyTruth.toFile(), legacy);
        Path legacyAnnotations = directory.resolve("legacy-annotation");
        SyntheticPuzzle.annotateScene(legacyTruth, legacyAnnotations);
        assertEquals(4, SyntheticPuzzle.evaluateScene(legacyTruth,
                legacyAnnotations.resolve("annotations.json")).expectedPieces());
    }

    @Test
    void sceneHandlesEmptyAndCompleteBoards(@TempDir Path directory) throws Exception {
        var json = new ObjectMapper();
        for (int completion : new int[]{0, 100}) {
            Path puzzle = directory.resolve("scene-" + completion);
            SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 7, null, completion, true));
            Path run = artifactDirectory(puzzle);
            Path truthFile = run.resolve("scene-ground-truth.json");
            var truth = json.readTree(truthFile.toFile());
            assertEquals(completion == 0 ? 4 : 0, truth.path("loosePieces").size());
            assertEquals(completion == 0 ? 0 : 4, truth.path("placedPieces").size());
            for (String name : new String[]{"board", "reference", "loosePieceRegion"}) {
                for (var point : truth.path(name)) {
                    assertTrue(point.path("x").asInt() >= 0 && point.path("x").asInt() < truth.path("width").asInt());
                    assertTrue(point.path("y").asInt() >= 0 && point.path("y").asInt() < truth.path("height").asInt());
                }
            }
            var annotation = json.createObjectNode();
            annotation.put("photo", run.resolve("scene.png").toString());
            annotation.put("imageWidth", truth.path("width").asInt());
            annotation.put("imageHeight", truth.path("height").asInt());
            annotation.set("board", truth.path("board"));
            annotation.putArray("pieceCandidates");
            Path annotationFile = directory.resolve("annotations-" + completion + ".json");
            json.writeValue(annotationFile.toFile(), annotation);
            var result = SyntheticPuzzle.evaluateScene(truthFile, annotationFile);
            assertNull(result.precision());
            assertNull(result.meanMatchedIntersectionOverUnion());
            if (completion == 0) {
                assertEquals(0.0, result.recall());
            } else {
                assertNull(result.recall());
            }
        }
    }

    @Test
    void sceneKeepsLoosePiecesOffTheBoardByDefault(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("default");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(8, 8, 42, null, 60, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1));
        var truth = new ObjectMapper().readTree(
                artifactDirectory(puzzle).resolve("scene-ground-truth.json").toFile());
        Rect board = polygonBounds(truth.path("boardPlane"));
        assertFalse(truth.path("loosePieces").isEmpty());
        for (var piece : truth.path("loosePieces")) {
            assertFalse(overlaps(board, polygonBounds(piece.path("planePolygon"))));
        }
    }

    @Test
    void scenePlacesLoosePiecesInEmptyBoardSpaceWhenRequested(@TempDir Path directory) throws Exception {
        for (int completion : new int[]{0, 60, 98, 100}) {
            Path puzzle = directory.resolve("board-" + completion);
            SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(8, 8, 42, null, completion, true,
                    SyntheticPuzzle.CutStyle.CLASSIC, 0.1, SyntheticPuzzle.SceneArrangement.SPACED, true));
            var truth = new ObjectMapper().readTree(
                    artifactDirectory(puzzle).resolve("scene-ground-truth.json").toFile());
            Rect board = polygonBounds(truth.path("boardPlane"));
            Rect table = polygonBounds(truth.path("tablePlane"));
            Mat occupied = Mat.zeros(table.y + table.height, table.x + table.width, CvType.CV_8UC1);
            int onBoard = 0;
            try {
                for (String group : List.of("placedPieces", "loosePieces")) {
                    for (var piece : truth.path(group)) {
                        var polygon = piece.path("planePolygon");
                        Rect bounds = polygonBounds(polygon);
                        if (group.equals("loosePieces")) {
                            assertTrue(contains(board, bounds) || !overlaps(board, bounds),
                                    "loose piece must be wholly on or off the board");
                            if (contains(board, bounds)) {
                                onBoard++;
                            }
                        }
                        Mat silhouette = Mat.zeros(occupied.size(), CvType.CV_8UC1);
                        Mat shared = new Mat();
                        List<Point> vertices = new ArrayList<>();
                        polygon.forEach(vertex -> vertices.add(point(vertex)));
                        MatOfPoint outline = new MatOfPoint(vertices.toArray(Point[]::new));
                        try {
                            Imgproc.fillPoly(silhouette, List.of(outline), new Scalar(255));
                            if (group.equals("loosePieces")) {
                                Core.bitwise_and(occupied, silhouette, shared);
                                assertEquals(0, Core.countNonZero(shared), "piece faces must not overlap");
                            }
                            Core.bitwise_or(occupied, silhouette, occupied);
                        } finally {
                            silhouette.release();
                            shared.release();
                            outline.release();
                        }
                    }
                }
            } finally {
                occupied.release();
            }
            if (completion >= 98) {
                assertEquals(0, onBoard);
            } else {
                assertTrue(onBoard > 0, "an available board gap should contain loose pieces");
                assertTrue(onBoard < truth.path("loosePieces").size(), "some loose pieces remain on the desk");
            }
        }
    }

    @Test
    void sceneLayoutKeepsEveryFaceSeparateAndTruthAligned(@TempDir Path directory) throws Exception {
        int[][] cases = {{2, 0, 42}, {2, 100, 42}, {8, 60, 42}, {12, 0, 42}, {5, 0, 1}, {5, 0, 123}};
        for (int[] test : cases) {
            int size = test[0];
            int completion = test[1];
            int seed = test[2];
            Path puzzle = directory.resolve(size + "-" + completion + "-" + seed);
            SyntheticPuzzle.generate(puzzle, boxScene(size, size, seed, null, completion));
            Path run = artifactDirectory(puzzle);
            var truth = new ObjectMapper().readTree(run.resolve("scene-ground-truth.json").toFile());
            assertBoxCamera(truth);
            assertDeskGeometry(truth);
            assertProjected(truth.path("paperPlane"), truth.path("boxBase"), truth.path("planeToPhoto"));
            assertProjected(truth.path("paperPlane"), truth.path("paper"), truth.path("boxTopToPhoto"));
            for (String polygon : List.of("table", "board", "reference", "paper", "boxBase", "loosePieceRegion")) {
                for (var point : truth.path(polygon)) {
                    assertTrue(point.path("x").asInt() >= 0 && point.path("x").asInt() < truth.path("width").asInt());
                    assertTrue(point.path("y").asInt() >= 0 && point.path("y").asInt() < truth.path("height").asInt());
                }
            }
            var pieces = truth.path("loosePieces");
            assertEquals(size * size - (int) Math.round(size * size * completion / 100.0), pieces.size());
            Rect board = polygonBounds(truth.path("boardPlane"));
            Rect reference = polygonBounds(truth.path("referencePlane"));
            Rect region = polygonBounds(truth.path("loosePieceRegionPlane"));
            List<Rect> faces = new ArrayList<>();
            var table = polygonBounds(truth.path("tablePlane"));
            Mat occupied = Mat.zeros(table.y + table.height, table.x + table.width, CvType.CV_8UC1);
            var ids = new HashSet<String>();
            var xs = new HashSet<Integer>();
            var ys = new HashSet<Integer>();
            for (var item : pieces) {
                assertTrue(ids.add(item.path("id").asText()));
                var plane = item.path("planePolygon");
                assertProjected(plane, item.path("polygon"), truth.path("planeToPhoto"));
                Rect face = polygonBounds(plane);
                assertTrue(contains(region, face));
                assertTrue(contains(board, face) || !overlaps(face, board));
                assertFalse(overlaps(face, reference));
                // Tabs may nest, so bounding boxes can overlap while the pieces themselves do not.
                Mat silhouette = Mat.zeros(occupied.size(), CvType.CV_8UC1);
                List<Point> vertices = new ArrayList<>();
                plane.forEach(vertex -> vertices.add(point(vertex)));
                MatOfPoint outline = new MatOfPoint(vertices.toArray(Point[]::new));
                Mat shared = new Mat();
                try {
                    Imgproc.fillPoly(silhouette, List.of(outline), new Scalar(255));
                    Core.bitwise_and(occupied, silhouette, shared);
                    assertEquals(0, Core.countNonZero(shared), "loose pieces do not overlap");
                    Core.bitwise_or(occupied, silhouette, occupied);
                } finally {
                    silhouette.release();
                    outline.release();
                    shared.release();
                }
                faces.add(face);
                xs.add(face.x);
                ys.add(face.y);
                for (var point : item.path("polygon")) {
                    assertTrue(point.path("x").asInt() >= 0 && point.path("x").asInt() < truth.path("width").asInt());
                    assertTrue(point.path("y").asInt() >= 0 && point.path("y").asInt() < truth.path("height").asInt());
                }
                Mat image = Imgcodecs.imread(
                        run.resolve("pieces").resolve(item.path("id").asText() + ".png").toString(),
                        Imgcodecs.IMREAD_UNCHANGED);
                Mat alpha = new Mat();
                Mat scaledAlpha = new Mat();
                Mat hierarchy = new Mat();
                List<MatOfPoint> contours = new ArrayList<>();
                try {
                    Core.extractChannel(image, alpha, 3);
                    int scale = board.width / (size * 64);
                    Imgproc.resize(alpha, scaledAlpha, new Size(alpha.cols() * scale, alpha.rows() * scale),
                            0, 0, Imgproc.INTER_LINEAR);
                    Imgproc.threshold(scaledAlpha, scaledAlpha, 127, 255, Imgproc.THRESH_BINARY);
                    Imgproc.findContours(scaledAlpha, contours, hierarchy,
                            Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
                    assertEquals(1, contours.size());
                    Point[] contour = contours.get(0).toArray();
                    assertEquals(contour.length, plane.size());
                    int dx = plane.get(0).path("x").asInt() - (int) contour[0].x;
                    int dy = plane.get(0).path("y").asInt() - (int) contour[0].y;
                    for (int i = 0; i < contour.length; i++) {
                        assertEquals((int) contour[i].x + dx, plane.get(i).path("x").asInt());
                        assertEquals((int) contour[i].y + dy, plane.get(i).path("y").asInt());
                    }
                } finally {
                    image.release();
                    alpha.release();
                    scaledAlpha.release();
                    hierarchy.release();
                    contours.forEach(MatOfPoint::release);
                }
            }
            if (size == 8) {
                assertTrue(xs.size() > 6 && ys.size() > 6);
                assertTrue(truth.path("height").asInt() < truth.path("width").asInt() * 1.5);
                assertTrue(faces.stream().anyMatch(face -> face.x + face.width <= board.x), "left");
                assertTrue(faces.stream().anyMatch(face -> face.x >= board.x + board.width), "right");
                assertTrue(faces.stream().anyMatch(face -> face.y + face.height <= board.y), "above");
                assertTrue(faces.stream().anyMatch(face -> face.y >= board.y + board.height), "below");
            }
        }
    }

    @Test
    void sceneDoesNotChangeSolveReadyArtifacts(@TempDir Path directory) throws Exception {
        Path plain = directory.resolve("plain");
        Path scene = directory.resolve("scene");
        SyntheticPuzzle.generate(plain, new SyntheticPuzzle.Options(3, 3, 42, null, 50, false,
                SyntheticPuzzle.CutStyle.CLASSIC));
        SyntheticPuzzle.generate(scene, boxScene(3, 3, 42, null, 50));
        Path first = artifactDirectory(plain);
        Path second = artifactDirectory(scene);
        for (String file : List.of("ground-truth.json", "workspace.png", "board.png", "reference.png",
                "loose-pieces-rectified.jpg")) {
            assertTrue(java.util.Arrays.equals(Files.readAllBytes(first.resolve(file)),
                    Files.readAllBytes(second.resolve(file))), file);
        }
        try (var files = Files.list(first.resolve("pieces"))) {
            for (Path piece : files.toList()) {
                assertTrue(java.util.Arrays.equals(Files.readAllBytes(piece),
                        Files.readAllBytes(second.resolve("pieces").resolve(piece.getFileName()))));
            }
        }
    }

    private static Rect polygonBounds(com.fasterxml.jackson.databind.JsonNode polygon) {
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        for (var point : polygon) {
            int x = point.path("x").asInt();
            int y = point.path("y").asInt();
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
        }
        return new Rect(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private static boolean overlaps(Rect a, Rect b) {
        return a.x < b.x + b.width && b.x < a.x + a.width
                && a.y < b.y + b.height && b.y < a.y + a.height;
    }

    private static boolean contains(Rect outer, Rect inner) {
        return inner.x >= outer.x && inner.y >= outer.y
                && inner.x + inner.width <= outer.x + outer.width
                && inner.y + inner.height <= outer.y + outer.height;
    }

    @Test
    void solveUsesArtworkAvailabilityForNewAndLegacyGeneratedPuzzles(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("art.png");
        Mat image = new Mat(192, 192, CvType.CV_8UC3, new Scalar(20, 70, 180));
        try {
            Imgproc.rectangle(image, new Rect(96, 0, 96, 192), new Scalar(200, 30, 20), -1);
            assertTrue(Imgcodecs.imwrite(artwork.toString(), image));
        } finally {
            image.release();
        }

        Path white = directory.resolve("white");
        Path colored = directory.resolve("colored");
        SyntheticPuzzle.generate(white, new SyntheticPuzzle.Options(3, 3, 42, null, 89));
        SyntheticPuzzle.generate(colored, new SyntheticPuzzle.Options(3, 3, 42, artwork, 89));
        ObjectMapper json = new ObjectMapper();
        assertFalse(json.readTree(white.resolve("annotations.json").toFile()).path("artworkAvailable").asBoolean());
        assertTrue(json.readTree(colored.resolve("annotations.json").toFile()).path("artworkAvailable").asBoolean());
        assertTrue(json.readTree(white.resolve("annotations.json").toFile()).path("referenceAvailable").asBoolean());
        assertTrue(json.readTree(colored.resolve("annotations.json").toFile()).path("referenceAvailable").asBoolean());

        var service = new JigsawImageService();
        var options = new JigsawImageService.SolveOptions(null, false, false, 0, 0);
        var whiteResult = service.solveWithoutPublishing(white, options);
        var colorResult = service.solveWithoutPublishing(colored, options);
        assertFalse(whiteResult.candidates().isEmpty());
        assertFalse(whiteResult.colorAvailable());
        assertTrue(whiteResult.candidates().stream().allMatch(match -> match.colorSimilarity() == null));
        assertFalse(colorResult.colorAvailable());
        assertFalse(colorResult.candidates().isEmpty());
        assertNull(colorResult.candidates().get(0).colorSimilarity());

        var colorAnnotations = (com.fasterxml.jackson.databind.node.ObjectNode) json
                .readTree(colored.resolve("annotations.json").toFile());
        colorAnnotations.remove("artworkAvailable");
        json.writeValue(colored.resolve("annotations.json").toFile(), colorAnnotations);
        assertFalse(service.solveWithoutPublishing(colored, options).colorAvailable());

        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode) json
                .readTree(white.resolve("annotations.json").toFile());
        annotations.remove("artworkAvailable");
        json.writeValue(white.resolve("annotations.json").toFile(), annotations);
        var legacyResult = service.solveWithoutPublishing(white, options);
        assertFalse(legacyResult.colorAvailable());
        assertFalse(legacyResult.candidates().isEmpty());
        assertNull(legacyResult.candidates().get(0).colorSimilarity());

        Path oldRun = artifactDirectory(white);
        Path legacyRun = white.resolve("runs").resolve("synthetic");
        Files.move(oldRun, legacyRun);
        Files.move(legacyRun.resolve("ground-truth.json"), white.resolve("ground-truth.json"));
        annotations.put("artifactDirectory", "runs/synthetic");
        json.writeValue(white.resolve("annotations.json").toFile(), annotations);
        assertFalse(service.solveWithoutPublishing(white, options).colorAvailable());

        var renderCount = new java.util.concurrent.atomic.AtomicInteger();
        SolveRenderer renderer = request -> {
            Files.writeString(request.output(), "rendered");
            renderCount.incrementAndGet();
        };
        var publishing = new JigsawImageService(message -> {
        }, stage -> {
        }, renderer);
        publishing.solve(white, options);
        publishing.solve(white, options);
        assertEquals(1, renderCount.get());
        var groundTruth = (com.fasterxml.jackson.databind.node.ObjectNode) json
                .readTree(white.resolve("ground-truth.json").toFile());
        groundTruth.put("mode", "image");
        json.writeValue(white.resolve("ground-truth.json").toFile(), groundTruth);
        publishing.solve(white, options);
        assertEquals(2, renderCount.get());
        assertFalse(json.readTree(white.resolve("matches.json").toFile())
                .path("boardSlotReport").path("colorAvailable").asBoolean());

        groundTruth.put("mode", "unknown");
        json.writeValue(white.resolve("ground-truth.json").toFile(), groundTruth);
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(white, options));
        Files.delete(white.resolve("ground-truth.json"));
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(white, options));
        annotations.put("artworkAvailable", false);
        json.writeValue(white.resolve("annotations.json").toFile(), annotations);
        assertFalse(service.solveWithoutPublishing(white, options).colorAvailable());
        annotations.put("artworkAvailable", "false");
        json.writeValue(white.resolve("annotations.json").toFile(), annotations);
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(white, options));
    }

    @Test
    void solvesWithoutReferenceAndAcceptsAnExplicitOverride(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("art.png");
        Mat image = new Mat(192, 192, CvType.CV_8UC3, new Scalar(20, 70, 180));
        try {
            Imgproc.rectangle(image, new Rect(96, 0, 96, 192), new Scalar(200, 30, 20), -1);
            assertTrue(Imgcodecs.imwrite(artwork.toString(), image));
        } finally {
            image.release();
        }
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 42, artwork, 89));
        ObjectMapper json = new ObjectMapper();
        Path annotationPath = puzzle.resolve("annotations.json");
        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(annotationPath.toFile());
        Path artifacts = artifactDirectory(puzzle);
        Path reference = artifacts.resolve("reference-image-board-corrected.jpg");
        annotations.put("referenceAvailable", false);
        json.writeValue(annotationPath.toFile(), annotations);

        var options = new JigsawImageService.SolveOptions(null, true, false, 0, 0);
        var rendererCount = new java.util.concurrent.atomic.AtomicInteger();
        var service = new JigsawImageService(message -> {
        }, stage -> {
        }, request -> {
            assertNull(request.result().referenceImage());
            Files.writeString(request.output(), "rendered");
            rendererCount.incrementAndGet();
        });
        var without = service.solveWithoutPublishing(puzzle, options);
        assertNull(without.referenceImage());
        assertEquals(0, without.referenceWidth());
        assertEquals(0, without.referenceHeight());
        assertFalse(without.colorAvailable());
        assertFalse(without.candidates().isEmpty());
        assertTrue(without.candidates().stream().allMatch(match -> match.colorSimilarity() == null));
        assertTrue(without.note().contains("Algorithm: best-buddy"));
        service.solve(puzzle, options);
        service.solve(puzzle, options);
        assertEquals(1, rendererCount.get());
        assertTrue(json.readTree(puzzle.resolve("matches.json").toFile()).path("referenceImage").isNull());

        var withReference = service.solveWithoutPublishing(puzzle,
                new JigsawImageService.SolveOptions(reference, true, false, 0, 0));
        assertEquals(reference.toAbsolutePath().normalize(), withReference.referenceImage());
        assertFalse(withReference.colorAvailable());
        assertNull(withReference.candidates().get(0).colorSimilarity());
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(puzzle,
                new JigsawImageService.SolveOptions(directory.resolve("missing.png"), true, false, 0, 0)));

        annotations.remove("referenceAvailable");
        json.writeValue(annotationPath.toFile(), annotations);
        assertEquals(reference.toAbsolutePath().normalize(),
                service.solveWithoutPublishing(puzzle, options).referenceImage());
        Path savedReference = artifacts.resolve("reference-image.jpg");
        Files.delete(reference);
        assertEquals(savedReference.toAbsolutePath().normalize(),
                service.solveWithoutPublishing(puzzle, options).referenceImage());
        annotations.put("referenceAvailable", "false");
        json.writeValue(annotationPath.toFile(), annotations);
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(puzzle, options));
        annotations.put("referenceAvailable", true);
        json.writeValue(annotationPath.toFile(), annotations);
        Files.delete(savedReference);
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(puzzle, options));
    }

    @Test
    void choosesNearSquareGridWithoutRoundingDown() {
        int[][] cases = {{1, 2, 2}, {7, 2, 4}, {10, 3, 4}, {37, 6, 7},
                {100, 10, 10}, {101, 10, 11}, {1000, 31, 33}};
        for (int[] example : cases) {
            var options = SyntheticPuzzle.Options.forPieceCount(example[0], 42, null, null);
            assertEquals(example[1], options.rows());
            assertEquals(example[2], options.columns());
        }
        assertThrows(IllegalArgumentException.class,
                () -> SyntheticPuzzle.Options.forPieceCount(0, 42, null, null));
    }

    @Test
    void generatesLargeUnstartedPuzzleWithSolveSizedWorkspace(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("large");
        var dataset = SyntheticPuzzle.generate(puzzle,
                SyntheticPuzzle.Options.forPieceCount(196, 42, null, 0));
        assertEquals(196, dataset.placements().size());
        var annotations = new ObjectMapper().readTree(puzzle.resolve("annotations.json").toFile());
        assertEquals(196, annotations.path("pieceCandidates").size());
        assertTrue(annotations.path("estimatedPieceSize").path("width").asInt() < 64);
        Mat workspace = Imgcodecs.imread(artifactDirectory(puzzle)
                .resolve("loose-pieces-rectified.jpg").toString());
        try {
            assertEquals(PerspectiveCropper.MAXIMUM_RECTIFIED_DIMENSION, workspace.cols());
            for (var candidate : annotations.path("pieceCandidates")) {
                var bounds = candidate.path("rectifiedBounds");
                assertTrue(bounds.path("x").asInt() + bounds.path("width").asInt() <= workspace.cols());
                assertTrue(bounds.path("y").asInt() + bounds.path("height").asInt() <= workspace.rows());
            }
        } finally {
            workspace.release();
        }
    }

    @Test
    void generatesRequestedCompletionLevels(@TempDir Path directory) throws Exception {
        var json = new ObjectMapper();
        for (int percentage : new int[]{0, 25, 50, 100}) {
            Path puzzle = directory.resolve("completion-" + percentage);
            var dataset = SyntheticPuzzle.generate(puzzle,
                    new SyntheticPuzzle.Options(2, 2, 42, null, percentage));
            int placed = percentage * 4 / 100;
            assertEquals(4 - placed, dataset.placements().size());
            assertEquals(percentage, json.readTree(artifactDirectory(puzzle).resolve("ground-truth.json").toFile())
                    .path("completionPercentage").asInt());
            var annotations = json.readTree(puzzle.resolve("annotations.json").toFile());
            assertEquals(placed, annotations.path("boardTrace").path("progress").path("placedPieces").asInt());
            assertEquals(4 - placed, annotations.path("pieceCandidates").size());
            assertEquals(4 - placed, annotations.path("boardTrace").path("gaps").size());
            Mat outline = Imgcodecs.imread(artifactDirectory(puzzle)
                    .resolve("board-gap-outline.png").toString(), Imgcodecs.IMREAD_UNCHANGED);
            Mat alpha = new Mat();
            try {
                assertBackgroundRemovedMatchesBoard(puzzle);
                Core.extractChannel(outline, alpha, 3);
                if (placed == 0) {
                    assertEquals(0, Core.countNonZero(alpha));
                } else if (placed == 4) {
                    assertEquals(128 * 128, Core.countNonZero(alpha));
                } else {
                    assertTrue(Core.countNonZero(alpha) > 0);
                    assertTrue(Core.countNonZero(alpha) < 128 * 128);
                }
            } finally {
                alpha.release();
                outline.release();
            }
            assertEquals(dataset, SyntheticPuzzle.readGenerated(puzzle).dataset());
        }
        var rounded = SyntheticPuzzle.generate(directory.resolve("rounded"),
                new SyntheticPuzzle.Options(3, 3, 42, null, 50));
        assertEquals(4, rounded.placements().size());
        var repeat = SyntheticPuzzle.generate(directory.resolve("repeat"),
                new SyntheticPuzzle.Options(3, 3, 42, null, 50));
        assertEquals(rounded, repeat);
        assertThrows(IllegalArgumentException.class, () -> new SyntheticPuzzle.Options(2, 2, 1, null, -1));
        assertThrows(IllegalArgumentException.class, () -> new SyntheticPuzzle.Options(2, 2, 1, null, 101));
    }

    @Test
    void completesBorderBeforeGrowingConnectedInterior(@TempDir Path directory) throws Exception {
        boolean[][] previous = new boolean[5][5];
        boolean[][] eightyFourPercent = null;
        for (int percentage : new int[]{0, 4, 24, 60, 64, 68, 84, 100}) {
            Path puzzle = directory.resolve("completion-" + percentage);
            var dataset = SyntheticPuzzle.generate(puzzle,
                    new SyntheticPuzzle.Options(5, 5, 42, null, percentage));
            int placedCount = (int) Math.round(25 * percentage / 100.0);
            assertEquals(25 - placedCount, dataset.placements().size());

            boolean[][] placed = placedCells(puzzle, 5, 5);
            assertShape(placed, placedCount);
            for (int row = 0; row < 5; row++) {
                for (int column = 0; column < 5; column++) {
                    assertTrue(!previous[row][column] || placed[row][column],
                            "Increasing completion must retain previously placed pieces");
                }
            }
            previous = placed;
            if (percentage == 84) {
                eightyFourPercent = placed;
            }
        }

        Path differentSeed = directory.resolve("different-seed");
        SyntheticPuzzle.generate(differentSeed, new SyntheticPuzzle.Options(5, 5, 43, null, 84));
        boolean[][] different = placedCells(differentSeed, 5, 5);
        assertShape(different, 21);
        assertFalse(java.util.Arrays.deepEquals(eightyFourPercent, different), "Seeds should vary the interior layout");

        Path defaultPuzzle = directory.resolve("default");
        var defaults = SyntheticPuzzle.generate(defaultPuzzle, new SyntheticPuzzle.Options(5, 5, 42, null));
        int placed = 25 - defaults.placements().size();
        assertTrue(placed == 12 || placed == 13);
        assertShape(placedCells(defaultPuzzle, 5, 5), placed);
    }

    @Test
    void growsShapesOnRectangularBoards(@TempDir Path directory) throws Exception {
        for (int[] dimensions : new int[][]{{3, 6}, {6, 3}}) {
            int rows = dimensions[0];
            int columns = dimensions[1];
            for (int percentage : new int[]{39, 89}) {
                Path puzzle = directory.resolve(rows + "x" + columns + "-" + percentage);
                var dataset = SyntheticPuzzle.generate(puzzle,
                        new SyntheticPuzzle.Options(rows, columns, 42, null, percentage));
                int count = (int) Math.round(rows * columns * percentage / 100.0);
                assertEquals(rows * columns - count, dataset.placements().size());
                assertShape(placedCells(puzzle, rows, columns), count);
            }
        }
    }

    private static boolean[][] placedCells(Path puzzle, int rows, int columns) throws IOException {
        Mat outline = Imgcodecs.imread(artifactDirectory(puzzle)
                .resolve("board-gap-outline.png").toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat alpha = new Mat();
        try {
            Core.extractChannel(outline, alpha, 3);
            boolean[][] placed = new boolean[rows][columns];
            for (int row = 0; row < rows; row++) {
                for (int column = 0; column < columns; column++) {
                    placed[row][column] = alpha.get(row * 64 + 32, column * 64 + 32)[0] != 0;
                }
            }
            return placed;
        } finally {
            alpha.release();
            outline.release();
        }
    }

    private static void assertShape(boolean[][] placed, int expectedCount) {
        boolean[][] visited = new boolean[placed.length][placed[0].length];
        var queue = new java.util.ArrayDeque<Integer>();
        int count = 0;
        boolean touchesEdge = false;
        int borderSize = 2 * placed.length + 2 * placed[0].length - 4;
        for (int row = 0; row < placed.length; row++) {
            for (int column = 0; column < placed[row].length; column++) {
                boolean border = row == 0 || column == 0
                        || row == placed.length - 1 || column == placed[row].length - 1;
                if (border && expectedCount >= borderSize) {
                    assertTrue(placed[row][column], "The border must be complete before interior placement");
                } else if (!border && expectedCount <= borderSize) {
                    assertFalse(placed[row][column], "Interior pieces must follow the border");
                }
                if (placed[row][column]) {
                    count++;
                    touchesEdge |= border;
                    if (queue.isEmpty()) {
                        queue.add(row * placed[row].length + column);
                        visited[row][column] = true;
                    }
                }
            }
        }
        assertEquals(expectedCount, count);
        assertEquals(expectedCount > 0, touchesEdge);
        int reached = 0;
        int[][] directions = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};
        while (!queue.isEmpty()) {
            int position = queue.removeFirst();
            int row = position / placed[0].length;
            int column = position % placed[0].length;
            reached++;
            for (int[] direction : directions) {
                int nextRow = row + direction[0];
                int nextColumn = column + direction[1];
                if (nextRow >= 0 && nextRow < placed.length && nextColumn >= 0
                        && nextColumn < placed[0].length && placed[nextRow][nextColumn]
                        && !visited[nextRow][nextColumn]) {
                    visited[nextRow][nextColumn] = true;
                    queue.add(nextRow * placed[0].length + nextColumn);
                }
            }
        }
        assertEquals(expectedCount, reached, "Placed pieces must form one connected group");
    }

    @Test
    void generatesPairedSeededPuzzlesAndEvaluatesMatching(@TempDir Path directory) throws Exception {
        Path image = directory.resolve("art.png");
        Mat art = new Mat(256, 256, CvType.CV_8UC3, new Scalar(0, 0, 230));
        Mat half = art.submat(new Rect(128, 0, 128, 256));
        half.setTo(new Scalar(230, 0, 0));
        half.release();
        try {
            assertTrue(Imgcodecs.imwrite(image.toString(), art));
        } finally {
            art.release();
        }
        byte[] original = Files.readAllBytes(image);
        Path white = directory.resolve("white");
        Path colored = directory.resolve("colored");
        var whitePuzzle = SyntheticPuzzle.generate(white, new SyntheticPuzzle.Options(3, 3, 123, null, 25));
        var colorPuzzle = SyntheticPuzzle.generate(colored, new SyntheticPuzzle.Options(3, 3, 123, image, 25));
        assertEquals(whitePuzzle.placements(), colorPuzzle.placements());
        assertTrue(java.util.Arrays.equals(original, Files.readAllBytes(image)));
        assertEquals(whitePuzzle.placements().size(), whitePuzzle.placements().stream()
                .map(SyntheticPuzzle.Placement::pieceId).distinct().count());
        Path whiteArtifacts = artifactDirectory(white);
        Path colorArtifacts = artifactDirectory(colored);
        assertBackgroundRemovedMatchesBoard(colored);
        assertTrue(Files.isRegularFile(whiteArtifacts.resolve("workspace.png")));
        assertTrue(Files.isRegularFile(colorArtifacts.resolve("ground-truth.json")));
        for (var placement : whitePuzzle.placements()) {
            Mat whitePiece = Imgcodecs.imread(
                    whiteArtifacts.resolve("pieces").resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            Mat colorPiece = Imgcodecs.imread(
                    colorArtifacts.resolve("pieces").resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            Mat whiteAlpha = new Mat();
            Mat colorAlpha = new Mat();
            try {
                Core.extractChannel(whitePiece, whiteAlpha, 3);
                Core.extractChannel(colorPiece, colorAlpha, 3);
                assertEquals(0, Core.norm(whiteAlpha, colorAlpha, Core.NORM_INF));
            } finally {
                whitePiece.release();
                colorPiece.release();
                whiteAlpha.release();
                colorAlpha.release();
            }
        }

        Mat whiteReference = Imgcodecs.imread(whiteArtifacts.resolve("reference.png").toString());
        Mat colorReference = Imgcodecs.imread(colorArtifacts.resolve("reference.png").toString());
        try {
            assertTrue(Core.norm(whiteReference, colorReference, Core.NORM_L1) > 10000);
        } finally {
            whiteReference.release();
            colorReference.release();
        }
        assertEquals(whitePuzzle, SyntheticPuzzle.readGenerated(white).dataset());
        assertEquals(colorPuzzle, SyntheticPuzzle.readGenerated(colored).dataset());
    }

    private static void assertBackgroundRemovedMatchesBoard(Path puzzle) throws IOException {
        Path artifacts = artifactDirectory(puzzle);
        Mat removed = Imgcodecs.imread(artifacts.resolve("board-region-background-removed.png").toString(),
                Imgcodecs.IMREAD_UNCHANGED);
        Mat board = Imgcodecs.imread(artifacts.resolve("board.png").toString());
        Mat outline = Imgcodecs.imread(artifacts.resolve("board-gap-outline.png").toString(),
                Imgcodecs.IMREAD_UNCHANGED);
        Mat removedAlpha = new Mat();
        Mat outlineAlpha = new Mat();
        Mat removedColor = new Mat();
        try {
            assertEquals(CvType.CV_8UC4, removed.type());
            assertEquals(board.size(), removed.size());
            Core.extractChannel(removed, removedAlpha, 3);
            Core.extractChannel(outline, outlineAlpha, 3);
            assertEquals(0, Core.norm(removedAlpha, outlineAlpha, Core.NORM_INF));
            Imgproc.cvtColor(removed, removedColor, Imgproc.COLOR_BGRA2BGR);
            assertEquals(0, Core.norm(board, removedColor, Core.NORM_INF));
        } finally {
            removed.release();
            board.release();
            outline.release();
            removedAlpha.release();
            outlineAlpha.release();
            removedColor.release();
        }
    }

    @Test
    void blackArtworkKeepsOpaquePieceMasks(@TempDir Path directory) throws Exception {
        Path image = directory.resolve("black.png");
        Mat black = Mat.zeros(128, 128, CvType.CV_8UC3);
        try {
            assertTrue(Imgcodecs.imwrite(image.toString(), black));
        } finally {
            black.release();
        }
        Path puzzle = directory.resolve("black-puzzle");
        var dataset = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 7, image));
        Mat piece = Imgcodecs.imread(artifactDirectory(puzzle).resolve("pieces")
                .resolve(dataset.placements().get(0).pieceId() + ".png").toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat alpha = new Mat();
        try {
            Core.extractChannel(piece, alpha, 3);
            assertTrue(Core.countNonZero(alpha) > 1000);
        } finally {
            piece.release();
            alpha.release();
        }
        assertEquals(dataset, SyntheticPuzzle.readGenerated(puzzle).dataset());
    }

    @Test
    void rotatedPiecesRetainTheirFullSilhouettesAcrossSeeds(@TempDir Path directory) throws Exception {
        for (long seed : new long[]{1, 21, 100}) {
            Path puzzle = directory.resolve("puzzle-" + seed);
            var dataset = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(6, 6, seed, null));
            Path artifacts = artifactDirectory(puzzle);
            for (var placement : dataset.placements()) {
                Mat piece = Imgcodecs.imread(
                        artifacts.resolve("pieces").resolve(placement.pieceId() + ".png").toString(),
                        Imgcodecs.IMREAD_UNCHANGED);
                Mat alpha = new Mat();
                Mat originalMask = Mat.zeros(6 * 64, 6 * 64, CvType.CV_8UC1);
                MatOfPoint contour = new MatOfPoint(placement.slotContour().stream()
                        .map(pixel -> new Point(pixel.x(), pixel.y())).toArray(Point[]::new));
                try {
                    Core.extractChannel(piece, alpha, 3);
                    Imgproc.fillPoly(originalMask, java.util.List.of(contour), new Scalar(255));
                    assertTrue(Core.countNonZero(alpha) > Core.countNonZero(originalMask) * 0.95);
                    for (Mat border : java.util.List.of(alpha.row(0), alpha.row(alpha.rows() - 1),
                            alpha.col(0), alpha.col(alpha.cols() - 1))) {
                        try {
                            assertEquals(0, Core.countNonZero(border));
                        } finally {
                            border.release();
                        }
                    }
                } finally {
                    piece.release();
                    alpha.release();
                    originalMask.release();
                    contour.release();
                }
            }
        }
    }

    @Test
    void rejectsInvalidInputsAndDoesNotOverwriteExistingOutput(@TempDir Path directory) throws Exception {
        Path occupied = Files.createDirectory(directory.resolve("occupied"));
        Path marker = Files.writeString(occupied.resolve("keep.txt"), "keep");
        assertThrows(IOException.class,
                () -> SyntheticPuzzle.generate(occupied, new SyntheticPuzzle.Options(2, 2, 1, null)));
        assertEquals("keep", Files.readString(marker));
        assertThrows(IllegalArgumentException.class, () -> new SyntheticPuzzle.Options(1, 2, 1, null));
        assertThrows(IOException.class, () -> SyntheticPuzzle.generate(
                directory.resolve("missing"), new SyntheticPuzzle.Options(2, 2, 1, directory.resolve("missing.png"))));
        assertThrows(IOException.class, () -> SyntheticPuzzle.readGenerated(directory.resolve("missing")));
    }

    @Test
    void regeneratesWithoutLosingEarlierRunsAndKeepsCurrentResultsOnFailure(@TempDir Path directory)
            throws Exception {
        Path puzzle = directory.resolve("puzzle");
        var first = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 25));
        Path firstRun = artifactDirectory(puzzle);
        Files.copy(firstRun.resolve("ground-truth.json"), puzzle.resolve("ground-truth.json"));

        var second = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 43, null, 50));
        Path secondRun = artifactDirectory(puzzle);
        assertFalse(firstRun.equals(secondRun));
        assertTrue(Files.isRegularFile(firstRun.resolve("board.png")));
        assertTrue(Files.isRegularFile(secondRun.resolve("board.png")));
        var annotations = new ObjectMapper().readTree(puzzle.resolve("annotations.json").toFile());
        assertEquals(1, annotations.path("previousRuns").size());
        assertEquals(puzzle.relativize(firstRun).toString().replace('\\', '/'),
                annotations.path("previousRuns").get(0).path("artifactDirectory").asText());
        assertTrue(Files.isRegularFile(puzzle.resolve(
                annotations.path("previousRuns").get(0).path("report").asText())));
        assertEquals(3, first.placements().size());
        assertEquals(4, second.placements().size());
        assertEquals(second, SyntheticPuzzle.readGenerated(puzzle).dataset());

        byte[] currentReport = Files.readAllBytes(puzzle.resolve("annotations.json"));
        assertThrows(IOException.class, () -> SyntheticPuzzle.generate(puzzle,
                new SyntheticPuzzle.Options(3, 3, 44, directory.resolve("missing.png"), 50)));
        assertTrue(java.util.Arrays.equals(currentReport, Files.readAllBytes(puzzle.resolve("annotations.json"))));
        assertEquals(secondRun, artifactDirectory(puzzle));
    }

    @Test
    void regeneratesLegacySolveReadyOutput(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("legacy");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 25));
        Path firstRun = artifactDirectory(puzzle);
        Files.copy(firstRun.resolve("ground-truth.json"), puzzle.resolve("ground-truth.json"));
        Files.createDirectory(puzzle.resolve("runs").resolve("synthetic"));
        var json = new ObjectMapper();
        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode) json
                .readTree(puzzle.resolve("annotations.json").toFile());
        annotations.put("artifactDirectory", "runs/synthetic");
        annotations.remove(java.util.List.of("historyFormatVersion", "report", "previousRuns"));
        json.writeValue(puzzle.resolve("annotations.json").toFile(), annotations);

        var regenerated = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 43, null, 50));
        var current = json.readTree(puzzle.resolve("annotations.json").toFile());
        assertEquals("runs/synthetic", current.path("previousRuns").get(0).path("artifactDirectory").asText());
        assertTrue(Files.isRegularFile(puzzle.resolve("ground-truth.json")));
        assertEquals(regenerated, SyntheticPuzzle.readGenerated(puzzle).dataset());
    }

    private static SyntheticPuzzle.Options boxScene(int rows, int columns, long seed, Path image, int completion) {
        return new SyntheticPuzzle.Options(rows, columns, seed, image, completion, true,
                SyntheticPuzzle.CutStyle.CLASSIC, SyntheticPuzzle.Options.DEFAULT_SCENE_MEGAPIXELS,
                SyntheticPuzzle.SceneArrangement.SPACED, false, SyntheticPuzzle.ReferenceStyle.BOX,
                SyntheticPuzzle.Manufacturer.EUROGRAPHICS);
    }

    private static Path artifactDirectory(Path puzzle) throws IOException {
        var annotations = new ObjectMapper().readTree(puzzle.resolve("annotations.json").toFile());
        return puzzle.resolve(annotations.path("artifactDirectory").asText());
    }
}
