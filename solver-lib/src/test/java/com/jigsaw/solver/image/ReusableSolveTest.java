package com.jigsaw.solver.image;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReusableSolveTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rejectsInvalidSavedInputsBeforePreparingAssets(@TempDir Path directory) throws Exception {
        Path annotations = directory.resolve("annotations.json");
        var stages = new java.util.ArrayList<JigsawImageService.ProcessingStage>();
        var service = new JigsawImageService(message -> {
        }, stages::add);
        var options = JigsawImageService.SolveOptions.defaults();
        Files.writeString(annotations, "{\"formatVersion\":1,\"pieceCandidates\":[]}");
        IOException incomplete = assertThrows(IOException.class, () -> service.inspectReadiness(directory, options));
        assertTrue(incomplete.getMessage().contains("Unsupported or incomplete annotation format"));
        assertEquals(List.of(JigsawImageService.ProcessingStage.SOLVE_INPUTS), stages);

        Files.writeString(annotations,
                "{\"formatVersion\":1,\"pieceCandidates\":[],\"artifactDirectory\":\"../outside\"}");
        IOException invalidPath = assertThrows(IOException.class, () -> service.inspectReadiness(directory, options));
        assertTrue(invalidPath.getMessage().contains("Invalid annotation artifact directory"));
        Files.createDirectories(directory.resolve("runs").resolve("fixture"));
        Files.writeString(annotations, "{\"formatVersion\":1,\"pieceCandidates\":[],"
                + "\"artifactDirectory\":\"runs/fixture\",\"referenceAvailable\":false,"
                + "\"referenceImage\":{\"x\":0,\"y\":0,\"width\":1,\"height\":1}}");
        IOException inconsistent = assertThrows(IOException.class, () -> service.inspectReadiness(directory, options));
        assertTrue(inconsistent.getMessage().contains("reference unavailable but contain reference regions"));
    }

    @Test
    void preparationReportsMissingWorkspaceAndRejectsEscapingCutout(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path annotationPath = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(annotationPath.toFile());
        Path artifacts = puzzle.resolve(annotations.path("artifactDirectory").asText());
        Files.delete(artifacts.resolve("loose-pieces-rectified.jpg"));
        var stages = new java.util.ArrayList<JigsawImageService.ProcessingStage>();
        var service = new JigsawImageService(message -> {
        }, stages::add);
        var options = JigsawImageService.SolveOptions.defaults();
        var readiness = service.inspectReadiness(puzzle, options);
        assertTrue(readiness.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.MISSING_WORKSPACE));
        assertEquals(List.of(JigsawImageService.ProcessingStage.SOLVE_INPUTS), stages);
        assertEquals(readiness, assertThrows(PuzzleNotReadyException.class,
                () -> service.solveWithoutPublishing(puzzle, options)).readiness());
        assertEquals(List.of(JigsawImageService.ProcessingStage.SOLVE_INPUTS,
                JigsawImageService.ProcessingStage.SOLVE_INPUTS, JigsawImageService.ProcessingStage.LOAD_SOLVE_DATA),
                stages);

        ((ObjectNode) annotations.withArray("pieceCandidates").get(1)).put("imageFile", "../outside.png");
        JSON.writeValue(annotationPath.toFile(), annotations);
        IOException error = assertThrows(IOException.class, () -> service.inspectReadiness(puzzle, options));
        assertTrue(error.getMessage().contains("Piece image path escapes the annotation folder"));
    }

    @Test
    void solvesWithoutDesktopRendererOrPublishedFiles(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 50));
        JigsawImageService service = new JigsawImageService();
        var defaults = JigsawImageService.SolveOptions.defaults();
        assertEquals(JigsawImageService.SolveAlgorithm.BEST_BUDDY, defaults.algorithm());
        assertEquals(defaults.algorithm(), new JigsawImageService.SolveOptions(null, false, false, 0, 0).algorithm());
        var result = service.solveWithoutPublishing(puzzle, defaults);
        assertEquals(2, result.detectedPieces().size());
        assertEquals(2, result.suggestions().size());
        assertTrue(result.note().contains("Algorithm: best-buddy"));
        assertEquals(2, result.validation().placements().size());
        assertTrue(result.validation().note().contains("not proof"));
        assertFalse(Files.exists(puzzle.resolve("matches.json")));

        IOException error = assertThrows(IOException.class,
                () -> service.solve(puzzle, defaults));
        assertTrue(error.getMessage().contains("No solve renderer"));
    }

    @Test
    void preflightReportsValidGeneratedGridWithoutPublishing(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("valid");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var service = new JigsawImageService();
        var options = JigsawImageService.SolveOptions.defaults();
        var readiness = service.inspectReadiness(puzzle, options);
        assertTrue(readiness.ready(), readiness.issues().toString());
        assertEquals(PuzzleReadiness.GridProvenance.EXACT, readiness.grid().provenance());
        assertEquals(4, readiness.cells().size());
        assertEquals(4, readiness.expectedLoosePieces());
        assertEquals(4, readiness.detectedLoosePieces());
        assertEquals(4, readiness.empty());
        assertTrue(readiness.capabilities().fixedPlacements());
        assertFalse(Files.exists(puzzle.resolve("matches.json")));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ObjectNode trace = (ObjectNode) annotations.path("boardTrace");
        trace.put("note", "Grid inferred from board image seams.");
        JSON.writeValue(path.toFile(), annotations);
        assertEquals(PuzzleReadiness.GridProvenance.EXACT,
                service.inspectReadiness(puzzle, options).grid().provenance());
        trace.put("gridProvenance", "INFERRED");
        JSON.writeValue(path.toFile(), annotations);
        assertEquals(PuzzleReadiness.GridProvenance.INFERRED,
                service.inspectReadiness(puzzle, options).grid().provenance());
        trace.remove("gridProvenance");
        trace.put("note", "Generated synthetic board with known slots.");
        JSON.writeValue(path.toFile(), annotations);
        assertEquals(PuzzleReadiness.GridProvenance.UNKNOWN,
                service.inspectReadiness(puzzle, options).grid().provenance());
    }

    @Test
    void reportsDuplicateAndEachBadCutoutAndThrowsTypedSolveFailure(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("broken");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path annotationPath = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(annotationPath.toFile());
        var candidates = annotations.withArray("pieceCandidates");
        var first = (ObjectNode) candidates.get(0);
        var second = (ObjectNode) candidates.get(1);
        second.put("id", first.path("id").asText());
        second.put("imageFile", "missing-cutout.png");
        Path artifacts = puzzle.resolve(annotations.path("artifactDirectory").asText());
        Path invalid = artifacts.resolve(candidates.get(2).path("imageFile").asText());
        Path empty = artifacts.resolve(candidates.get(3).path("imageFile").asText());
        ((ObjectNode) candidates.get(2)).putNull("rectifiedBounds");
        ((ObjectNode) candidates.get(3)).putNull("id");
        Mat rgb = new Mat(16, 16, CvType.CV_8UC3, new Scalar(0, 0, 0));
        Mat transparent = Mat.zeros(16, 16, CvType.CV_8UC4);
        try {
            assertTrue(Imgcodecs.imwrite(invalid.toString(), rgb));
            assertTrue(Imgcodecs.imwrite(empty.toString(), transparent));
        } finally {
            rgb.release();
            transparent.release();
        }
        JSON.writeValue(annotationPath.toFile(), annotations);
        var service = new JigsawImageService();
        var options = JigsawImageService.SolveOptions.defaults();
        var report = service.inspectReadiness(puzzle, options);
        assertFalse(report.ready());
        assertEquals(4, report.detectedLoosePieces());
        var codes = report.issues().stream().map(PuzzleReadiness.Issue::code).toList();
        assertTrue(codes.containsAll(List.of(PuzzleReadiness.IssueCode.DUPLICATE_ID,
                PuzzleReadiness.IssueCode.MISSING_CUTOUT, PuzzleReadiness.IssueCode.INVALID_CUTOUT,
                PuzzleReadiness.IssueCode.EMPTY_CUTOUT, PuzzleReadiness.IssueCode.INVALID_ID,
                PuzzleReadiness.IssueCode.INVALID_CANDIDATE)), codes.toString());
        assertTrue(report.issues().stream().allMatch(issue -> !issue.action().isBlank()));
        var error = assertThrows(PuzzleNotReadyException.class, () -> service.solveWithoutPublishing(puzzle, options));
        assertEquals(report, error.readiness());
        assertEquals(report, assertThrows(PuzzleNotReadyException.class,
                () -> service.solve(puzzle, options)).readiness());
        var publishing = new JigsawImageService(ignored -> {
        }, ignored -> {
        },
                request -> {
                    throw new AssertionError("A rejected puzzle must not be rendered");
                });
        assertEquals(report, assertThrows(PuzzleNotReadyException.class,
                () -> publishing.solve(puzzle, options)).readiness());
        assertFalse(Files.exists(puzzle.resolve("matches.json")));
    }

    @Test
    void preflightReportsUncertainCellWithoutInventoryAdvice(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("uncertain");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path annotationPath = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(annotationPath.toFile());
        var candidates = annotations.withArray("pieceCandidates");
        candidates.remove(0);
        JSON.writeValue(annotationPath.toFile(), annotations);
        Path foregroundPath = puzzle.resolve(annotations.path("artifactDirectory").asText())
                .resolve("board-gap-outline.png");
        Mat image = Imgcodecs.imread(foregroundPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat alpha = new Mat();
        Mat half = null;
        try {
            Core.extractChannel(image, alpha, 3);
            alpha.setTo(new Scalar(0));
            half = alpha.submat(new Rect(24, 24, 8, 16));
            half.setTo(new Scalar(255));
            Core.insertChannel(alpha, image, 3);
            assertTrue(Imgcodecs.imwrite(foregroundPath.toString(), image));
        } finally {
            if (half != null)
                half.release();
            alpha.release();
            image.release();
        }
        var report = new JigsawImageService().inspectReadiness(puzzle, JigsawImageService.SolveOptions.defaults());
        assertEquals(1, report.uncertain());
        assertEquals(PuzzleReadiness.CellState.UNCERTAIN, report.cells().get(0).state());
        assertTrue(report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.UNCERTAIN_OCCUPANCY));
        assertEquals(-1, report.expectedLoosePieces());
        assertFalse(report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.INVENTORY_MISMATCH));
    }

    @Test
    void countHintsRejectImplausibleGridsWithoutInventoryAdvice(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("count-hint");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(4, 4, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ObjectNode trace = (ObjectNode) annotations.path("boardTrace");
        ObjectNode progress = (ObjectNode) trace.path("progress");
        trace.put("gridProvenance", "INFERRED");
        var service = new JigsawImageService();
        var hints = new JigsawImageService.GridHint(1000, null, null);
        var options = new JigsawImageService.SolveOptions(null, false, false, 0, 0,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, false, hints);
        for (int[] grid : new int[][]{{4, 4}, {20, 30}}) {
            progress.put("rows", grid[0]);
            progress.put("columns", grid[1]);
            progress.put("totalPieces", grid[0] * grid[1]);
            JSON.writeValue(path.toFile(), annotations);
            var report = service.inspectReadiness(puzzle, options);
            assertFalse(report.ready());
            assertEquals(-1, report.expectedLoosePieces());
            assertTrue(report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.UNRELIABLE_GRID));
            assertFalse(
                    report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.INVENTORY_MISMATCH));
            assertEquals(report, assertThrows(PuzzleNotReadyException.class,
                    () -> service.solveWithoutPublishing(puzzle, options)).readiness());
        }
    }

    @Test
    void inferredGridNeedsExplicitDimensionsAndMustMatchAllHints(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("grid-hint");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(4, 4, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ((ObjectNode) annotations.path("boardTrace")).put("gridProvenance", "INFERRED");
        JSON.writeValue(path.toFile(), annotations);
        var service = new JigsawImageService();
        assertFalse(service.inspectReadiness(puzzle, JigsawImageService.SolveOptions.defaults()).ready());
        var countOnly = new JigsawImageService.GridHint(16, null, null);
        var dimensions = new JigsawImageService.GridHint(16, 4, 4);
        var wrongDimensions = new JigsawImageService.GridHint(16, 2, 8);
        assertFalse(service.inspectReadiness(puzzle, hinted(countOnly)).ready());
        assertTrue(service.inspectReadiness(puzzle, hinted(dimensions)).ready());
        assertFalse(service.inspectReadiness(puzzle, hinted(wrongDimensions)).ready());
        assertThrows(IllegalArgumentException.class, () -> new JigsawImageService.GridHint(15, 4, 4));
        assertThrows(IllegalArgumentException.class, () -> new JigsawImageService.GridHint(null, 4, null));
        assertThrows(IllegalArgumentException.class, () -> new JigsawImageService.GridHint(null, 1, 4));
        assertThrows(IllegalArgumentException.class, () -> new JigsawImageService.GridHint(null, 100000, 100000));
    }

    @Test
    void explicitEstimateAllowsInferredGridButNotConflictingCountOrMissingInputs(@TempDir Path directory)
            throws Exception {
        Path puzzle = directory.resolve("grid-estimate");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(4, 4, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ((ObjectNode) annotations.path("boardTrace")).put("gridProvenance", "INFERRED");
        JSON.writeValue(path.toFile(), annotations);
        var service = new JigsawImageService();
        var estimate = hinted(new JigsawImageService.GridHint(null, null, null, true));
        assertTrue(service.inspectReadiness(puzzle, estimate).ready());
        assertTrue(service.solveWithoutPublishing(puzzle, estimate).note().contains("unverified"));
        assertFalse(service.inspectReadiness(puzzle,
                hinted(new JigsawImageService.GridHint(1000, null, null, true))).ready());
        annotations.put("confirmedPieceCount", 1000);
        JSON.writeValue(path.toFile(), annotations);
        assertFalse(service.inspectReadiness(puzzle, estimate).ready());
        annotations.remove("confirmedPieceCount");
        JSON.writeValue(path.toFile(), annotations);
        Files.delete(puzzle.resolve(annotations.path("artifactDirectory").asText()).resolve("board-region.jpg"));
        assertFalse(service.inspectReadiness(puzzle, estimate).ready());
        assertThrows(IllegalArgumentException.class, () -> new JigsawImageService.GridHint(null, 4, 4, true));
    }

    @Test
    void nominalCountDoesNotConflictWithAnExplicitlyAcceptedInferredGrid(@TempDir Path directory)
            throws Exception {
        Path puzzle = directory.resolve("nominal-grid");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(4, 4, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ((ObjectNode) annotations.path("boardTrace")).put("gridProvenance", "INFERRED");
        annotations.put("nominalPieceCount", 15);
        JSON.writeValue(path.toFile(), annotations);
        var service = new JigsawImageService();
        assertFalse(service.inspectReadiness(puzzle, JigsawImageService.SolveOptions.defaults()).ready());
        var accepted = hinted(new JigsawImageService.GridHint(null, null, null, true));
        assertTrue(service.inspectReadiness(puzzle, accepted).ready());
        assertTrue(service.solveWithoutPublishing(puzzle, accepted).note().contains("unverified"));
    }

    @Test
    void overlappingReferenceMakesOccupancyAndInventoryUnknown(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("occluded");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(4, 4, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ObjectNode reference = annotations.putObject("referenceImage");
        reference.put("x", 40).put("y", 40).put("width", 50).put("height", 50);
        Path foregroundPath = puzzle.resolve(annotations.path("artifactDirectory").asText())
                .resolve("board-gap-outline.png");
        Mat foreground = Imgcodecs.imread(foregroundPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat alpha = new Mat();
        Mat box = null;
        try {
            Core.extractChannel(foreground, alpha, 3);
            box = alpha.submat(new Rect(28, 28, 50, 50));
            box.setTo(new Scalar(255));
            Core.insertChannel(alpha, foreground, 3);
            assertTrue(Imgcodecs.imwrite(foregroundPath.toString(), foreground));
        } finally {
            if (box != null)
                box.release();
            alpha.release();
            foreground.release();
        }
        JSON.writeValue(path.toFile(), annotations);
        var report = new JigsawImageService().inspectReadiness(puzzle,
                hinted(new JigsawImageService.GridHint(16, 4, 4)));
        assertFalse(report.ready());
        assertTrue(report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.REFERENCE_OCCLUSION));
        assertEquals(-1, report.expectedLoosePieces());
        assertEquals(0, report.occupied());
        assertEquals(0, report.empty());
        assertEquals(16, report.uncertain());
        assertTrue(report.cells().stream().allMatch(c -> c.state() == PuzzleReadiness.CellState.UNCERTAIN));
        assertFalse(report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.INVENTORY_MISMATCH));
        foreground = Imgcodecs.imread(foregroundPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        alpha = new Mat();
        try {
            Core.extractChannel(foreground, alpha, 3);
            alpha.setTo(new Scalar(0));
            Core.insertChannel(alpha, foreground, 3);
            assertTrue(Imgcodecs.imwrite(foregroundPath.toString(), foreground));
        } finally {
            alpha.release();
            foreground.release();
        }
        reference.put("x", 300);
        JSON.writeValue(path.toFile(), annotations);
        var outside = new JigsawImageService().inspectReadiness(puzzle,
                hinted(new JigsawImageService.GridHint(16, 4, 4)));
        assertTrue(outside.ready(), outside.issues().toString());
        assertEquals(16, outside.expectedLoosePieces());

        for (int[][] corners : new int[][][]{
                {{300, 40}, {310, 40}, {320, 40}, {330, 40}},
                {{300, 40}, {330, 70}, {330, 40}, {300, 70}}
        }) {
            var polygon = annotations.putArray("referenceCorners");
            for (int[] point : corners) {
                polygon.addObject().put("x", point[0]).put("y", point[1]);
            }
            JSON.writeValue(path.toFile(), annotations);
            var invalid = new JigsawImageService().inspectReadiness(puzzle,
                    hinted(new JigsawImageService.GridHint(16, 4, 4)));
            assertFalse(invalid.ready());
            assertEquals(-1, invalid.expectedLoosePieces());
            assertTrue(invalid.issues().stream()
                    .anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.REFERENCE_OCCLUSION));
        }
    }

    @Test
    void trustedPartialBoardStillReportsRealInventoryMismatch(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("partial-inventory");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 50));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        annotations.withArray("pieceCandidates").remove(0);
        JSON.writeValue(path.toFile(), annotations);
        var report = new JigsawImageService().inspectReadiness(puzzle, JigsawImageService.SolveOptions.defaults());
        assertEquals(2, report.occupied());
        assertEquals(2, report.expectedLoosePieces());
        assertEquals(1, report.detectedLoosePieces());
        assertTrue(report.issues().stream().anyMatch(i -> i.code() == PuzzleReadiness.IssueCode.INVENTORY_MISMATCH));
        assertTrue(report.ready(), report.issues().toString());
    }

    private static JigsawImageService.SolveOptions hinted(JigsawImageService.GridHint hint) {
        return new JigsawImageService.SolveOptions(null, false, false, 0, 0,
                JigsawImageService.SolveAlgorithm.BEST_BUDDY, false, hint);
    }

    @Test
    void missingBoardAndWorkspaceAreReportedAsPreconditions(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("missing");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        var annotations = JSON.readTree(puzzle.resolve("annotations.json").toFile());
        Path artifacts = puzzle.resolve(annotations.path("artifactDirectory").asText());
        Files.delete(artifacts.resolve("board-region.jpg"));
        Files.delete(artifacts.resolve("loose-pieces-rectified.jpg"));
        var service = new JigsawImageService();
        var options = JigsawImageService.SolveOptions.defaults();
        var report = service.inspectReadiness(puzzle, options);
        var codes = report.issues().stream().map(PuzzleReadiness.Issue::code).toList();
        assertTrue(codes.contains(PuzzleReadiness.IssueCode.MISSING_BOARD));
        assertTrue(codes.contains(PuzzleReadiness.IssueCode.MISSING_WORKSPACE));
        assertEquals(-1, report.expectedLoosePieces());
        assertEquals(report, assertThrows(PuzzleNotReadyException.class,
                () -> service.solveWithoutPublishing(puzzle, options)).readiness());
    }

    @Test
    void persistedTransformsReplaceEstimatedPhotoPieceScaling(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("transforms");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        annotations.put("photo", "transform-fixture.png");
        annotations.putNull("estimatedPieceSize");
        ((ObjectNode) annotations.path("boardTrace")).putNull("estimatedPieceSize");
        JSON.writeValue(path.toFile(), annotations);
        var service = new JigsawImageService();
        var options = JigsawImageService.SolveOptions.defaults();
        var readiness = service.inspectReadiness(puzzle, options);
        assertTrue(readiness.ready(), readiness.issues().toString());
        var solved = service.solveWithoutPublishing(puzzle, options);
        assertEquals(solved.suggestions().size(), solved.validation().placements().size());

        annotations.remove("coordinateMetadata");
        JSON.writeValue(path.toFile(), annotations);
        var legacy = service.inspectReadiness(puzzle, options);
        assertFalse(legacy.ready());
        assertTrue(legacy.issues().stream().anyMatch(issue -> issue.code() == PuzzleReadiness.IssueCode.INVALID_SCALE));
    }

    @Test
    void rejectsNonuniformCutoutTransformsInsteadOfGuessingAScale(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("nonuniform");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        Path path = puzzle.resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) JSON.readTree(path.toFile());
        ObjectNode transform = (ObjectNode) annotations.withArray("pieceCandidates").get(0)
                .path("canonicalToWorkspace");
        transform.withArray("matrix").set(0, JSON.getNodeFactory().numberNode(2));
        JSON.writeValue(path.toFile(), annotations);
        var report = new JigsawImageService().inspectReadiness(puzzle, JigsawImageService.SolveOptions.defaults());
        assertFalse(report.ready());
        assertTrue(report.issues().stream().anyMatch(issue -> issue.code() == PuzzleReadiness.IssueCode.INVALID_SCALE
                && issue.message().contains("uniform")));
    }

    @Test
    void retainsMatcherOrderWhenPlacementFittingIsUnavailable() {
        var first = new BoardSlotMatch(
                "slot-0002", "first", 0, 1, 0, null, 0.9, 1, 0.4, true);
        var rejected = new BoardSlotMatch(
                "slot-0001", "rejected", 0, 1, 0, null, 0.8, 1, 0.2, false);
        var second = new BoardSlotMatch(
                "slot-0001", "second", 0, 1, 0, null, 0.7, 2, 0.2, true);
        var report = new BoardSlotReport(
                null, null, 2, false, "", List.of(first, rejected, second));
        var result = new BoardMatchingStage.Result(report, null);
        assertEquals(List.of(first, second), result.suggestions());
    }

    @Test
    void screensEveryAssemblerWithoutPublishing(@TempDir Path directory) throws Exception {
        Path puzzle = directory.resolve("puzzle");
        SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(2, 2, 42, null, 0));
        JigsawImageService service = new JigsawImageService();
        for (var algorithm : JigsawImageService.SolveAlgorithm.values()) {
            var result = service.solveWithoutPublishing(puzzle,
                    new JigsawImageService.SolveOptions(null, false, false, 0, 0, algorithm));
            assertEquals(result.suggestions().size(), result.validation().placements().size(), algorithm.cliName());
            assertTrue(result.note().contains("Post-assembly geometry screen"), algorithm.cliName());
            assertFalse(Files.exists(puzzle.resolve("matches.json")));
        }
    }
}
