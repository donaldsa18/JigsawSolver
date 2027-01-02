package com.jigsaw.solver.cli;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.SyntheticPuzzle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneSolveEvaluationTest {
    @Test
    void endToEndEvaluationReportsMeasuredDetectionAndSolverStages(@TempDir Path directory) throws Exception {
        Path annotationDirectory = directory.resolve("evaluated");
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        int exit;
        try {
            System.setOut(new PrintStream(output, true));
            exit = JigsawSolverCli.run(new String[]{
                    "evaluate", "scene", annotationDirectory.toString(), "-white", "-pieces", "4",
                    "-seed", "42", "-completion", "50", "-algorithm", "genetic", "-json"
            });
        } finally {
            System.setOut(original);
        }
        var report = new ObjectMapper().readTree(output.toByteArray());
        assertEquals(42, report.path("seed").asInt());
        assertEquals(2, report.path("expectedRows").asInt());
        assertEquals(2, report.path("expectedColumns").asInt());
        assertEquals(2, report.path("expectedLoosePieces").asInt());
        assertEquals("known-scene-regions", report.path("regionSelection").asText());
        assertEquals("grabcut", report.path("annotationAlgorithm").asText());
        assertFalse(report.path("groundTruthUsedForSolving").asBoolean());
        assertTrue(report.path("annotationSeconds").asDouble() >= 0);
        assertTrue(report.path("totalSeconds").asDouble() >= report.path("annotationSeconds").asDouble());

        var segmentation = report.path("segmentation");
        assertTrue(segmentation.path("expectedPieces").asInt() == 2);
        assertTrue(segmentation.path("detectedPieces").asInt() >= 0);
        assertEquals(segmentation.path("matchedPieces").asInt(),
                segmentation.path("detectedToExpected").size());
        assertEquals(segmentation.path("expectedPieces").asInt() - segmentation.path("matchedPieces").asInt(),
                segmentation.path("missedPieces").asInt());
        assertEquals(segmentation.path("detectedPieces").asInt() - segmentation.path("matchedPieces").asInt(),
                segmentation.path("extraPieces").asInt());
        assertEquals(0.5, segmentation.path("matchIouThreshold").asDouble());
        assertTrue(segmentation.path("boundaryMetricScope").asText().contains("matched pairs only"));
        assertTrue(report.path("gridInference").path("correct").isBoolean()
                || report.path("gridInference").path("correct").isNull());
        assertEquals(4, report.path("generatorCoverageLimitations").size());
        assertEquals(1, report.path("solvers").size());
        var solver = report.path("solvers").get(0);
        assertEquals("genetic", solver.path("algorithm").asText());
        assertTrue(List.of("ok", "failed").contains(solver.path("status").asText()));
        if (solver.path("status").asText().equals("ok")) {
            assertEquals(2, solver.path("metrics").path("pieces").asInt());
            assertEquals(solver.path("metrics").path("solved").asBoolean(),
                    solver.path("assemblyCorrect").asBoolean());
            assertTrue(solver.path("seconds").isArray());
        } else {
            assertTrue(solver.path("error").isTextual());
        }
        assertEquals(exit == 0, report.path("errors").isEmpty()
                && !solver.path("status").asText().equals("failed"));

        output.reset();
        try {
            System.setOut(new PrintStream(output, true));
            JigsawSolverCli.run(new String[]{
                    "evaluate", "scene", annotationDirectory.toString(), "-white", "-pieces", "4",
                    "-seed", "42", "-completion", "50", "-algorithm", "zolver", "-json",
                    "-annotation-algorithm", "threshold"
            });
        } finally {
            System.setOut(original);
        }
        var thresholdReport = new ObjectMapper().readTree(output.toByteArray());
        assertEquals("threshold", thresholdReport.path("annotationAlgorithm").asText());
        assertEquals("threshold", thresholdReport.path("annotationMethod").asText());
        var unsupported = thresholdReport.path("solvers").get(0);
        assertEquals("unsupported", unsupported.path("status").asText());
        assertTrue(unsupported.path("error").asText().contains("unstarted"));

        Path puzzleDirectory = annotationDirectory.resolve("generated");
        var generated = SyntheticPuzzle.readGenerated(puzzleDirectory);
        Path sceneTruth = puzzleDirectory.resolve(generated.annotationArtifacts()).resolve("scene-ground-truth.json");
        var mapper = new ObjectMapper();
        JsonNode truth = mapper.readTree(sceneTruth.toFile());
        ObjectNode scoreAnnotations = (ObjectNode) mapper.readTree(
                annotationDirectory.resolve("detected").resolve("annotations.json").toFile());
        int actualBoardWidth = scoreAnnotations.path("boardTrace").path("boardWidth").asInt();
        int actualBoardHeight = scoreAnnotations.path("boardTrace").path("boardHeight").asInt();
        assertTrue(actualBoardWidth > 0 && actualBoardHeight > 0);
        assertTrue(actualBoardWidth != generated.boardWidth() || actualBoardHeight != generated.boardHeight(),
                "scene rectification should exercise a nonidentity board scale");
        var candidates = scoreAnnotations.putArray("pieceCandidates");
        Map<String, String> detectedToExpected = new HashMap<>();
        Map<String, JsonNode> outlines = new HashMap<>();
        for (JsonNode outline : truth.path("loosePieces")) {
            outlines.put(outline.path("id").asText(), outline);
        }
        var expected = GeneratedSolveEvaluation.expected(generated);
        var suggestions = new java.util.ArrayList<SlotMatch>();
        for (var placement : generated.dataset().placements()) {
            String detectedId = "scoring-" + placement.pieceId();
            JsonNode outline = outlines.get(placement.pieceId());
            ObjectNode candidate = candidates.addObject();
            candidate.put("id", detectedId);
            candidate.set("polygon", outline.path("polygon").deepCopy());
            candidate.put("canonicalRotationDegrees", 27.0);
            detectedToExpected.put(detectedId, placement.pieceId());
            var cell = expected.get(placement.pieceId()).cell();
            double x = (cell.column() + 0.5) * actualBoardWidth / generated.dataset().columns();
            double y = (cell.row() + 0.5) * actualBoardHeight / generated.dataset().rows();
            suggestions.add(match(detectedId, x, y, -(placement.rotationDegrees() + 27)));
        }
        Path scoreAnnotationsPath = directory.resolve("score-fixture.json");
        mapper.writeValue(scoreAnnotationsPath.toFile(), scoreAnnotations);
        var transformedScore = SceneSolveEvaluation.score(generated, sceneTruth, scoreAnnotationsPath,
                detectedToExpected, data(suggestions));
        assertTrue(transformedScore.poseAccuracyAvailable(), transformedScore.poseUnavailableReason());
        assertTrue(transformedScore.assemblyComplete());
        assertEquals(generated.dataset().placements().size(), transformedScore.metrics().correctPositions());
        assertEquals(generated.dataset().placements().size(), transformedScore.metrics().correctPoses());
        assertTrue(Boolean.TRUE.equals(transformedScore.assemblyCorrect()));

        ((ObjectNode) candidates.get(0)).remove("canonicalRotationDegrees");
        mapper.writeValue(scoreAnnotationsPath.toFile(), scoreAnnotations);
        var orientationUnavailable = SceneSolveEvaluation.score(generated, sceneTruth, scoreAnnotationsPath,
                detectedToExpected, data(suggestions));
        assertFalse(orientationUnavailable.poseAccuracyAvailable());
        assertTrue(orientationUnavailable.poseUnavailableReason().contains("of 2"));
        assertEquals(1, orientationUnavailable.poseScoredSuggestions());
        assertNull(orientationUnavailable.assemblyCorrect());
        assertNull(SceneSolveEvaluation.outputMetrics(
                orientationUnavailable.metrics(), orientationUnavailable).correctPoses());

        ObjectNode transformAnnotations = (ObjectNode) mapper.readTree(
                annotationDirectory.resolve("detected").resolve("annotations.json").toFile());
        var transformCandidates = transformAnnotations.putArray("pieceCandidates");
        ObjectNode coordinateMetadata = transformAnnotations.putObject("coordinateMetadata");
        coordinateMetadata.set("boardToWorkspace", transformMetadata(mapper, "board", actualBoardWidth,
                actualBoardHeight, 512, 512, 0));
        var transformSuggestions = new java.util.ArrayList<SlotMatch>();
        detectedToExpected.clear();
        for (var placement : generated.dataset().placements()) {
            String detectedId = "transform-" + placement.pieceId();
            double expectedRotation = placement.rotationDegrees() + 27;
            ObjectNode candidate = transformCandidates.addObject();
            candidate.put("id", detectedId);
            candidate.set("polygon", outlines.get(placement.pieceId()).path("polygon").deepCopy());
            // The export's inverse canonicalization does not include the generated piece pose.
            candidate.set("canonicalToWorkspace", transformMetadata(mapper, "canonical-cutout",
                    160, 160, 512, 512, -27));
            detectedToExpected.put(detectedId, placement.pieceId());
            var cell = expected.get(placement.pieceId()).cell();
            double x = (cell.column() + 0.5) * actualBoardWidth / generated.dataset().columns();
            double y = (cell.row() + 0.5) * actualBoardHeight / generated.dataset().rows();
            transformSuggestions.add(match(detectedId, x, y, -expectedRotation));
        }
        Path transformAnnotationsPath = directory.resolve("score-transform-fixture.json");
        mapper.writeValue(transformAnnotationsPath.toFile(), transformAnnotations);
        var metadataScore = SceneSolveEvaluation.score(generated, sceneTruth, transformAnnotationsPath,
                detectedToExpected, data(transformSuggestions));
        assertTrue(metadataScore.poseAccuracyAvailable(), metadataScore.poseUnavailableReason());
        assertEquals(generated.dataset().placements().size(), metadataScore.metrics().correctPositions());
        assertEquals(generated.dataset().placements().size(), metadataScore.metrics().correctPoses());
        assertTrue(Boolean.TRUE.equals(metadataScore.assemblyCorrect()));
    }

    @Test
    void reportsReadinessAndIndependentGeometryForAnOrdinaryFourByFourScene(@TempDir Path directory)
            throws Exception {
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            JigsawSolverCli.run(new String[]{
                    "evaluate", "scene", directory.resolve("scene").toString(),
                    "-white", "-pieces", "16", "-seed", "42", "-completion", "50",
                    "-algorithm", "genetic", "-json", "-annotation-algorithm", "auto",
                    "-no-board-pieces", "-board-annotation-algorithm", "none", "-grid", "4x4"
            });
        } finally {
            System.setOut(original);
        }
        var mapper = new ObjectMapper();
        JsonNode report = mapper.readTree(output.toByteArray());
        assertEquals(4, report.path("gridHint").path("rows").asInt());
        assertEquals(4, report.path("gridHint").path("columns").asInt());
        JsonNode solver = report.path("solvers").get(0);
        assertEquals("ok", solver.path("status").asText(), solver.path("error").asText());
        JsonNode segmentation = report.path("segmentation");
        int expected = segmentation.path("expectedPieces").asInt();
        boolean inventoryReady = segmentation.path("detectedPieces").asInt() == expected
                && segmentation.path("matchedPieces").asInt() == expected;
        assertEquals(inventoryReady, report.path("groundTruthAgreement").path("inventoryReady").asBoolean());
        assertTrue(solver.path("readiness").isObject());
        var defaults = SolveOptions.defaults();
        var readiness = new JigsawImageService().inspectReadiness(directory.resolve("scene").resolve("detected"),
                new SolveOptions(null, false, false, defaults.minimumScore(), defaults.minimumMargin(),
                        SolveAlgorithm.GENETIC, false, new JigsawImageService.GridHint(null, 4, 4)));
        assertEquals(mapper.valueToTree(readiness), solver.path("readiness"));
        assertTrue(List.of("CONSISTENT", "INCONSISTENT", "UNVERIFIED")
                .contains(solver.path("validation").path("status").asText()));
        assertEquals(solver.path("solverSuggestions").asInt(), solver.path("validation").path("placements").size());
    }

    @Test
    void incompleteInventoryDoesNotSuppressContourSolverEvaluation(@TempDir Path directory) throws Exception {
        var output = new ByteArrayOutputStream();
        PrintStream original = System.out;
        try {
            System.setOut(new PrintStream(output, true));
            JigsawSolverCli.run(new String[]{
                    "evaluate", "scene", directory.resolve("scene").toString(), "-white", "-pieces", "16",
                    "-seed", "42", "-completion", "80", "-algorithm", "genetic", "-json",
                    "-annotation-algorithm", "auto", "-board-annotation-algorithm", "none", "-grid", "4x4"
            });
        } finally {
            System.setOut(original);
        }
        var mapper = new ObjectMapper();
        JsonNode report = mapper.readTree(output.toByteArray());
        assertFalse(report.path("groundTruthUsedForSolving").asBoolean());
        Path annotationDirectory = directory.resolve("scene");
        Path annotationsPath = annotationDirectory.resolve("detected").resolve("annotations.json");
        ObjectNode annotations = (ObjectNode) mapper.readTree(annotationsPath.toFile());
        var generated = SyntheticPuzzle.readGenerated(annotationDirectory.resolve("generated"));
        var candidates = annotations.withArray("pieceCandidates");
        int retained = generated.dataset().placements().size() - 1;
        while (candidates.size() > retained) {
            candidates.remove(candidates.size() - 1);
        }
        mapper.writeValue(annotationsPath.toFile(), annotations);
        Path artifacts = annotationDirectory.resolve("generated").resolve(generated.annotationArtifacts());
        Path truth = artifacts.resolve("scene-ground-truth.json");
        var detection = SyntheticPuzzle.evaluateSceneDetailed(truth, annotationsPath);
        var metrics = detection.metrics();
        assertTrue(metrics.expectedPieces() != metrics.detectedPieces());
        var segmentation = new SceneSolveEvaluation.Segmentation(metrics.expectedPieces(), metrics.detectedPieces(),
                metrics.matchedPieces(), metrics.expectedPieces() - metrics.matchedPieces(),
                metrics.detectedPieces() - metrics.matchedPieces(), metrics.precision(), metrics.recall(),
                metrics.meanMatchedIntersectionOverUnion(), detection.matchIouThreshold(),
                detection.boundaryTolerancePixels(), "matched pairs", detection.boundaryPrecision(),
                detection.boundaryRecall(), detection.boundaryF1(), metrics.meanBoardCornerErrorPixels(),
                detection.detectedToExpected(), detection.missedPieceIds(), detection.extraDetectionIds());
        var solvers = new java.util.ArrayList<SceneSolveEvaluation.SolverResult>();
        var errors = new java.util.ArrayList<SceneSolveEvaluation.StageError>();
        SceneSolveEvaluation.evaluateSolvers(truth, annotationsPath, annotationDirectory.resolve("detected"),
                new SceneSolveEvaluation.SceneContext(generated, artifacts.resolve("scene.png")),
                segmentation, null, 1, new JigsawImageService.GridHint(null, 4, 4), solvers, errors);
        assertTrue(errors.isEmpty(), errors.toString());
        for (var solver : solvers) {
            if (solver.algorithm().equals("zolver")) {
                assertEquals("unsupported", solver.status());
            } else {
                assertEquals("ok", solver.status(), solver.toString());
                assertFalse(solver.assemblyComplete());
                assertTrue(solver.metrics() != null);
                assertEquals(1, solver.assembly().missingPieces());
                assertTrue(solver.note().contains("Inventory mismatch"));
            }
        }
        assertEquals(5, solvers.size());
    }

    @Test
    void zolverIsUnsupportedForAnUnstartedIncompleteInventory() {
        assertTrue(SceneSolveEvaluation.unsupportedReason(
                com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm.ZOLVER, 0, 4, 3)
                .contains("complete piece inventory"));
        assertNull(SceneSolveEvaluation.unsupportedReason(
                com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm.BEST_BUDDY, 0, 4, 3));
    }

    @Test
    void scoringKeepsMissingAndExtraDetectionsSeparateFromCorrectAssembly() throws Exception {
        var generated = generatedPuzzle();
        var incomplete = SceneSolveEvaluation.score(generated, Map.of("det-a", "a"),
                data(List.of(match("det-a", 32, 32, 0), match("false-positive", 96, 96, 0))));
        assertEquals(1, incomplete.mappedSuggestions());
        assertEquals(1, incomplete.unmappedSuggestions());
        assertEquals(1, incomplete.metrics().correctPositions());
        assertFalse(incomplete.assemblyComplete());
        assertFalse(incomplete.assemblyCorrect());

        var completeButWrongPose = SceneSolveEvaluation.score(generated,
                Map.of("det-a", "a", "det-b", "b"),
                data(List.of(match("det-a", 32, 32, 45), match("det-b", 96, 32, 0))));
        assertTrue(completeButWrongPose.assemblyComplete());
        assertFalse(completeButWrongPose.assemblyCorrect());
        assertEquals(1, completeButWrongPose.metrics().correctPoses());

        var invalidTarget = SceneSolveEvaluation.score(generated, Map.of("det-a", "a", "det-b", "b"),
                data(List.of(match("det-a", 32, 32, 0), match("det-b", 128, 32, 0))));
        assertEquals(1, invalidTarget.metrics().invalidTargets());
        assertFalse(invalidTarget.assemblyComplete());
        assertFalse(invalidTarget.assemblyCorrect());
    }

    private static SyntheticPuzzle.Generated generatedPuzzle() {
        return new SyntheticPuzzle.Generated(new SyntheticPuzzle.Dataset(1, 7, 2, 2, "white",
                List.of(placement("a", 0, 0), placement("b", 0, 1))), "runs/test", 128, 128);
    }

    private static SyntheticPuzzle.Placement placement(String id, int row, int column) {
        int x = column * 64;
        int y = row * 64;
        return new SyntheticPuzzle.Placement("slot-" + id, id, 0, 0, 0, List.of(
                new SyntheticPuzzle.Pixel(x, y), new SyntheticPuzzle.Pixel(x + 63, y),
                new SyntheticPuzzle.Pixel(x + 63, y + 63), new SyntheticPuzzle.Pixel(x, y + 63)));
    }

    private static SlotMatch match(String id, double x, double y, double rotation) {
        return new SlotMatch("slot-" + id, id, rotation, 1, 0, null, 1, 1, 0,
                true, x, y, false, true);
    }

    private static ObjectNode transformMetadata(ObjectMapper mapper, String sourceSpace,
            int sourceWidth, int sourceHeight, int targetWidth, int targetHeight, double angleDegrees) {
        ObjectNode transform = mapper.createObjectNode();
        transform.put("sourceSpace", sourceSpace);
        transform.put("targetSpace", "rectified-workspace");
        transform.put("units", "pixel");
        transform.put("sourceWidth", sourceWidth);
        transform.put("sourceHeight", sourceHeight);
        transform.put("targetWidth", targetWidth);
        transform.put("targetHeight", targetHeight);
        double angle = Math.toRadians(angleDegrees);
        double cosine = 2 * Math.cos(angle);
        double sine = 2 * Math.sin(angle);
        var matrix = transform.putArray("matrix");
        for (double value : new double[]{
                cosine, sine, 0, -sine, cosine, 0, 0, 0, 1
        }) {
            matrix.add(value);
        }
        return transform;
    }

    private static SolveData data(List<SlotMatch> suggestions) {
        return new SolveData(Path.of("."), Path.of("workspace"), null, 128, 128, 0, 0,
                List.<PuzzlePiece>of(), 4, false, "", suggestions, suggestions);
    }
}
