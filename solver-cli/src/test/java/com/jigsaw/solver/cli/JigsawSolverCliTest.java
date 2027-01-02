package com.jigsaw.solver.cli;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.JigsawImageService.AnnotationRegions;
import com.jigsaw.solver.image.JigsawImageService.ProcessingStage;
import com.jigsaw.solver.image.PuzzleNotReadyException;
import com.jigsaw.solver.image.PuzzleReadiness.IssueCode;
import com.jigsaw.solver.image.SyntheticPuzzle;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JigsawSolverCliTest {
    @Test
    void solveImageAnnotatesAndRequestsIndependentGridConfirmation(@TempDir Path directory) throws Exception {
        Path scene = directory.resolve("scene");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "scene", scene.toString(), "-white", "-pieces", "16", "-seed", "43",
                "-completion", "50", "-megapixels", "0.5", "-no-board-pieces",
                "-board-annotation-algorithm", "none"
        }));
        var saved = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(scene.resolve("detected").resolve("annotations.json").toFile());
        Path photo = Files.copy(Path.of(saved.path("photo").asText()), directory.resolve("puzzle.png"));
        byte[] originalPhoto = Files.readAllBytes(photo);
        var regions = new AnnotationRegions(points(saved.path("board")), points(saved.path("loosePieceRegion")),
                saved.path("referenceCorners").isArray() ? points(saved.path("referenceCorners")) : null);
        var selections = new AtomicLong();
        var prompts = new AtomicLong();
        assertEquals(0, JigsawSolverCli.run(new String[]{photo.toString()},
                ArtworkProvider::download, (preview, previous) -> {
                    selections.incrementAndGet();
                    return regions;
                }, (error, grid) -> {
                    if (prompts.getAndIncrement() == 0) {
                        assertNull(error);
                        assertEquals(4, grid.rows());
                        assertEquals(4, grid.columns());
                        return "invalid";
                    }
                    assertTrue(error.contains("ROWSxCOLUMNS"));
                    return "4x4";
                }));
        Path project = directory.resolve("puzzle.png.jigsaw");
        assertEquals(1, selections.get());
        assertEquals(2, prompts.get());
        assertTrue(Files.isRegularFile(project.resolve("detected").resolve("annotations.json")));
        assertTrue(Files.isRegularFile(project.resolve("detected").resolve("matches.json")));
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        Path annotations = project.resolve("detected").resolve("annotations.json");
        String firstRun = mapper.readTree(annotations.toFile()).path("artifactDirectory").asText();
        assertEquals(0, JigsawSolverCli.run(
                new String[]{"solve", photo.toString(), "-grid", "4x4", "-force"},
                ArtworkProvider::download, (preview, previous) -> regions, (error, grid) -> {
                    throw new AssertionError("Explicit dimensions must not trigger a prompt");
                }));
        assertNotEquals(firstRun, mapper.readTree(annotations.toFile()).path("artifactDirectory").asText());
        assertArrayEquals(originalPhoto, Files.readAllBytes(photo));

        try {
            JigsawSolverCli.run(new String[]{"solve", photo.toString(), "-grid", "2x8"},
                    ArtworkProvider::download, (preview, previous) -> regions, (error, grid) -> {
                        throw new AssertionError("Explicit dimensions must not trigger a prompt");
                    });
        } catch (PuzzleNotReadyException exception) {
            assertFalse(exception.readiness().issues().stream().anyMatch(i -> i.code() == IssueCode.UNRELIABLE_GRID));
        }
        var corrected = mapper.readTree(annotations.toFile()).path("boardTrace").path("progress");
        assertEquals(2, corrected.path("rows").asInt());
        assertEquals(8, corrected.path("columns").asInt());
        try {
            JigsawSolverCli.run(new String[]{"solve", photo.toString()},
                    ArtworkProvider::download, (preview, previous) -> regions, (error, grid) -> "2x8");
        } catch (PuzzleNotReadyException exception) {
            assertFalse(exception.readiness().issues().stream().anyMatch(i -> i.code() == IssueCode.UNRELIABLE_GRID));
        }
        corrected = mapper.readTree(annotations.toFile()).path("boardTrace").path("progress");
        assertEquals(2, corrected.path("rows").asInt());
        assertEquals(8, corrected.path("columns").asInt());

        byte[] report = Files.readAllBytes(project.resolve("detected").resolve("matches.json"));
        IOException cancelled = assertThrows(IOException.class, () -> JigsawSolverCli.run(
                new String[]{"solve", photo.toString()}, ArtworkProvider::download,
                (preview, previous) -> regions, (error, grid) -> {
                    throw new IOException("Grid confirmation cancelled");
                }));
        assertTrue(cancelled.getMessage().contains("cancelled"));
        assertArrayEquals(report, Files.readAllBytes(project.resolve("detected").resolve("matches.json")));
        assertEquals(0, JigsawSolverCli.run(new String[]{"solve", photo.toString()},
                ArtworkProvider::download, (preview, previous) -> regions, (error, grid) -> "estimate"));
        var estimatedReport = mapper.readTree(project.resolve("detected").resolve("matches.json").toFile());
        assertTrue(estimatedReport.path("note").asText().contains("unverified"));
        assertEquals(0, JigsawSolverCli.run(new String[]{"solve", photo.toString(), "-puzzle-pieces", "16"},
                ArtworkProvider::download, (preview, previous) -> regions, (error, grid) -> "estimate"));
        var countGuided = mapper.readTree(annotations.toFile());
        assertEquals(16, countGuided.path("confirmedPieceCount").asInt());
        assertEquals(16, countGuided.path("boardTrace").path("progress").path("totalPieces").asInt());
    }

    @Test
    void solveImageDoesNotAdoptUnrelatedAdjacentDirectory(@TempDir Path directory) throws Exception {
        Path photo = Files.writeString(directory.resolve("puzzle.jpg"), "not decoded");
        Path project = Files.createDirectory(directory.resolve("puzzle.jpg.jigsaw"));
        Path marker = Files.writeString(project.resolve("keep.txt"), "keep");
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[]{"solve", photo.toString()},
                ArtworkProvider::download, (preview, previous) -> {
                    throw new AssertionError("Unexpected selection");
                }, (error, grid) -> {
                    throw new AssertionError("Unexpected grid prompt");
                }));
        assertEquals("keep", Files.readString(marker));
    }

    private static List<AnnotationPoint> points(com.fasterxml.jackson.databind.JsonNode polygon) {
        var points = new java.util.ArrayList<AnnotationPoint>();
        polygon.forEach(point -> points.add(new AnnotationPoint(point.path("x").asInt(), point.path("y").asInt())));
        return points;
    }

    @Test
    void generationSelectsRijksmuseumByDefaultAndMetExplicitly(@TempDir Path directory) {
        for (ArtworkProvider expected : ArtworkProvider.values()) {
            String[] options = expected == ArtworkProvider.RIJKSMUSEUM
                    ? new String[]{"-pieces", "4", "-seed", "42"}
                    : new String[]{"-pieces", "4", "-seed", "42", "-artwork-source", "met"};
            var arguments = JigsawSolverCli.parseGenerateOptions("generate", options, 16, 50, false);
            var console = new ByteArrayOutputStream();
            assertThrows(IOException.class, () -> JigsawSolverCli.generateDataset(directory, arguments,
                    (provider, seed, rows, columns, scale) -> {
                        assertEquals(expected, provider);
                        assertEquals(42, seed);
                        throw new IOException("Selected provider unavailable");
                    }, new PrintStream(console, true, UTF_8)));
            assertTrue(console.toString(UTF_8).contains(expected.displayName()));
        }
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-artwork-source", "unknown"}, 16, 50, false));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-white", "-artwork-source", "met"}, 16, 50, false));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-image", "local.jpg", "-artwork-source", "rijksmuseum"}, 16, 50, false));
    }

    @Test
    void generatedPuzzleHasAnExplicitGeneratedDataset(@TempDir Path directory) throws IOException {
        Path project = directory.resolve("project");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", project.toString(), "-white", "-pieces", "4", "-seed", "42"
        }));
        assertTrue(Files.isRegularFile(project.resolve("project.json")));
        assertTrue(Files.isRegularFile(project.resolve("generated").resolve("annotations.json")));
        assertFalse(Files.exists(project.resolve("detected")));
        assertFalse(Files.exists(project.resolve("annotations.json")));
    }

    @Test
    void regeneratingSceneRetainsDetectionHistory(@TempDir Path directory) throws IOException {
        Path project = directory.resolve("scene");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "scene", project.toString(), "-white", "-pieces", "16", "-seed", "42",
                "-megapixels", "1.0", "-annotation-algorithm", "threshold",
                "-no-board-pieces", "-board-annotation-algorithm", "none"
        }));
        Path annotations = project.resolve("detected").resolve("annotations.json");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var previous = json.readTree(annotations.toFile());
        Path previousScene = Path.of(previous.path("photo").asText());

        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "scene", project.toString(), "-white", "-pieces", "16", "-seed", "123",
                "-megapixels", "1.0", "-annotation-algorithm", "threshold",
                "-no-board-pieces", "-board-annotation-algorithm", "none"
        }));

        var current = json.readTree(annotations.toFile());
        assertNotEquals(previous.path("photo").asText(), current.path("photo").asText());
        assertTrue(Files.isRegularFile(previousScene));
        assertEquals(previous.path("artifactDirectory").asText(),
                current.path("previousRuns").get(0).path("artifactDirectory").asText());
        assertEquals(project.resolve("detected").toAbsolutePath(), ProjectLayout.solveDirectory(project));

        Path generatedReport = project.resolve("generated").resolve("annotations.json");
        byte[] generatedBeforeFailure = Files.readAllBytes(generatedReport);
        Files.writeString(annotations, "{");
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "scene", project.toString(), "-white", "-pieces", "16", "-seed", "2026",
                "-megapixels", "1.0", "-annotation-algorithm", "threshold",
                "-no-board-pieces", "-board-annotation-algorithm", "none"
        }));
        assertArrayEquals(generatedBeforeFailure, Files.readAllBytes(generatedReport));
        assertEquals("{", Files.readString(annotations));
    }

    @Test
    void reportsGeneratedSeedBeforeAnArtworkDownloadCanFail(@TempDir Path directory) {
        var arguments = JigsawSolverCli.parseGenerateOptions("generate", new String[]{"-pieces", "4"}, 16, 50, false);
        var console = new ByteArrayOutputStream();
        var log = new PrintStream(console, true, UTF_8);
        assertThrows(IOException.class, () -> JigsawSolverCli.generateDataset(directory.resolve("failed"), arguments,
                (provider, seed, rows, columns, scale) -> {
                    assertTrue(console.toString(UTF_8).contains("Generation seed: " + seed));
                    throw new IOException("download unavailable");
                }, log));
    }

    @Test
    void replaysAnAutomaticallyGeneratedSeedWithIdenticalArtifacts(@TempDir Path directory) throws IOException {
        var arguments = JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-white", "-pieces", "9", "-cut", "random"}, 16, 50, false);
        var console = new ByteArrayOutputStream();
        var log = new PrintStream(console, true, UTF_8);
        Path first = directory.resolve("first");
        Path replay = directory.resolve("replay");
        JigsawSolverCli.ArtworkDownloader unused = (provider, seed, rows, columns, scale) -> {
            throw new AssertionError("White generation must not download artwork");
        };
        JigsawSolverCli.generateDataset(first, arguments, unused, log);
        long seed = SyntheticPuzzle.readGenerated(first).dataset().seed();
        assertTrue(console.toString(UTF_8).contains("Generation seed: " + seed));
        var replayArguments = JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-white", "-pieces", "9", "-cut", "random", "-seed", Long.toString(seed)}, 16, 50, false);
        JigsawSolverCli.generateDataset(replay, replayArguments, unused, log);
        assertGeneratedArtifactsEqual(artifactDirectory(first), artifactDirectory(replay));
    }

    @ParameterizedTest
    @CsvSource({
            "42,classic,spaced,false",
            "-42,jittered-grid,touching,false",
            "9223372036854775807,rounded,clustered,false",
            "-9223372036854775808,random,spaced,true"
    })
    void replaysMetScenesAcrossFreshProcesses(long seed, String cut, String arrangement, boolean boardPieces,
            @TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("artwork.jpg");
        BufferedImage image = new BufferedImage(384, 384, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, ((x % 256) << 16) | ((y % 256) << 8) | ((x + y) % 256));
            }
        }
        if (seed == Long.MAX_VALUE) {
            Files.write(artwork, MetArtworkClientTest.framedJpeg());
        } else {
            assertTrue(ImageIO.write(image, "jpeg", artwork.toFile()));
        }
        Path first = directory.resolve("first");
        Path replay = directory.resolve("replay");
        generateInProcess(first, artwork, seed, cut, arrangement, boardPieces, 1);
        generateInProcess(replay, artwork, seed, cut, arrangement, boardPieces, 987);
        if (seed == Long.MAX_VALUE) {
            assertTrue(Files.isRegularFile(artifactDirectory(first).resolve("cropped-artwork.png")));
        }
        assertGeneratedArtifactsEqual(artifactDirectory(first), artifactDirectory(replay));
    }

    private static void generateInProcess(Path output, Path artwork, long seed, String cut, String arrangement,
            boolean boardPieces, int nativeSeed) throws Exception {
        Path log = output.resolveSibling(output.getFileName() + ".log");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Djava.awt.headless=true", "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"),
                "-cp", classpath, SeededGenerationProcess.class.getName(), output.toString(), artwork.toString(),
                Long.toString(seed), cut, arrangement, Boolean.toString(boardPieces), Integer.toString(nativeSeed))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), "Seed replay process timed out: " + log);
            assertEquals(0, process.exitValue(), Files.readString(log));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly();
                assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Seed replay process could not be stopped");
            }
        }
    }

    public static final class SeededGenerationProcess {
        public static void main(String[] args) throws IOException {
            nu.pattern.OpenCV.loadLocally();
            org.opencv.core.Core.setRNGSeed(Integer.parseInt(args[6]));
            byte[] image = Files.readAllBytes(Path.of(args[1]));
            var client = new MetArtworkClient((uri, maximum) -> {
                if (uri.getPath().contains("/objects/")) {
                    return "{\"isPublicDomain\":true,\"primaryImage\":\"https://images.metmuseum.org/test.jpg\"}"
                            .getBytes(UTF_8);
                }
                if (uri.getHost().equals("images.metmuseum.org")) {
                    return image;
                }
                throw new IOException("Seed replay must not consult live search: " + uri);
            });
            List<String> options = new java.util.ArrayList<>(List.of("-pieces", "9", "-seed", args[2],
                    "-cut", args[3], "-arrangement", args[4], "-megapixels", "0.1"));
            options.add(Boolean.parseBoolean(args[5]) ? "-board-pieces" : "-no-board-pieces");
            var arguments = JigsawSolverCli.parseGenerateOptions("generate", options.toArray(String[]::new),
                    16, 50, true);
            JigsawSolverCli.generateDataset(Path.of(args[0]), arguments,
                    (provider, seed, rows, columns, scale) -> client.download(seed, rows, columns, scale), System.out);
        }
    }

    private static void assertGeneratedArtifactsEqual(Path firstRun, Path replayRun) throws IOException {
        try (var firstFiles = Files.walk(firstRun); var replayFiles = Files.walk(replayRun)) {
            List<Path> expectedFiles = firstFiles.filter(Files::isRegularFile).map(firstRun::relativize).sorted()
                    .toList();
            assertEquals(expectedFiles,
                    replayFiles.filter(Files::isRegularFile).map(replayRun::relativize).sorted().toList());
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            for (Path relative : expectedFiles) {
                Path file = firstRun.resolve(relative);
                Path actual = replayRun.resolve(relative);
                if (file.toString().endsWith(".json")) {
                    assertEquals(json.readTree(file.toFile()), json.readTree(actual.toFile()), relative.toString());
                } else {
                    assertArrayEquals(Files.readAllBytes(file), Files.readAllBytes(actual), relative.toString());
                }
            }
        }
    }

    @Test
    void parsesClusteredArrangementAndRejectsInvalidUses() {
        for (String command : List.of("generate", "evaluate")) {
            var parsed = JigsawSolverCli.parseGenerateOptions(command,
                    new String[]{"-white", "-arrangement", "clustered"}, 16, 50, true);
            assertEquals(SyntheticPuzzle.SceneArrangement.CLUSTERED, parsed.options().sceneArrangement());
            assertEquals(SyntheticPuzzle.SceneArrangement.SPACED, JigsawSolverCli.parseGenerateOptions(command,
                    new String[]{"-white"}, 16, 50, true).options().sceneArrangement());
            for (String[] options : new String[][]{{"-arrangement", "scatter"}, {"-arrangement"},
                    {"-arrangement", "clustered", "-arrangement", "spaced"}}) {
                assertThrows(IllegalArgumentException.class,
                        () -> JigsawSolverCli.parseGenerateOptions(command, options, 16, 50, true));
            }
            assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.parseGenerateOptions(command,
                    new String[]{"-arrangement", "clustered"}, 16, 50, false));
        }
    }

    @Test
    void scenePackagingIsSeededUnlessChosenAndRequiresAScene() {
        var defaults = JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-white"}, 16, 50, true);
        assertEquals(SyntheticPuzzle.ReferenceStyle.RANDOM, defaults.options().referenceStyle());
        assertEquals(SyntheticPuzzle.Manufacturer.RANDOM, defaults.options().manufacturer());
        var chosen = JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-white", "-reference", "box", "-manufacturer", "cobble-hill"}, 16, 50, true);
        assertEquals(SyntheticPuzzle.ReferenceStyle.BOX, chosen.options().referenceStyle());
        assertEquals(SyntheticPuzzle.Manufacturer.COBBLE_HILL, chosen.options().manufacturer());
        assertEquals(SyntheticPuzzle.ReferenceStyle.POSTER, JigsawSolverCli.parseGenerateOptions("generate",
                new String[]{"-white", "-reference-sheet"}, 16, 50, true).options().referenceStyle());
        for (String[] options : new String[][]{{"-white", "-reference-sheet", "-reference-sheet"},
                {"-white", "-reference-sheet", "-reference", "box"}, {"-white", "-reference", "tin"},
                {"-white", "-manufacturer", "acme"}}) {
            assertThrows(IllegalArgumentException.class,
                    () -> JigsawSolverCli.parseGenerateOptions("generate", options, 16, 50, true));
        }
        for (String[] options : new String[][]{{"-white", "-reference-sheet"}, {"-white", "-reference", "box"},
                {"-white", "-manufacturer", "trefl"}}) {
            assertThrows(IllegalArgumentException.class,
                    () -> JigsawSolverCli.parseGenerateOptions("generate", options, 16, 50, false));
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "jigsaw.test.highResolution", matches = "true")
    void generatesAndAnnotatesMaximumResolutionScene(@TempDir Path directory) throws IOException {
        Path scene = directory.resolve("scene");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "scene", scene.toString(), "-white", "-pieces", "4", "-seed", "42",
                "-megapixels", "48"
        }));
        assertTrue(Files.isRegularFile(scene.resolve("detected").resolve("annotations.json")));
    }

    @Test
    void generatesSeededSyntheticPuzzleFromCli(@TempDir Path directory) throws IOException {
        Path puzzle = directory.resolve("synthetic");
        var console = new ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42"
            }));
            assertTrue(console.toString(UTF_8).contains("seed 42"));
        } finally {
            System.setOut(original);
        }
        assertTrue(Files.isRegularFile(artifactDirectory(puzzle).resolve("ground-truth.json")));
        assertFalse(Files.exists(artifactDirectory(puzzle).resolve("scene.png")));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("invalid").toString(), "-white", "-image", "image.png"
        }));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("invalid").toString(), "-white", "-seed", "invalid"
        }));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("invalid").toString(), "-white", "-completion", "101"
        }));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("invalid").toString(), "-white", "-pieces", "0"
        }));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", directory.resolve("invalid").toString(), "-white", "-rows", "2"
        }));
    }

    @Test
    void generatesPuzzleAndSceneWithSubcommands(@TempDir Path directory) throws IOException {
        Path puzzle = directory.resolve("puzzle");
        Path scene = directory.resolve("scene");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42"
        }));
        assertFalse(Files.exists(artifactDirectory(puzzle).resolve("scene.png")));
        Path synthetic = scene.resolve("generated");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "scene", scene.toString(), "-white", "-pieces", "4", "-seed", "42",
                "-megapixels", "0.3", "-annotation-algorithm", "threshold"
        }));
        var sceneAnnotation = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(scene.resolve("detected").resolve("annotations.json").toFile());
        assertEquals("threshold", sceneAnnotation.path("annotationAlgorithm").asText());
        assertEquals("threshold", sceneAnnotation.path("annotationMethod").asText());
        Path truth = artifactDirectory(synthetic).resolve("scene-ground-truth.json");
        assertTrue(Files.isRegularFile(truth));
        var dimensions = new com.fasterxml.jackson.databind.ObjectMapper().readTree(truth.toFile());
        int width = dimensions.path("width").asInt();
        int height = dimensions.path("height").asInt();
        assertEquals(width * 3, height * 4);
        assertTrue(Math.abs((long) width * height - 300_000) < 3_000);
        BufferedImage photo = ImageIO.read(truth.getParent().resolve("scene.png").toFile());
        assertEquals(width, photo.getWidth());
        assertEquals(height, photo.getHeight());
        assertTrue(
                Files.isRegularFile(artifactDirectory(scene.resolve("detected")).resolve("annotations-preview.jpg")));
        assertFalse(Files.exists(artifactDirectory(scene.resolve("detected")).resolve("ground-truth.json")));
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "evaluate", "puzzle", "-white", "-pieces", "4", "-algorithm", "genetic"
        }));
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "scene", puzzle.toString(), "-white", "-pieces", "4"
        }));
        assertFalse(Files.exists(puzzle.resolve("detected")));
    }

    @Test
    void referenceSheetUsesTheTableProjectionWithoutChangingPuzzleGeometry(@TempDir Path directory)
            throws IOException {
        Path box = directory.resolve("box");
        Path sheet = directory.resolve("sheet");
        String[] common = {"-white", "-pieces", "4", "-seed", "42", "-completion", "50",
                "-megapixels", "0.3", "-annotation-algorithm", "threshold"};
        assertEquals(0, JigsawSolverCli.run(append(new String[]{"generate", "scene", box.toString()},
                append(common, "-reference", "box"))));
        assertEquals(0, JigsawSolverCli.run(append(new String[]{"generate", "scene", sheet.toString()}, common,
                "-reference-sheet")));

        Path boxArtifacts = artifactDirectory(box.resolve("generated"));
        Path sheetArtifacts = artifactDirectory(sheet.resolve("generated"));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var boxTruth = json.readTree(boxArtifacts.resolve("scene-ground-truth.json").toFile());
        var sheetTruth = json.readTree(sheetArtifacts.resolve("scene-ground-truth.json").toFile());
        assertTrue(boxTruth.path("boxHeight").asInt() > 0);
        assertEquals(0, sheetTruth.path("boxHeight").asInt());
        assertEquals(sheetTruth.path("planeToPhoto"), sheetTruth.path("boxTopToPhoto"));
        assertEquals(boxTruth.path("planeToPhoto"), sheetTruth.path("planeToPhoto"));
        assertArrayEquals(Files.readAllBytes(boxArtifacts.resolve("board.png")),
                Files.readAllBytes(sheetArtifacts.resolve("board.png")));
    }

    @Test
    void rejectsInvalidSceneMegapixels(@TempDir Path directory) {
        String output = directory.resolve("invalid").toString();
        for (String value : new String[]{"0", "0.09", "48.1", "NaN", "Infinity", "invalid"}) {
            assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                    "generate", "scene", output, "-white", "-megapixels", value
            }));
        }
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "puzzle", output, "-white", "-megapixels", "12"
        }));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "generate", "scene", output, "-white", "-megapixels", "1", "-megapixels", "2"
        }));
        assertFalse(Files.exists(directory.resolve("invalid")));
    }

    @Test
    void rejectsGenerateWithoutPuzzleOrSceneSubcommand(@TempDir Path directory) {
        String output = directory.resolve("invalid").toString();
        for (String[] args : new String[][]{{"generate"}, {"generate", output, "-white"},
                {"generate", "--", output}, {"generate", "puzzle"}, {"generate", "scene", "-white"}}) {
            IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                    () -> JigsawSolverCli.run(args));
            assertTrue(error.getMessage().contains("puzzle or scene"));
        }
        assertFalse(Files.exists(directory.resolve("invalid")));
    }

    @Test
    void roundsRequestedPieceCountUp(@TempDir Path directory) throws IOException {
        Path puzzle = directory.resolve("rounded");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "10", "-seed", "42", "-completion", "50"
        }));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var truth = json.readTree(artifactDirectory(puzzle).resolve("ground-truth.json").toFile());
        assertEquals(3, truth.path("rows").asInt());
        assertEquals(4, truth.path("columns").asInt());
        assertEquals(6, truth.path("placements").size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "classic", "jittered-grid", "rounded"})
    void selectsAndRecordsRepeatableCutStyles(String style, @TempDir Path directory) throws IOException {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Path first = directory.resolve("first");
        Path repeat = directory.resolve("repeat");
        for (Path puzzle : List.of(first, repeat)) {
            assertEquals(0, JigsawSolverCli.run(new String[]{"generate", "puzzle", puzzle.toString(),
                    "-white", "-pieces", "16", "-completion", "100", "-seed", "42", "-cut", style}));
            String selected = com.jigsaw.solver.image.SyntheticPuzzle.CutStyle.fromCliName(style)
                    .resolve(42).cliName();
            assertEquals(selected,
                    json.readTree(puzzle.resolve("generated").resolve("annotations.json").toFile()).path("cutStyle")
                            .asText());
            assertEquals(selected, json.readTree(artifactDirectory(puzzle).resolve("ground-truth.json").toFile())
                    .path("cutStyle").asText());
        }
        assertTrue(java.util.Arrays.equals(Files.readAllBytes(artifactDirectory(first).resolve("board.png")),
                Files.readAllBytes(artifactDirectory(repeat).resolve("board.png"))));
    }

    @Test
    void rejectsInvalidCutOptions(@TempDir Path directory) {
        for (String[] options : new String[][]{{"-cut"}, {"-cut", "unknown"}, {"-cut", "voronoi"},
                {"-cut", "classic", "-cut", "rounded"}}) {
            var args = new java.util.ArrayList<>(
                    List.of("generate", "puzzle", directory.resolve("invalid").toString(), "-white"));
            args.addAll(List.of(options));
            assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(args.toArray(String[]::new)));
        }
        assertFalse(Files.exists(directory.resolve("invalid")));
    }

    @Test
    void defaultsToApproximatelyOneThousandPieces(@TempDir Path directory) throws IOException {
        Path puzzle = directory.resolve("default-size");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-seed", "42"
        }));
        var truth = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(artifactDirectory(puzzle).resolve("ground-truth.json").toFile());
        assertEquals(31, truth.path("rows").asInt());
        assertEquals(33, truth.path("columns").asInt());
        assertTrue(truth.path("placements").size() >= 511);
    }

    @Test
    void generatesAndProcessesCompletionExtremesFromCli(@TempDir Path directory) throws Exception {
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        for (int completion : new int[]{0, 100}) {
            Path puzzle = directory.resolve("completion-" + completion);
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4",
                    "-seed", "42", "-completion", Integer.toString(completion)
            }));
            var annotations = json.readTree(puzzle.resolve("generated").resolve("annotations.json").toFile());
            assertEquals(completion == 0 ? 4 : 0, annotations.path("pieceCandidates").size());
            assertEquals(completion == 0 ? 0 : 4,
                    annotations.path("boardTrace").path("progress").path("placedPieces").asInt());
            assertEquals(0, JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-gif"}));
            var report = json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
            assertEquals(completion == 0 ? 4 : 0, report.path("boardSlotSuggestions").size());
            assertEquals("best-buddy", report.path("algorithm").asText());
        }
    }

    @Test
    void solvesAnUnstartedPuzzleWithZolver(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("unstarted");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "9", "-seed", "42", "-completion", "0"
        }));
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-algorithm", "zolver", "-gif"
        }));
        var report = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals(9, report.path("boardSlotSuggestions").size());
        assertTrue(report.path("boardSlotSuggestions").get(0).path("score").isNull());
        assertTrue(report.path("boardSlotSuggestions").get(0).path("shapeOverlap").isNull());
        assertTrue(report.path("boardSlotSuggestions").get(0).path("outsideSlotFraction").isNull());
        assertTrue(report.path("boardSlotSuggestions").get(0).path("slotMargin").isNull());
        assertTrue(report.path("boardSlotSuggestions").get(1).path("score").isNumber());
        assertTrue(report.path("note").asText().contains("initial anchor has no score"));
        assertEquals("slot-0005", report.path("boardSlotSuggestions").get(8).path("slotId").asText());
        assertTrue(Files.isRegularFile(puzzle.resolve("generated").resolve(report.path("animation").asText())));

        Path partial = directory.resolve("partial");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", partial.toString(), "-white", "-pieces", "9", "-seed", "42", "-completion", "25"
        }));
        assertThrows(IOException.class, () -> JigsawSolverCli.run(new String[]{
                "solve", partial.toString(), "-algorithm", "zolver", "-gif"
        }));
        assertFalse(Files.exists(partial.resolve("generated").resolve("matches.json")));
    }

    @ParameterizedTest
    @CsvSource({"9,0", "9,25", "9,75", "9,100", "12,50"})
    void solvesUnstartedAndPartialPuzzlesWithPuzzleSolver(int pieceCount, int completion,
            @TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzlesolver");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", Integer.toString(pieceCount),
                "-seed", "42",
                "-completion", Integer.toString(completion)
        }));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        Path truthPath = artifactDirectory(puzzle).resolve("ground-truth.json");
        var truth = json.readTree(truthPath.toFile());
        int columns = truth.path("columns").asInt();
        java.util.Map<String, Integer> expectedSlots = new java.util.HashMap<>();
        for (var piece : truth.path("placements")) {
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minY = Integer.MAX_VALUE;
            int maxY = Integer.MIN_VALUE;
            for (var point : piece.path("slotContour")) {
                minX = Math.min(minX, point.path("x").asInt());
                maxX = Math.max(maxX, point.path("x").asInt());
                minY = Math.min(minY, point.path("y").asInt());
                maxY = Math.max(maxY, point.path("y").asInt());
            }
            expectedSlots.put(piece.path("pieceId").asText(), (minY + maxY) / 128 * columns + (minX + maxX) / 128);
        }
        Files.delete(truthPath);
        var console = new ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "solve", puzzle.toString(), "-algorithm", "puzzlesolver", "-gif"
            }));
        } finally {
            System.setOut(original);
        }
        var report = json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals("puzzlesolver", report.path("algorithm").asText());
        assertEquals(expectedSlots.size(), report.path("boardSlotSuggestions").size());
        assertTrue(report.path("boardSlotReport").path("assembly").path("complete").asBoolean());
        assertTrue(report.path("note").asText().contains("existing placements remain fixed"));
        assertTrue(Files.isRegularFile(puzzle.resolve("generated").resolve(report.path("animation").asText())));
        java.util.Map<String, Integer> actualSlots = new java.util.HashMap<>();
        for (var suggestion : report.path("boardSlotSuggestions")) {
            String id = suggestion.path("pieceId").asText();
            int cell = Integer.parseInt(suggestion.path("slotId").asText().substring(5)) - 1;
            actualSlots.put(id, cell);
            assertTrue(expectedSlots.containsKey(id));
            assertTrue(suggestion.path("shapeOverlap").isNull());
            assertTrue(suggestion.path("outsideSlotFraction").isNull());
            assertTrue(suggestion.path("slotMargin").isNull());
            if (completion > 0) {
                assertEquals(expectedSlots.get(id), cell, "Incorrect anchored placement for " + id);
                var expectedPiece = java.util.stream.StreamSupport.stream(truth.path("placements").spliterator(), false)
                        .filter(piece -> piece.path("pieceId").asText().equals(id)).findFirst().orElseThrow();
                assertTrue(Math.abs(Math.IEEEremainder(suggestion.path("rotationDegrees").asDouble()
                        + expectedPiece.path("rotationDegrees").asDouble(), 360)) < 10,
                        "Incorrect rotation for " + id);
            }
        }
        assertEquals(actualSlots.size(), actualSlots.values().stream().distinct().count());
        if (completion == 0) {
            for (String first : actualSlots.keySet()) {
                for (String second : actualSlots.keySet()) {
                    if (neighboring(actualSlots.get(first), actualSlots.get(second), columns)) {
                        assertTrue(neighboring(expectedSlots.get(first), expectedSlots.get(second), columns),
                                "Incorrect neighbors: " + first + " and " + second);
                    }
                }
            }
        }
        if (completion < 100) {
            assertTrue(console.toString(UTF_8).contains("PuzzleSolver edge costs"));
        }
    }

    private static boolean neighboring(int first, int second, int columns) {
        return Math.abs(first / columns - second / columns) + Math.abs(first % columns - second % columns) == 1;
    }

    @ParameterizedTest
    @ValueSource(strings = {"best-buddy", "loop-constraints", "genetic"})
    void publishesExperimentalAssemblyFromCli(String algorithm, @TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("assembly");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42",
                "-completion", "50"
        }));
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-algorithm", algorithm, "-gif"
        }));
        var report = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals(algorithm, report.path("algorithm").asText());
        assertTrue(report.path("note").asText().contains("Algorithm: " + algorithm));
        assertEquals(4, report.path("boardSlotReport").path("assembly").path("totalPieces").asInt());
        assertTrue(Files.isRegularFile(puzzle.resolve("generated").resolve(report.path("animation").asText())));
    }

    @Test
    void warnsWhenAnExperimentalPartialResultIsCached(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("partial");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "9", "-seed", "42",
                "-completion", "0"
        }));
        // A second center piece in place of a corner makes a complete assembly impossible.
        var placements = SyntheticPuzzle.readGenerated(puzzle.resolve("generated")).dataset().placements();
        Path pieces = artifactDirectory(puzzle).resolve("pieces");
        Files.copy(pieces.resolve(placements.get(4).pieceId() + ".png"),
                pieces.resolve(placements.get(0).pieceId() + ".png"), StandardCopyOption.REPLACE_EXISTING);
        var console = new ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new PrintStream(console, true));
            String[] solve = {"solve", puzzle.toString(), "-algorithm", "best-buddy", "-gif"};
            assertEquals(0, JigsawSolverCli.run(solve));
            var report = new com.fasterxml.jackson.databind.ObjectMapper()
                    .readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
            assertFalse(report.path("boardSlotReport").path("assembly").path("complete").asBoolean(true));
            assertTrue(report.path("note").asText().startsWith("PARTIAL best-buddy assembly:"));
            console.reset();
            assertEquals(0, JigsawSolverCli.run(solve));
            assertTrue(console.toString(UTF_8).contains("Reusing cached solve results"));
            assertTrue(console.toString(UTF_8).contains("PARTIAL best-buddy assembly:"));
        } finally {
            System.setOut(original);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"board-region.jpg", "board-gap-outline.png"})
    void puzzleSolverRejectsMissingBoardInputs(String missing, @TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("missing");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42", "-completion", "0"
        }));
        Files.delete(artifactDirectory(puzzle).resolve(missing));
        var exception = assertThrows(PuzzleNotReadyException.class, () -> JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-algorithm", "puzzlesolver", "-gif"
        }));
        var expected = missing.equals("board-region.jpg") ? IssueCode.MISSING_BOARD : IssueCode.MISSING_FOREGROUND;
        assertTrue(exception.readiness().issues().stream().anyMatch(issue -> issue.code() == expected));
        assertFalse(Files.exists(puzzle.resolve("generated").resolve("matches.json")));
    }

    @Test
    void solveChecksPuzzleHintsEvenWhenAnEarlierResultWasCached(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("hint");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42", "-completion", "0"
        }));
        assertEquals(0, JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-gif"}));
        var exception = assertThrows(PuzzleNotReadyException.class, () -> JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-gif", "-puzzle-pieces", "1000"
        }));
        assertEquals(-1, exception.readiness().expectedLoosePieces());
        assertTrue(exception.readiness().issues().stream().anyMatch(i -> i.code() == IssueCode.UNRELIABLE_GRID));
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-puzzle-pieces", "16", "-grid", "3x4"
        }));
        for (String value : new String[]{"0x4", "4", "4x", "4x4x4", "100000x100000"}) {
            assertThrows(IllegalArgumentException.class,
                    () -> JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-grid", value}));
        }
        assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-puzzle-pieces", "4", "-puzzle-pieces", "4"
        }));
    }

    @Test
    void puzzleSolverPublishesPartialAssemblyWhenGreedyMergesStall(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("greedy-failure");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "12", "-seed", "4",
                "-cut", "rounded", "-completion", "0"
        }));
        var console = new ByteArrayOutputStream();
        var original = System.out;
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        try {
            System.setOut(new PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "solve", puzzle.toString(), "-algorithm", "puzzlesolver", "-gif"
            }));
            assertTrue(console.toString(UTF_8).contains("PARTIAL PuzzleSolver assembly:"));
            var report = json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
            var summary = report.path("boardSlotReport").path("assembly");
            assertFalse(summary.path("complete").asBoolean(true));
            assertEquals(2, summary.path("clustersRemaining").asInt());
            int assembled = summary.path("assembledPieces").asInt();
            assertTrue(assembled >= 6 && assembled < 12, "Expected the larger of the two clusters.");
            assertEquals(7, assembled);
            assertEquals(12, summary.path("totalPieces").asInt());
            assertEquals(assembled, report.path("boardSlotSuggestions").size());
            assertEquals(12 - assembled, summary.path("unresolvedPieceIds").size());
            java.util.Set<String> ids = new java.util.HashSet<>();
            for (var suggestion : report.path("boardSlotSuggestions")) {
                assertTrue(ids.add(suggestion.path("pieceId").asText()));
            }
            for (var unresolved : summary.path("unresolvedPieceIds")) {
                assertTrue(ids.add(unresolved.asText()), "Selected and unresolved IDs must not overlap.");
            }
            var annotations = json.readTree(puzzle.resolve("generated").resolve("annotations.json").toFile());
            for (var candidate : annotations.path("pieceCandidates")) {
                assertTrue(ids.contains(candidate.path("id").asText()));
            }
            assertTrue(report.path("note").asText().startsWith("PARTIAL PuzzleSolver assembly:"));
            String animation = report.path("animation").asText();
            assertTrue(Files.isRegularFile(puzzle.resolve("generated").resolve(animation)));
            console.reset();
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "solve", puzzle.toString(), "-algorithm", "puzzlesolver", "-gif"
            }));
            assertTrue(console.toString(UTF_8).contains("Reusing cached solve results"));
            assertTrue(console.toString(UTF_8).contains("PARTIAL PuzzleSolver assembly:"));
            assertEquals(animation, json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile())
                    .path("animation").asText());
        } finally {
            System.setOut(original);
        }
    }

    @Test
    void generatedPuzzleCanBeSolvedByDefaultAndRegenerated(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("synthetic");
        JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "9", "-seed", "42"
        });
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var annotations = json.readTree(puzzle.resolve("generated").resolve("annotations.json").toFile());
        String annotationRun = annotations.path("artifactDirectory").asText();
        assertTrue(annotationRun.matches("runs/annotation-\\d{8}T\\d{6}Z-v.+"));
        assertTrue(Files
                .isRegularFile(puzzle.resolve("generated").resolve(annotationRun).resolve("board-gap-outline.png")));
        assertTrue(Files.isRegularFile(puzzle.resolve("generated").resolve(annotations.path("report").asText())));
        assertFalse(Files.exists(puzzle.resolve("generated").resolve("pieces")));
        assertFalse(Files.exists(puzzle.resolve("generated").resolve("ground-truth.json")));

        var console = new ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "solve", puzzle.toString(), "-gif"
            }));
        } finally {
            System.setOut(original);
        }

        var report = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals("best-buddy", report.path("algorithm").asText());
        assertEquals(annotationRun, report.path("annotationArtifacts").asText());
        assertTrue(report.path("boardSlotReport").path("slotCount").asInt() > 0, console.toString(UTF_8));
        assertTrue(report.path("boardSlotSuggestions").size() > 0, console.toString(UTF_8));
        assertTrue(report.path("boardSlotSuggestions").get(0).path("shapeOverlap").isNull());
        assertTrue(report.path("boardSlotSuggestions").get(0).path("outsideSlotFraction").isNull());
        assertTrue(report.path("boardSlotSuggestions").get(0).path("slotMargin").isNull());
        assertTrue(Files.isRegularFile(puzzle.resolve("generated").resolve(report.path("animation").asText())));
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "solve", puzzle.resolve("generated").toString(), "-gif"
        }));

        console.reset();
        try {
            System.setOut(new PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "solve", puzzle.toString(), "-gif", "-no-flip", "-min-score", "0.5", "-min-margin", "0.02"
            }));
        } finally {
            System.setOut(original);
        }
        assertTrue(console.toString(UTF_8).contains("options are ignored"));

        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "9", "-seed", "43", "-completion", "25"
        }));
        var regenerated = json.readTree(puzzle.resolve("generated").resolve("annotations.json").toFile());
        String newRun = regenerated.path("artifactDirectory").asText();
        assertNotEquals(annotationRun, newRun);
        assertEquals(annotationRun, regenerated.path("previousRuns").get(0).path("artifactDirectory").asText());
        assertTrue(Files
                .isRegularFile(puzzle.resolve("generated").resolve(annotationRun).resolve("board-gap-outline.png")));
        assertEquals(annotationRun, json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile())
                .path("annotationArtifacts").asText());
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "solve", puzzle.toString(), "-gif"
        }));
        assertEquals(newRun, json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile())
                .path("annotationArtifacts").asText());
    }

    private static Path artifactDirectory(Path puzzle) throws IOException {
        if (Files.isRegularFile(puzzle.resolve("project.json"))) {
            puzzle = puzzle.resolve("generated");
        }
        var annotations = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(puzzle.resolve("annotations.json").toFile());
        return puzzle.resolve(annotations.path("artifactDirectory").asText());
    }

    private static String[] append(String[] prefix, String... suffix) {
        String[] result = java.util.Arrays.copyOf(prefix, prefix.length + suffix.length);
        System.arraycopy(suffix, 0, result, prefix.length, suffix.length);
        return result;
    }

    private static String[] append(String[] prefix, String[] middle, String suffix) {
        return append(append(prefix, middle), suffix);
    }

    @Test
    void rejectsOldGeneratorCommands() {
        for (String command : List.of("evaluate-puzzle", "evaluate-jigshape", "evaluate-scene", "generate-puzzle")) {
            assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{command}));
        }
    }

    @Test
    void reportsStageDurationsAndExcludesInteractiveSelectionFromProcessingTotal() {
        var console = new ByteArrayOutputStream();
        var clock = new AtomicLong();
        var progress = new CliProgress(new PrintStream(console, true), clock::get);
        progress.start(ProcessingStage.ANNOTATION_INPUT);
        clock.set(2_000_000_000L);
        progress.start(ProcessingStage.REGION_SELECTION);
        clock.set(12_000_000_000L);
        progress.start(ProcessingStage.ANNOTATION_CACHE);
        clock.set(13_000_000_000L);
        progress.finish(true);

        String output = console.toString(UTF_8);
        assertTrue(output.contains("[done] Load and fingerprint photo (2.0s)"));
        assertTrue(output.contains("[done] Select regions (10.0s)"));
        assertTrue(output.contains("[done] Check annotation cache (1.0s)"));
        assertTrue(output.contains("Finished in 3.0s (excluding interactive selection)"));
        assertTrue(output.contains("Interactive selection: 10.0s"));
    }

    @Test
    void reportsFailedStageWithoutClaimingItCompleted() {
        var console = new ByteArrayOutputStream();
        var clock = new AtomicLong();
        var progress = new CliProgress(new PrintStream(console, true), clock::get);
        progress.start(ProcessingStage.MATCH_SLOTS);
        clock.set(2_000_000_000L);
        progress.finish(false);

        String output = console.toString(UTF_8);
        assertTrue(output.contains("[failed] Match pieces to board slots (2.0s)"));
        assertTrue(output.contains("Processing time before failure: 2.0s"));
        assertFalse(output.contains("[done] Match pieces"));
        assertFalse(output.contains("Finished in "));
    }

    @Test
    void reportsTheFailedStageWhenSolveInputIsMissing(@TempDir Path directory) {
        var console = new ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new PrintStream(console, true));
            assertThrows(IOException.class,
                    () -> JigsawSolverCli.run(new String[]{"solve", directory.toString()}));
        } finally {
            System.setOut(original);
        }

        assertTrue(console.toString(UTF_8).contains("[failed] Load inputs and check solve cache"));
        assertFalse(console.toString(UTF_8).contains("Finished in "));
    }

    @Test
    void solveCacheDistinguishesTheDefaultAndExplicitAlgorithms(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        assertEquals(0, JigsawSolverCli.run(new String[]{
                "generate", "puzzle", puzzle.toString(), "-white", "-pieces", "4", "-seed", "42",
                "-completion", "50"
        }));
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals(0, JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-gif"}));
        var first = json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals("best-buddy", first.path("algorithm").asText());
        String firstAnimation = first.path("animation").asText();
        assertEquals(0,
                JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-gif", "-algorithm", "best-buddy"}));
        assertEquals(firstAnimation,
                json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile()).path("animation").asText());
        assertEquals(0, JigsawSolverCli.run(new String[]{"solve", puzzle.toString(), "-gif", "-algorithm", "genetic"}));
        var second = json.readTree(puzzle.resolve("generated").resolve("matches.json").toFile());
        assertEquals("genetic", second.path("algorithm").asText());
        assertNotEquals(firstAnimation, second.path("animation").asText());
    }

    @Test
    void annotateForceRerunsSavedRegions(@TempDir Path directory) throws Exception {
        Path photo = directory.resolve("photo.png");
        Path output = directory.resolve("annotations");
        BufferedImage image = new BufferedImage(200, 160, BufferedImage.TYPE_3BYTE_BGR);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(new java.awt.Color(150, 70, 20));
            graphics.fillRect(0, 0, 200, 160);
            graphics.setColor(new java.awt.Color(30, 80, 220));
            graphics.fillRect(40, 30, 121, 101);
        } finally {
            graphics.dispose();
        }
        ImageIO.write(image, "png", photo.toFile());
        var regions = new JigsawImageService.AnnotationRegions(
                List.of(new JigsawImageService.AnnotationPoint(40, 30),
                        new JigsawImageService.AnnotationPoint(160, 30),
                        new JigsawImageService.AnnotationPoint(160, 130),
                        new JigsawImageService.AnnotationPoint(40, 130)),
                List.of(new JigsawImageService.AnnotationPoint(10, 10),
                        new JigsawImageService.AnnotationPoint(190, 10),
                        new JigsawImageService.AnnotationPoint(190, 150),
                        new JigsawImageService.AnnotationPoint(10, 150)),
                List.of(new JigsawImageService.AnnotationPoint(60, 50),
                        new JigsawImageService.AnnotationPoint(120, 50),
                        new JigsawImageService.AnnotationPoint(120, 90),
                        new JigsawImageService.AnnotationPoint(60, 90)));
        Path detected = ProjectLayout.openOrCreate(output, null).detected();
        var result = new JigsawImageService().annotate(photo, detected, (preview, previous) -> regions);
        assertFalse(Files.exists(output.resolve("generated")));
        var console = new ByteArrayOutputStream();
        var original = System.out;
        try {
            System.setOut(new PrintStream(console, true));
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "annotate", photo.toString(), output.toString(), "-silent"
            }));
            assertTrue(console.toString(UTF_8).contains("Reusing cached annotation results"));
            assertTrue(console.toString(UTF_8).contains("[done] Load saved regions"));
            assertFalse(console.toString(UTF_8).contains("[stage] Detect loose pieces"));
            console.reset();
            assertEquals(0, JigsawSolverCli.run(new String[]{
                    "annotate", photo.toString(), output.toString(), "-silent", "-force",
                    "-annotation-algorithm", "threshold"
            }));
            assertTrue(console.toString(UTF_8).contains("[done] Detect loose pieces"));
            assertTrue(console.toString(UTF_8).contains("[done] Verify and publish annotation"));
        } finally {
            System.setOut(original);
        }
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        assertEquals("threshold", json.readTree(detected.resolve("annotations.json").toFile())
                .path("annotationAlgorithm").asText());
        String current = json.readTree(detected.resolve("annotations.json").toFile())
                .path("artifactDirectory").asText();
        assertNotEquals(result.previewPath().getParent(), detected.resolve(current));
    }

    @Test
    void parsesCommandsAndRejectsInvalidOptionsBeforeCallingTheImageLibrary() throws Exception {
        assertEquals(2, JigsawSolverCli.run(new String[0]));
        assertEquals(0, JigsawSolverCli.run(new String[]{"help"}));
        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{"unknown"}));
        assertTrue(exception.getMessage().contains("Unknown command"));
        for (String removedCommand : List.of("extract-reference", "analyze", "experiment-slots")) {
            IllegalArgumentException removed = assertThrows(
                    IllegalArgumentException.class, () -> JigsawSolverCli.run(new String[]{removedCommand}));
            assertTrue(removed.getMessage().contains("Unknown command"));
        }
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"annotate", "photo.png", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-unknown"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-gif", "-gif"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-no-flip", "-no-flip"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"annotate", "photo.png", "-force", "-force"}));
        for (String[] options : new String[][]{{"-annotation-algorithm"}, {"-annotation-algorithm", "wrong"},
                {"-annotation-algorithm", "auto", "-annotation-algorithm", "threshold"}}) {
            var args = new java.util.ArrayList<>(List.of("annotate", "photo.png"));
            args.addAll(List.of(options));
            assertThrows(IllegalArgumentException.class, () -> JigsawSolverCli.run(args.toArray(String[]::new)));
        }
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-force", "-force"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-min-score"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-algorithm"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-algorithm", "unknown"}));
        for (String removed : List.of("baseline", "lab-histogram")) {
            assertThrows(IllegalArgumentException.class,
                    () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-algorithm", removed}));
        }
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{
                        "solve", "annotations", "-algorithm", "genetic", "-algorithm", "best-buddy"
                }));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-min-score", "1.1"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "-min-margin", "NaN"}));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{
                        "solve", "annotations", "-min-score", "0.5", "-min-score", "0.6"
                }));
        assertThrows(IllegalArgumentException.class,
                () -> JigsawSolverCli.run(new String[]{"solve", "annotations", "one.png", "two.png"}));
    }

    @Test
    void printsVersionDerivedFromGitTags() throws IOException {
        var console = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(console, true, UTF_8));
            assertEquals(0, JigsawSolverCli.run(new String[]{"--version"}));
        } finally {
            System.setOut(original);
        }
        assertTrue(console.toString(UTF_8).trim().matches(
                "Jigsaw Solver version: v\\d+\\.\\d+\\.\\d+(?:-\\d+-g[0-9a-f]+)?(?:-dirty)?"));
    }
}
