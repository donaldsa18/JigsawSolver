package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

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
        assertTrue(colorResult.colorAvailable());
        assertFalse(colorResult.candidates().isEmpty());
        assertNotNull(colorResult.candidates().get(0).colorSimilarity());

        var colorAnnotations = (com.fasterxml.jackson.databind.node.ObjectNode)
                json.readTree(colored.resolve("annotations.json").toFile());
        colorAnnotations.remove("artworkAvailable");
        json.writeValue(colored.resolve("annotations.json").toFile(), colorAnnotations);
        assertTrue(service.solveWithoutPublishing(colored, options).colorAvailable());

        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode)
                json.readTree(white.resolve("annotations.json").toFile());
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
        var publishing = new JigsawImageService(message -> { }, stage -> { }, renderer);
        publishing.solve(white, options);
        publishing.solve(white, options);
        assertEquals(1, renderCount.get());
        var groundTruth = (com.fasterxml.jackson.databind.node.ObjectNode)
                json.readTree(white.resolve("ground-truth.json").toFile());
        groundTruth.put("mode", "image");
        json.writeValue(white.resolve("ground-truth.json").toFile(), groundTruth);
        publishing.solve(white, options);
        assertEquals(2, renderCount.get());
        assertTrue(json.readTree(white.resolve("matches.json").toFile())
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
        var service = new JigsawImageService(message -> { }, stage -> { }, request -> {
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
        assertTrue(without.note().contains("No reference image"));
        service.solve(puzzle, options);
        service.solve(puzzle, options);
        assertEquals(1, rendererCount.get());
        assertTrue(json.readTree(puzzle.resolve("matches.json").toFile()).path("referenceImage").isNull());

        var withReference = service.solveWithoutPublishing(puzzle,
                new JigsawImageService.SolveOptions(reference, true, false, 0, 0));
        assertEquals(reference.toAbsolutePath().normalize(), withReference.referenceImage());
        assertTrue(withReference.colorAvailable());
        assertNotNull(withReference.candidates().get(0).colorSimilarity());
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(puzzle,
                new JigsawImageService.SolveOptions(directory.resolve("missing.png"), true, false, 0, 0)));

        annotations.remove("referenceAvailable");
        json.writeValue(annotationPath.toFile(), annotations);
        assertTrue(service.solveWithoutPublishing(puzzle, options).colorAvailable());
        annotations.put("referenceAvailable", "false");
        json.writeValue(annotationPath.toFile(), annotations);
        assertThrows(IOException.class, () -> service.solveWithoutPublishing(puzzle, options));
        annotations.put("referenceAvailable", true);
        json.writeValue(annotationPath.toFile(), annotations);
        Files.delete(reference);
        Files.delete(artifacts.resolve("reference-image.jpg"));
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
        for (int percentage : new int[] {0, 25, 50, 100}) {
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
            if (placed == 4) {
                assertThrows(IOException.class,
                        () -> SyntheticPuzzle.evaluate(puzzle, JigsawImageService.SolveAlgorithm.BASELINE));
            } else if (placed == 0) {
                var result = SyntheticPuzzle.evaluate(puzzle, JigsawImageService.SolveAlgorithm.BASELINE);
                assertEquals(4, result.slots());
            }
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
        for (int percentage : new int[] {0, 4, 24, 60, 64, 68, 84, 100}) {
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
        for (int[] dimensions : new int[][] {{3, 6}, {6, 3}}) {
            int rows = dimensions[0];
            int columns = dimensions[1];
            for (int percentage : new int[] {39, 89}) {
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
            Mat whitePiece = Imgcodecs.imread(whiteArtifacts.resolve("pieces").resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            Mat colorPiece = Imgcodecs.imread(colorArtifacts.resolve("pieces").resolve(placement.pieceId() + ".png").toString(),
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
        var baseline = SyntheticPuzzle.evaluate(white, JigsawImageService.SolveAlgorithm.BASELINE);
        var histogram = SyntheticPuzzle.evaluate(white, JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM);
        assertFalse(baseline.artworkAvailable());
        assertEquals(baseline.top1(), histogram.top1());
        assertEquals(baseline.top3(), histogram.top3());
        assertEquals(baseline.correctAssigned(), histogram.correctAssigned());
        assertEquals(whitePuzzle.placements().size(), baseline.slots());
        assertTrue(baseline.top1() <= baseline.top3());
        if (baseline.meanTop1RotationErrorDegrees() != null) {
            assertTrue(baseline.meanTop1RotationErrorDegrees() >= 0);
            assertTrue(baseline.meanTop1RotationErrorDegrees() <= 180);
        }
        var colorResult = SyntheticPuzzle.evaluate(colored, JigsawImageService.SolveAlgorithm.LAB_HISTOGRAM);
        assertTrue(colorResult.artworkAvailable());
        assertEquals(colorPuzzle.placements().size(), colorResult.slots());

        Path legacy = Files.createDirectory(directory.resolve("legacy"));
        for (String file : new String[] {"ground-truth.json", "board.png", "reference.png", "workspace.png"}) {
            Files.copy(whiteArtifacts.resolve(file), legacy.resolve(file));
        }
        Path legacyPieces = Files.createDirectory(legacy.resolve("pieces"));
        for (var placement : whitePuzzle.placements()) {
            String filename = placement.pieceId() + ".png";
            Files.copy(whiteArtifacts.resolve("pieces").resolve(filename), legacyPieces.resolve(filename));
        }
        var legacyResult = SyntheticPuzzle.evaluate(legacy, JigsawImageService.SolveAlgorithm.BASELINE);
        assertEquals(baseline.top1(), legacyResult.top1());
        assertEquals(baseline.slots(), legacyResult.slots());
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
        var result = SyntheticPuzzle.evaluate(puzzle, JigsawImageService.SolveAlgorithm.BASELINE);
        assertTrue(result.artworkAvailable());
        assertEquals(dataset.placements().size(), result.slots());
    }

    @Test
    void rotatedPiecesRetainTheirFullSilhouettesAcrossSeeds(@TempDir Path directory) throws Exception {
        for (long seed : new long[] {1, 21, 100}) {
            Path puzzle = directory.resolve("puzzle-" + seed);
            var dataset = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(6, 6, seed, null));
            Path artifacts = artifactDirectory(puzzle);
            for (var placement : dataset.placements()) {
                Mat piece = Imgcodecs.imread(artifacts.resolve("pieces").resolve(placement.pieceId() + ".png").toString(),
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
        assertThrows(IOException.class, () -> SyntheticPuzzle.evaluate(
                directory.resolve("missing"), JigsawImageService.SolveAlgorithm.BASELINE));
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
        assertEquals(second.placements().size(),
                SyntheticPuzzle.evaluate(puzzle, JigsawImageService.SolveAlgorithm.BASELINE).slots());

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
        var annotations = (com.fasterxml.jackson.databind.node.ObjectNode)
                json.readTree(puzzle.resolve("annotations.json").toFile());
        annotations.put("artifactDirectory", "runs/synthetic");
        annotations.remove(java.util.List.of("historyFormatVersion", "report", "previousRuns"));
        json.writeValue(puzzle.resolve("annotations.json").toFile(), annotations);

        var regenerated = SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(3, 3, 43, null, 50));
        var current = json.readTree(puzzle.resolve("annotations.json").toFile());
        assertEquals("runs/synthetic", current.path("previousRuns").get(0).path("artifactDirectory").asText());
        assertTrue(Files.isRegularFile(puzzle.resolve("ground-truth.json")));
        assertEquals(regenerated.placements().size(),
                SyntheticPuzzle.evaluate(puzzle, JigsawImageService.SolveAlgorithm.BASELINE).slots());
    }

    private static Path artifactDirectory(Path puzzle) throws IOException {
        var annotations = new ObjectMapper().readTree(puzzle.resolve("annotations.json").toFile());
        return puzzle.resolve(annotations.path("artifactDirectory").asText());
    }
}
