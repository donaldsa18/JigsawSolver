package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AlgorithmMeasurement;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.internal.synthetic.SceneAnnotationEvaluation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** End-to-end measurement of photographed synthetic scenes through ordinary annotation and solve inputs. */
final class SceneSolveEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();

    record GridInference(int expectedRows, int expectedColumns, Integer inferredRows, Integer inferredColumns,
            Boolean correct) {
    }

    record Segmentation(int expectedPieces, int detectedPieces, int matchedPieces, int missedPieces, int extraPieces,
            Double precision, Double recall, Double meanMatchedIntersectionOverUnion,
            double matchIouThreshold, int boundaryTolerancePixels, String boundaryMetricScope,
            Double boundaryPrecision, Double boundaryRecall, Double boundaryF1,
            double meanBoardCornerErrorPixels, Map<String, String> detectedToExpected,
            List<String> missedPieceIds, List<String> extraDetectionIds) {
    }

    record Readiness(boolean inventoryReady, boolean gridReady, Boolean referenceArtworkAvailable,
            List<String> failures) {
    }

    record StageError(String stage, String error) {
    }

    record AssemblyMetrics(int pieces, int suggested, int correctPositions, Integer correctPoses,
            int poseScoredSuggestions, Double poseAccuracy, int invalidTargets,
            int correctNeighborPairs, int suggestedNeighborPairs, int expectedNeighborPairs,
            int clockwiseQuarterTurns, int rowShift, int columnShift, Boolean solved) {
    }

    record SolverResult(String algorithm, String status, AssemblyMetrics metrics,
            int solverSuggestions, int mappedSuggestions, int unmappedSuggestions,
            boolean assemblyComplete, Boolean poseAccuracyAvailable, String poseUnavailableReason,
            Boolean assemblyCorrect, Boolean postAssemblyValidated, List<Double> seconds,
            Double medianSeconds, Boolean stable, String error) {
    }

    record Report(long seed, String mode, int expectedRows, int expectedColumns,
            int expectedLoosePieces, String sceneImage, String annotationDirectory,
            String regionSelection, boolean groundTruthUsedForSolving,
            Integer detectedPieceCount, GridInference gridInference, Segmentation segmentation,
            Readiness readiness, double annotationSeconds, List<SolverResult> solvers,
            List<StageError> errors, List<String> generatorCoverageLimitations, double totalSeconds) {
    }

    record AssemblyScore(GeneratedSolveEvaluation.Metrics metrics, int mappedSuggestions,
            int unmappedSuggestions, boolean assemblyComplete, int poseScoredSuggestions,
            boolean poseAccuracyAvailable, String poseUnavailableReason, Boolean assemblyCorrect) {
    }

    private SceneSolveEvaluation() {
    }

    static int run(String[] args) throws IOException {
        return run(args, null);
    }

    static int run(String[] args, SceneContext inheritedContext) throws IOException {
        if (args.length < 3) {
            throw new IllegalArgumentException(
                    "evaluate scene-solve expects scene-ground-truth.json and an annotation output folder");
        }
        Path groundTruth = Path.of(args[1]).toAbsolutePath().normalize();
        Path suppliedAnnotations = Path.of(args[2]).toAbsolutePath().normalize();
        int repetitions = 1;
        boolean repeatSpecified = false;
        boolean json = false;
        SolveAlgorithm only = null;
        for (int index = 3; index < args.length; index++) {
            switch (args[index]) {
                case "-repeat" -> {
                    if (repeatSpecified || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate scene-solve accepts one -repeat value from 1 to 10");
                    }
                    repeatSpecified = true;
                    try {
                        repetitions = Integer.parseInt(args[index]);
                    } catch (NumberFormatException exception) {
                        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10", exception);
                    }
                    if (repetitions < 1 || repetitions > 10) {
                        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10");
                    }
                }
                case "-json" -> {
                    if (json) {
                        throw new IllegalArgumentException("evaluate scene-solve accepts -json only once");
                    }
                    json = true;
                }
                case "-algorithm" -> {
                    if (only != null || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate scene-solve accepts one -algorithm name");
                    }
                    only = SolveAlgorithm.fromCliName(args[index]);
                }
                default -> throw new IllegalArgumentException(
                        "Unknown scene solve evaluation option: " + args[index]);
            }
        }

        SceneContext context = inheritedContext == null ? sceneContext(groundTruth)
                : new SceneContext(inheritedContext.generated(), groundTruth.getParent().resolve("scene.png"));
        Path annotationsPath = Files.isDirectory(suppliedAnnotations)
                ? suppliedAnnotations.resolve("annotations.json") : suppliedAnnotations;
        Path annotationDirectory = annotationsPath.getFileName() != null
                && annotationsPath.getFileName().toString().equals("annotations.json")
                        ? annotationsPath.getParent() : suppliedAnnotations;
        if (annotationDirectory == null) {
            throw new IOException("Annotation directory is not available.");
        }
        List<StageError> errors = new ArrayList<>();
        List<SolverResult> solverResults = new ArrayList<>();
        long totalStart = System.nanoTime();
        long annotationStart = System.nanoTime();
        boolean generatedKnownRegionAnnotations = false;
        if (!Files.isRegularFile(annotationsPath)) {
            if (suppliedAnnotations.getFileName() == null
                    || !suppliedAnnotations.getFileName().toString().equals("annotations.json")) {
                annotationDirectory = suppliedAnnotations;
            }
            annotationsPath = annotationDirectory.resolve("annotations.json");
            generatedKnownRegionAnnotations = true;
            try {
                SyntheticPuzzle.annotateScene(groundTruth, annotationDirectory);
            } catch (IOException | RuntimeException exception) {
                errors.add(new StageError("annotation", exception.toString()));
            }
        }
        double annotationSeconds = seconds(System.nanoTime() - annotationStart);
        Integer detectedPieceCount = null;
        GridInference grid = null;
        Segmentation segmentation = null;
        Readiness readiness = null;
        if (Files.isRegularFile(annotationsPath)) {
            try {
                JsonNode annotations = JSON.readTree(annotationsPath.toFile());
                detectedPieceCount = annotations.path("pieceCandidates").isArray()
                        ? annotations.path("pieceCandidates").size() : null;
                grid = gridInference(annotations, context.generated().dataset().rows(),
                        context.generated().dataset().columns());
                SceneAnnotationEvaluation.DetectionEvaluation detection =
                        SceneAnnotationEvaluation.detailedEvaluate(groundTruth, annotationsPath);
                var metrics = detection.metrics();
                segmentation = new Segmentation(metrics.expectedPieces(), metrics.detectedPieces(),
                        metrics.matchedPieces(), metrics.expectedPieces() - metrics.matchedPieces(),
                        metrics.detectedPieces() - metrics.matchedPieces(),
                        metrics.precision(), metrics.recall(), metrics.meanMatchedIntersectionOverUnion(),
                        detection.matchIouThreshold(), detection.boundaryTolerancePixels(),
                        "matched pairs only (IoU >= threshold); missed/extra detections are reflected in precision/recall",
                        detection.boundaryPrecision(),
                        detection.boundaryRecall(), detection.boundaryF1(),
                        metrics.meanBoardCornerErrorPixels(), detection.detectedToExpected(),
                        detection.missedPieceIds(), detection.extraDetectionIds());
                List<String> failures = new ArrayList<>();
                boolean inventoryReady = metrics.matchedPieces() == metrics.expectedPieces()
                        && metrics.detectedPieces() == metrics.expectedPieces();
                if (!inventoryReady) {
                    failures.add("piece-inventory-mismatch");
                }
                boolean gridReady = Boolean.TRUE.equals(grid.correct());
                if (!gridReady) {
                    failures.add("board-grid-not-inferred-correctly");
                }
                Boolean referenceAvailable = annotations.path("referenceAvailable").isBoolean()
                        ? annotations.path("referenceAvailable").asBoolean() : null;
                readiness = new Readiness(inventoryReady, gridReady, referenceAvailable, List.copyOf(failures));
            } catch (IOException | RuntimeException exception) {
                errors.add(new StageError("scene-evaluation", exception.toString()));
            }
        }
        if (segmentation != null && readiness != null) {
            Path solveDirectory = annotationDirectory;
            try {
                JsonNode annotations = JSON.readTree(annotationsPath.toFile());
                String annotationArtifacts = annotations.path("artifactDirectory").asText(null);
                if (annotationArtifacts == null || annotationArtifacts.isBlank()) {
                    throw new IOException("Annotation artifact directory is missing.");
                }
                int placedPieces = context.generated().dataset().rows()
                        * context.generated().dataset().columns() - context.generated().dataset().placements().size();
                List<SolveAlgorithm> supported = new ArrayList<>();
                for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
                    if ((only == null || only == algorithm) && unsupportedReason(algorithm, placedPieces) == null) {
                        supported.add(algorithm);
                    }
                }
                var defaults = SolveOptions.defaults();
                var options = new SolveOptions(null, false, false, defaults.minimumScore(),
                        defaults.minimumMargin(), SolveAlgorithm.GENETIC);
                Map<SolveAlgorithm, AlgorithmMeasurement> measurements = new HashMap<>();
                if (!supported.isEmpty()) {
                    JigsawImageService service = new JigsawImageService(message -> { });
                    service.measureAlgorithms(solveDirectory, options, annotationArtifacts, supported, repetitions)
                            .forEach(item -> measurements.put(item.algorithm(), item));
                }
                for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
                    if (only != null && only != algorithm) {
                        continue;
                    }
                    String unsupported = unsupportedReason(algorithm, placedPieces);
                    if (unsupported != null) {
                        solverResults.add(new SolverResult(algorithm.cliName(), "unsupported", null,
                                0, 0, 0, false, false, unsupported, null, null,
                                List.of(), null, null, unsupported));
                        continue;
                    }
                    AlgorithmMeasurement measurement = measurements.get(algorithm);
                    List<Double> samples = measurement.elapsedNanos().stream().map(SceneSolveEvaluation::seconds).toList();
                    if (measurement.error() != null || measurement.data() == null) {
                        String error = measurement.error() == null ? "Solver produced no result." : measurement.error();
                        errors.add(new StageError("solve-" + algorithm.cliName(), error));
                        solverResults.add(new SolverResult(algorithm.cliName(), "failed", null,
                                measurement.data() == null ? 0 : measurement.data().suggestions().size(),
                                0, 0, false, false, error, null, null, samples, null,
                                measurement.stable(), error));
                        continue;
                    }
                    try {
                        AssemblyScore score = score(context.generated(), groundTruth, annotationsPath,
                                segmentation.detectedToExpected(), measurement.data());
                        solverResults.add(new SolverResult(algorithm.cliName(), "ok",
                                outputMetrics(score.metrics(), score),
                                measurement.data().suggestions().size(), score.mappedSuggestions(),
                                score.unmappedSuggestions(), score.assemblyComplete(),
                                score.poseAccuracyAvailable(), score.poseUnavailableReason(),
                                score.assemblyCorrect(), null, samples, median(samples), measurement.stable(), null));
                    } catch (IOException | RuntimeException exception) {
                        errors.add(new StageError("score-" + algorithm.cliName(), exception.toString()));
                        solverResults.add(new SolverResult(algorithm.cliName(), "failed", null,
                                measurement.data().suggestions().size(), 0,
                                measurement.data().suggestions().size(), false, false, exception.toString(),
                                null, null, samples, null, measurement.stable(), exception.toString()));
                    }
                }
            } catch (IOException | RuntimeException exception) {
                errors.add(new StageError("solver", exception.toString()));
            }
        }
        boolean failed = !errors.isEmpty() || solverResults.stream().anyMatch(result -> result.status().equals("failed"));
        Report report = new Report(context.generated().dataset().seed(), context.generated().dataset().mode(),
                context.generated().dataset().rows(), context.generated().dataset().columns(),
                context.generated().dataset().placements().size(),
                context.sceneImage().toString(), annotationDirectory.toString(),
                generatedKnownRegionAnnotations ? "known-scene-regions"
                        : "provided-annotations; selection provenance unknown",
                false, detectedPieceCount, grid, segmentation, readiness, annotationSeconds,
                List.copyOf(solverResults), List.copyOf(errors), List.of(
                        "The generator uses one bundled table texture and fixed shadow/lighting; scene-suite adds only a global brightness proxy, not localized lighting or table variation.",
                        "Perspective creates a fixed depth-dependent scale gradient; scene-suite adds uniform photo resizing, not controlled camera distance or perspective.",
                        "Loose pieces have seeded spacing/offsets; there is no deliberate touching-piece scenario control."),
                seconds(System.nanoTime() - totalStart));
        if (json) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            print(report);
        }
        return failed ? 1 : 0;
    }

    static AssemblyScore score(SyntheticPuzzle.Generated generated, Map<String, String> detectedToExpected,
            SolveData data) throws IOException {
        Map<String, GeneratedSolveEvaluation.Expected> expected = GeneratedSolveEvaluation.expected(generated);
        Map<String, Double> expectedRotations = new HashMap<>();
        expected.forEach((id, placement) -> expectedRotations.put(id, (double) placement.rotationDegrees()));
        return score(generated, detectedToExpected, data, generated.boardWidth(), generated.boardHeight(),
                expectedRotations, null);
    }

    static AssemblyScore score(SyntheticPuzzle.Generated generated, Path sceneGroundTruth, Path annotationsPath,
            Map<String, String> detectedToExpected, SolveData data) throws IOException {
        JsonNode annotations = JSON.readTree(annotationsPath.toFile());
        int boardWidth = annotations.path("boardTrace").path("boardWidth").asInt(0);
        int boardHeight = annotations.path("boardTrace").path("boardHeight").asInt(0);
        if (boardWidth <= 0 || boardHeight <= 0) {
            throw new IOException("Saved annotation board dimensions are missing or invalid.");
        }
        PoseContext poses = expectedSceneRotations(generated, sceneGroundTruth, annotations, detectedToExpected);
        return score(generated, detectedToExpected, data, boardWidth, boardHeight,
                poses.expectedRotations(), poses.unavailableReason());
    }

    private static AssemblyScore score(SyntheticPuzzle.Generated generated, Map<String, String> detectedToExpected,
            SolveData data, int targetBoardWidth, int targetBoardHeight,
            Map<String, Double> expectedPoseRotations, String poseUnavailableReason) throws IOException {
        Map<String, GeneratedSolveEvaluation.Expected> expected = GeneratedSolveEvaluation.expected(generated);
        List<SlotMatch> translated = new ArrayList<>();
        int unmapped = 0;
        for (SlotMatch match : data.suggestions()) {
            String expectedId = detectedToExpected.get(match.pieceId());
            if (expectedId == null || !expected.containsKey(expectedId)) {
                unmapped++;
                continue;
            }
            translated.add(new SlotMatch(match.slotId(), expectedId, match.rotationDegrees(), match.shapeOverlap(),
                    match.outsideSlotFraction(), match.colorSimilarity(), match.score(), match.rank(),
                    match.slotMargin(), match.globallyAssigned(), match.targetX(), match.targetY(),
                    match.flipped(), match.eligible()));
        }
        SolveData translatedData = new SolveData(data.annotationDirectory(), data.workspaceImage(),
                data.referenceImage(), data.workspaceWidth(), data.workspaceHeight(), data.referenceWidth(),
                data.referenceHeight(), data.detectedPieces(), data.slotCount(), data.colorAvailable(), data.note(),
                translated, translated, data.assembly());
        GeneratedSolveEvaluation.Metrics metrics = GeneratedSolveEvaluation.evaluate(
                generated, expected, translatedData, targetBoardWidth, targetBoardHeight, expectedPoseRotations);
        int poseScoredSuggestions = (int) translated.stream()
                .filter(match -> expectedPoseRotations.containsKey(match.pieceId())).count();
        boolean poseAccuracyAvailable = !expected.isEmpty()
                && expectedPoseRotations.keySet().containsAll(expected.keySet());
        String unavailableReason = poseAccuracyAvailable ? null
                : poseUnavailableReason == null
                        ? "Canonical orientation is unavailable for one or more expected pieces."
                        : poseUnavailableReason;
        boolean allDetectionsMapped = detectedToExpected.size() == expected.size()
                && new HashSet<>(detectedToExpected.values()).equals(expected.keySet());
        boolean complete = allDetectionsMapped && unmapped == 0 && metrics.suggested() == expected.size()
                && metrics.invalidTargets() == 0;
        return new AssemblyScore(metrics, translated.size(), unmapped, complete, poseScoredSuggestions,
                poseAccuracyAvailable, unavailableReason, poseAccuracyAvailable ? metrics.solved() : null);
    }

    static AssemblyMetrics outputMetrics(GeneratedSolveEvaluation.Metrics metrics, AssemblyScore score) {
        Integer correctPoses = score.poseAccuracyAvailable() ? metrics.correctPoses() : null;
        Double poseAccuracy = score.poseAccuracyAvailable() && metrics.pieces() > 0
                ? (double) metrics.correctPoses() / metrics.pieces() : null;
        Boolean solved = score.poseAccuracyAvailable() ? metrics.solved() : null;
        return new AssemblyMetrics(metrics.pieces(), metrics.suggested(), metrics.correctPositions(),
                correctPoses, score.poseScoredSuggestions(), poseAccuracy, metrics.invalidTargets(),
                metrics.correctNeighborPairs(), metrics.suggestedNeighborPairs(), metrics.expectedNeighborPairs(),
                metrics.clockwiseQuarterTurns(), metrics.rowShift(), metrics.columnShift(), solved);
    }

    private static PoseContext expectedSceneRotations(SyntheticPuzzle.Generated generated, Path sceneGroundTruth,
            JsonNode annotations, Map<String, String> detectedToExpected) throws IOException {
        Map<String, GeneratedSolveEvaluation.Expected> expected = GeneratedSolveEvaluation.expected(generated);
        if (expected.isEmpty()) {
            return new PoseContext(Map.of(), "No loose pieces are available for pose scoring.");
        }
        Map<String, Double> metadataCanonicalAngles =
                metadataCanonicalVisualAngles(annotations, detectedToExpected);
        JsonNode truth = JSON.readTree(sceneGroundTruth.toFile());
        JsonNode planeMatrix = truth.path("planeToPhoto");
        List<Point2> boardPlane = points(truth.path("boardPlane"));
        List<Point2> actualBoard = points(annotations.path("board"));
        int boardWidth = annotations.path("boardTrace").path("boardWidth").asInt(0);
        int boardHeight = annotations.path("boardTrace").path("boardHeight").asInt(0);
        if (planeMatrix.size() != 3 || boardPlane.size() != 4 || actualBoard.size() != 4
                || boardWidth <= 0 || boardHeight <= 0) {
            return new PoseContext(Map.of(),
                    "Scene plane-to-photo or saved board transform is unavailable; pose scoring is omitted.");
        }
        double[][] planeToPhoto = matrix(planeMatrix);
        Transform savedPhotoToBoard = transform(
                annotations.path("coordinateMetadata").path("photoToBoard"));
        double[][] photoToBoard;
        if (savedPhotoToBoard != null
                && savedPhotoToBoard.targetWidth() == boardWidth
                && savedPhotoToBoard.targetHeight() == boardHeight
                && savedPhotoToBoard.sourceWidth() == truth.path("width").asInt()
                && savedPhotoToBoard.sourceHeight() == truth.path("height").asInt()) {
            photoToBoard = savedPhotoToBoard.matrix();
        } else {
            photoToBoard = homography(actualBoard, List.of(
                    new Point2(0, 0), new Point2(boardWidth - 1, 0),
                    new Point2(boardWidth - 1, boardHeight - 1), new Point2(0, boardHeight - 1)));
        }
        double[][] planeToBoard = multiply(photoToBoard, planeToPhoto);
        Point2 horizontal = unit(subtract(boardPlane.get(1), boardPlane.get(0)));
        Point2 vertical = unit(subtract(boardPlane.get(3), boardPlane.get(0)));
        Map<String, JsonNode> outlines = new HashMap<>();
        for (JsonNode outline : truth.path("loosePieces")) {
            if (outline.path("id").isTextual()) {
                outlines.put(outline.path("id").asText(), outline);
            }
        }
        Map<String, Double> canonicalRotations = new HashMap<>();
        for (JsonNode candidate : annotations.path("pieceCandidates")) {
            if (!candidate.path("id").isTextual()
                    || !candidate.path("canonicalRotationDegrees").isNumber()) {
                continue;
            }
            String expectedId = detectedToExpected.get(candidate.path("id").asText());
            double rotation = candidate.path("canonicalRotationDegrees").asDouble();
            if (expectedId != null && Double.isFinite(rotation)) {
                canonicalRotations.put(expectedId, rotation);
            }
        }
        Map<String, Double> rotations = new HashMap<>();
        for (var placement : generated.dataset().placements()) {
            Double canonical = canonicalRotations.get(placement.pieceId());
            Double transformedCanonicalAngle = metadataCanonicalAngles.get(placement.pieceId());
            JsonNode outline = outlines.get(placement.pieceId());
            List<Point2> polygon = outline == null ? List.of() : points(outline.path("planePolygon"));
            if (polygon.size() < 3 || (canonical == null && transformedCanonicalAngle == null)) {
                continue;
            }
            Point2 center = average(polygon);
            double angle = Math.toRadians(placement.rotationDegrees());
            Point2 direction = add(scale(horizontal, Math.cos(angle)), scale(vertical, -Math.sin(angle)));
            Point2 mappedCenter = project(planeToBoard, center);
            Point2 mappedEnd = project(planeToBoard, add(center, direction));
            double visualDegrees = Math.toDegrees(Math.atan2(
                    mappedEnd.y() - mappedCenter.y(), mappedEnd.x() - mappedCenter.x()));
            if (transformedCanonicalAngle != null) {
                double canonicalizationDelta = signedAngle(transformedCanonicalAngle - visualDegrees);
                rotations.put(placement.pieceId(),
                        normalize(-(visualDegrees + canonicalizationDelta)));
            } else {
                rotations.put(placement.pieceId(), normalize(-visualDegrees + canonical));
            }
        }
        if (!rotations.keySet().containsAll(expected.keySet())) {
            int unavailable = expected.size() - rotations.keySet().size();
            return new PoseContext(Map.copyOf(rotations),
                    "Canonical orientation is unavailable for " + unavailable + " of "
                            + expected.size() + " expected pieces; position and neighbor metrics remain available.");
        }
        return new PoseContext(Map.copyOf(rotations), null);
    }

    private static Map<String, Double> metadataCanonicalVisualAngles(
            JsonNode annotations, Map<String, String> detectedToExpected) throws IOException {
        JsonNode boardTransform = annotations.path("coordinateMetadata").path("boardToWorkspace");
        Transform board = transform(boardTransform);
        if (board == null) {
            return Map.of();
        }
        double boardAngle = transformedXAxisAngle(board, board.sourceWidth() / 2.0, board.sourceHeight() / 2.0);
        Map<String, Double> rotations = new HashMap<>();
        for (JsonNode candidate : annotations.path("pieceCandidates")) {
            if (!candidate.path("id").isTextual()) {
                continue;
            }
            String expectedId = detectedToExpected.get(candidate.path("id").asText());
            Transform canonical = transform(candidate.path("canonicalToWorkspace"));
            if (expectedId == null || canonical == null
                    || !board.targetSpace().equals(canonical.targetSpace())
                    || board.targetWidth() != canonical.targetWidth()
                    || board.targetHeight() != canonical.targetHeight()) {
                continue;
            }
            double canonicalAngle = transformedXAxisAngle(
                    canonical, canonical.sourceWidth() / 2.0, canonical.sourceHeight() / 2.0);
            rotations.put(expectedId, normalize(canonicalAngle - boardAngle));
        }
        return Map.copyOf(rotations);
    }

    private static Transform transform(JsonNode value) {
        if (!value.path("sourceSpace").isTextual() || !value.path("targetSpace").isTextual()
                || value.path("sourceSpace").asText().isBlank() || value.path("targetSpace").asText().isBlank()
                || !"pixel".equals(value.path("units").asText())
                || !value.path("sourceWidth").canConvertToInt() || value.path("sourceWidth").asInt() <= 0
                || !value.path("sourceHeight").canConvertToInt() || value.path("sourceHeight").asInt() <= 0
                || !value.path("targetWidth").canConvertToInt() || value.path("targetWidth").asInt() <= 0
                || !value.path("targetHeight").canConvertToInt() || value.path("targetHeight").asInt() <= 0) {
            return null;
        }
        JsonNode matrix = value.path("matrix");
        double[][] values = new double[3][3];
        if (matrix.isArray() && matrix.size() == 9) {
            for (int index = 0; index < 9; index++) {
                if (!matrix.get(index).isNumber() || !Double.isFinite(matrix.get(index).asDouble())) {
                    return null;
                }
                values[index / 3][index % 3] = matrix.get(index).asDouble();
            }
        } else if (matrix.isArray() && matrix.size() == 3) {
            for (int row = 0; row < 3; row++) {
                if (!matrix.get(row).isArray() || matrix.get(row).size() != 3) {
                    return null;
                }
                for (int column = 0; column < 3; column++) {
                    JsonNode entry = matrix.get(row).get(column);
                    if (!entry.isNumber() || !Double.isFinite(entry.asDouble())) {
                        return null;
                    }
                    values[row][column] = entry.asDouble();
                }
            }
        } else {
            return null;
        }
        return new Transform(value.path("sourceSpace").asText(), value.path("targetSpace").asText(),
                value.path("sourceWidth").asInt(), value.path("sourceHeight").asInt(),
                value.path("targetWidth").asInt(), value.path("targetHeight").asInt(), values);
    }

    private static double transformedXAxisAngle(Transform transform, double x, double y) throws IOException {
        Point2 origin = project(transform.matrix(), new Point2(x, y));
        Point2 next = project(transform.matrix(), new Point2(x + 1, y));
        return Math.toDegrees(Math.atan2(next.y() - origin.y(), next.x() - origin.x()));
    }

    private static List<Point2> points(JsonNode array) throws IOException {
        if (!array.isArray()) {
            return List.of();
        }
        List<Point2> points = new ArrayList<>();
        for (JsonNode point : array) {
            JsonNode x = point.path("x");
            JsonNode y = point.path("y");
            if (!x.isNumber() || !y.isNumber() || !Double.isFinite(x.asDouble()) || !Double.isFinite(y.asDouble())) {
                throw new IOException("Ground-truth geometry contains a non-numeric point.");
            }
            points.add(new Point2(x.asDouble(), y.asDouble()));
        }
        return points;
    }

    private static double[][] matrix(JsonNode json) throws IOException {
        double[][] result = new double[3][3];
        for (int row = 0; row < 3; row++) {
            if (!json.path(row).isArray() || json.path(row).size() != 3) {
                throw new IOException("Scene planeToPhoto transform must be a 3x3 matrix.");
            }
            for (int column = 0; column < 3; column++) {
                JsonNode value = json.path(row).path(column);
                if (!value.isNumber() || !Double.isFinite(value.asDouble())) {
                    throw new IOException("Scene planeToPhoto transform contains invalid values.");
                }
                result[row][column] = value.asDouble();
            }
        }
        return result;
    }

    private static double[][] homography(List<Point2> source, List<Point2> destination) throws IOException {
        double[][] system = new double[8][9];
        for (int index = 0; index < 4; index++) {
            Point2 from = source.get(index);
            Point2 to = destination.get(index);
            int row = 2 * index;
            system[row] = new double[] {
                    from.x(), from.y(), 1, 0, 0, 0, -to.x() * from.x(), -to.x() * from.y(), to.x()
            };
            system[row + 1] = new double[] {
                    0, 0, 0, from.x(), from.y(), 1, -to.y() * from.x(), -to.y() * from.y(), to.y()
            };
        }
        for (int column = 0; column < 8; column++) {
            int pivot = column;
            for (int row = column + 1; row < 8; row++) {
                if (Math.abs(system[row][column]) > Math.abs(system[pivot][column])) {
                    pivot = row;
                }
            }
            if (Math.abs(system[pivot][column]) < 1e-12) {
                throw new IOException("Saved board corners do not define a usable homography.");
            }
            double[] swap = system[column];
            system[column] = system[pivot];
            system[pivot] = swap;
            double divisor = system[column][column];
            for (int entry = column; entry < 9; entry++) {
                system[column][entry] /= divisor;
            }
            for (int row = 0; row < 8; row++) {
                if (row == column) {
                    continue;
                }
                double factor = system[row][column];
                for (int entry = column; entry < 9; entry++) {
                    system[row][entry] -= factor * system[column][entry];
                }
            }
        }
        return new double[][] {
                {system[0][8], system[1][8], system[2][8]},
                {system[3][8], system[4][8], system[5][8]},
                {system[6][8], system[7][8], 1}
        };
    }

    private static double[][] multiply(double[][] left, double[][] right) {
        double[][] result = new double[3][3];
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                for (int index = 0; index < 3; index++) {
                    result[row][column] += left[row][index] * right[index][column];
                }
            }
        }
        return result;
    }

    private static Point2 project(double[][] transform, Point2 point) throws IOException {
        double denominator = transform[2][0] * point.x() + transform[2][1] * point.y() + transform[2][2];
        if (!Double.isFinite(denominator) || Math.abs(denominator) < 1e-12) {
            throw new IOException("Scene orientation transform projects a piece to infinity.");
        }
        return new Point2(
                (transform[0][0] * point.x() + transform[0][1] * point.y() + transform[0][2]) / denominator,
                (transform[1][0] * point.x() + transform[1][1] * point.y() + transform[1][2]) / denominator);
    }

    private static Point2 average(List<Point2> points) {
        return new Point2(points.stream().mapToDouble(Point2::x).average().orElseThrow(),
                points.stream().mapToDouble(Point2::y).average().orElseThrow());
    }

    private static Point2 subtract(Point2 first, Point2 second) {
        return new Point2(first.x() - second.x(), first.y() - second.y());
    }

    private static Point2 add(Point2 first, Point2 second) {
        return new Point2(first.x() + second.x(), first.y() + second.y());
    }

    private static Point2 scale(Point2 point, double factor) {
        return new Point2(point.x() * factor, point.y() * factor);
    }

    private static Point2 unit(Point2 point) throws IOException {
        double length = Math.hypot(point.x(), point.y());
        if (!Double.isFinite(length) || length < 1e-12) {
            throw new IOException("Scene board-plane corners define a degenerate axis.");
        }
        return scale(point, 1 / length);
    }

    private static double normalize(double degrees) {
        return (degrees % 360 + 360) % 360;
    }

    private static double signedAngle(double degrees) {
        return Math.IEEEremainder(degrees, 360);
    }

    private record Point2(double x, double y) {
    }

    private record Transform(String sourceSpace, String targetSpace,
            int sourceWidth, int sourceHeight, int targetWidth, int targetHeight, double[][] matrix) {
    }

    private record PoseContext(Map<String, Double> expectedRotations, String unavailableReason) {
    }
    private static GridInference gridInference(JsonNode annotations, int expectedRows, int expectedColumns) {
        JsonNode progress = annotations.path("boardTrace").path("progress");
        Integer rows = progress.path("rows").canConvertToInt() ? progress.path("rows").asInt() : null;
        Integer columns = progress.path("columns").canConvertToInt()
                ? progress.path("columns").asInt() : null;
        Boolean correct = rows == null || columns == null ? null
                : rows == expectedRows && columns == expectedColumns;
        return new GridInference(expectedRows, expectedColumns, rows, columns, correct);
    }

    private static String unsupportedReason(SolveAlgorithm algorithm, int placedPieces) {
        if (algorithm == SolveAlgorithm.ZOLVER && placedPieces > 0) {
            return "Zolver requires an unstarted puzzle.";
        }
        return null;
    }

    static SceneContext sceneContext(Path groundTruth) throws IOException {
        Path scene = groundTruth.getParent().resolve("scene.png").normalize();
        Path root = null;
        for (Path directory = groundTruth.getParent(); directory != null; directory = directory.getParent()) {
            if (Files.isRegularFile(directory.resolve("annotations.json"))) {
                root = directory;
                break;
            }
        }
        if (root == null) {
            throw new IOException("No generated puzzle annotations.json was found above the scene ground truth.");
        }
        SyntheticPuzzle.Generated generated = SyntheticPuzzle.readGenerated(root);
        Path expected = root.resolve(generated.annotationArtifacts())
                .resolve("scene-ground-truth.json").toAbsolutePath().normalize();
        if (!expected.equals(groundTruth)) {
            throw new IOException("Scene ground truth does not match the generated puzzle's current annotation run.");
        }
        return new SceneContext(generated, scene);
    }

    private static double seconds(long nanos) {
        return nanos / 1_000_000_000.0;
    }

    private static Double median(List<Double> samples) {
        if (samples.isEmpty()) {
            return null;
        }
        List<Double> sorted = samples.stream().sorted(Comparator.naturalOrder()).toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 0
                ? (sorted.get(middle - 1) + sorted.get(middle)) / 2 : sorted.get(middle);
    }

    private static void print(Report report) {
        System.out.printf(Locale.ROOT, "Scene %dx%d seed %d: expected %d loose pieces; detected %s%n",
                report.expectedRows(), report.expectedColumns(), report.seed(), report.expectedLoosePieces(),
                report.detectedPieceCount() == null ? "n/a" : report.detectedPieceCount());
        if (report.segmentation() != null) {
            Segmentation s = report.segmentation();
            System.out.printf(Locale.ROOT, "Segmentation: %d/%d matched; precision %s, recall %s, boundary F1 %s%n",
                    s.matchedPieces(), s.expectedPieces(), metric(s.precision()), metric(s.recall()),
                    metric(s.boundaryF1()));
        }
        if (report.gridInference() != null) {
            System.out.printf("Grid inferred %s x %s (expected %d x %d): %s%n",
                    report.gridInference().inferredRows(), report.gridInference().inferredColumns(),
                    report.gridInference().expectedRows(), report.gridInference().expectedColumns(),
                    report.gridInference().correct());
        }
        for (SolverResult result : report.solvers()) {
            System.out.printf(Locale.ROOT, "%s: %s, suggestions %d/%d, complete=%s, correct=%s%s%n",
                    result.algorithm(), result.status(), result.mappedSuggestions(),
                    report.expectedLoosePieces(), result.assemblyComplete(), result.assemblyCorrect(),
                    result.error() == null ? "" : " (" + result.error() + ")");
        }
        for (StageError error : report.errors()) {
            System.out.println(error.stage() + ": " + error.error());
        }
    }

    private static String metric(Double value) {
        return value == null ? "n/a" : String.format(Locale.ROOT, "%.3f", value);
    }

    record SceneContext(SyntheticPuzzle.Generated generated, Path sceneImage) {
    }
}
