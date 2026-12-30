package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AlgorithmMeasurement;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.SyntheticPuzzle;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Evaluates full solver suggestions against generated puzzle geometry. */
final class GeneratedSolveEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final double ROTATION_TOLERANCE = 10;

    record Cell(int row, int column) {
    }

    record Expected(Cell cell, int rotationDegrees) {
    }

    record Prediction(String pieceId, Cell cell, double rotationDegrees, boolean flipped) {
    }

    record Metrics(int pieces, int suggested, int correctPositions, int correctPoses, int invalidTargets,
            int correctNeighborPairs, int suggestedNeighborPairs, int expectedNeighborPairs,
            int clockwiseQuarterTurns, int rowShift, int columnShift, boolean solved) {
    }

    record Result(String algorithm, String status, Metrics metrics, List<Double> seconds,
            Double medianSeconds, Boolean stable, String error) {
    }

    record Report(long seed, String mode, int rows, int columns, int placedPieces, int loosePieces,
            String annotationArtifacts, int repetitions, List<Result> algorithms) {
    }

    private GeneratedSolveEvaluation() {
    }

    static int run(String[] args) throws IOException {
        if (args.length < 2) {
            throw new IllegalArgumentException("evaluate solve expects a generated puzzle directory");
        }
        EvaluationArguments parsed = parseArguments(args);
        int repetitions = parsed.repetitions();
        boolean json = parsed.json();
        SolveAlgorithm only = parsed.only();
        Path directory = Path.of(args[1]);
        var generated = SyntheticPuzzle.readGenerated(directory);
        var dataset = generated.dataset();
        if (dataset.placements().isEmpty()) {
            throw new IOException("Cannot evaluate a generated puzzle with no loose pieces.");
        }
        Map<String, Expected> expected = expected(generated);
        int placed = dataset.rows() * dataset.columns() - dataset.placements().size();
        List<SolveAlgorithm> selected = new ArrayList<>();
        for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
            if ((only == null || algorithm == only) && unsupportedReason(algorithm, placed) == null) {
                selected.add(algorithm);
            }
        }
        var defaults = SolveOptions.defaults();
        var options = new SolveOptions(null, false, false, defaults.minimumScore(), defaults.minimumMargin(),
                SolveAlgorithm.GENETIC);
        var service = new JigsawImageService(message -> {});
        List<AlgorithmMeasurement> measurements = selected.isEmpty() ? List.of() : service.measureAlgorithms(
                directory, options, generated.annotationArtifacts(), selected, repetitions);
        if (!generated.equals(SyntheticPuzzle.readGenerated(directory))) {
            throw new IOException("Generated ground truth changed while evaluating solvers.");
        }
        Map<SolveAlgorithm, AlgorithmMeasurement> byAlgorithm = new HashMap<>();
        measurements.forEach(measurement -> byAlgorithm.put(measurement.algorithm(), measurement));
        List<Result> results = new ArrayList<>();
        boolean failed = false;
        for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
            if (only != null && algorithm != only) {
                continue;
            }
            String unsupported = unsupportedReason(algorithm, placed);
            if (unsupported != null) {
                results.add(new Result(algorithm.cliName(), "unsupported", null, List.of(), null, null,
                        unsupported));
                continue;
            }
            AlgorithmMeasurement measurement = byAlgorithm.get(algorithm);
            List<Double> seconds = measurement.elapsedNanos().stream().map(nanos -> nanos / 1_000_000_000.0).toList();
            if (measurement.error() != null) {
                failed = true;
                results.add(new Result(algorithm.cliName(), "failed", null, seconds, null,
                        measurement.stable(), measurement.error()));
                continue;
            }
            try {
                Metrics metrics = evaluate(generated, expected, measurement.data());
                results.add(new Result(algorithm.cliName(), "ok", metrics, seconds, median(seconds),
                        measurement.stable(), null));
            } catch (IOException exception) {
                failed = true;
                results.add(new Result(algorithm.cliName(), "failed", null, seconds, null,
                        measurement.stable(), exception.toString()));
            }
        }
        Report report = new Report(dataset.seed(), dataset.mode(), dataset.rows(), dataset.columns(), placed,
                dataset.placements().size(), generated.annotationArtifacts(), repetitions, List.copyOf(results));
        if (json) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            print(report);
        }
        return failed ? 1 : 0;
    }

    private record EvaluationArguments(int repetitions, boolean json, SolveAlgorithm only) {
    }

    private static EvaluationArguments parseArguments(String[] args) {
        int repetitions = 1;
        boolean repeatSpecified = false;
        boolean json = false;
        SolveAlgorithm only = null;
        for (int index = 2; index < args.length; index++) {
            switch (args[index]) {
                case "-repeat" -> {
                    if (repeatSpecified || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate solve accepts one -repeat value from 1 to 10");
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
                        throw new IllegalArgumentException("evaluate solve accepts -json only once");
                    }
                    json = true;
                }
                case "-algorithm" -> {
                    if (only != null || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate solve accepts one -algorithm name");
                    }
                    only = SolveAlgorithm.fromCliName(args[index]);
                }
                default -> throw new IllegalArgumentException("Unknown generated solve evaluation option: " + args[index]);
            }
        }
        return new EvaluationArguments(repetitions, json, only);
    }

    private static String unsupportedReason(SolveAlgorithm algorithm, int placed) {
        if (algorithm == SolveAlgorithm.ZOLVER && placed > 0) {
            return "Zolver requires an unstarted puzzle.";
        }
        return null;
    }

    static Map<String, Expected> expected(SyntheticPuzzle.Generated generated) throws IOException {
        var dataset = generated.dataset();
        Map<String, Expected> expected = new HashMap<>();
        Set<Cell> cells = new HashSet<>();
        for (var placement : dataset.placements()) {
            int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
            int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
            int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
            int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
            int column = (int) (((long) minX + maxX) * dataset.columns() / (2L * generated.boardWidth()));
            int row = (int) (((long) minY + maxY) * dataset.rows() / (2L * generated.boardHeight()));
            Cell cell = new Cell(row, column);
            if (row < 0 || row >= dataset.rows() || column < 0 || column >= dataset.columns()
                    || !cells.add(cell) || expected.put(placement.pieceId(),
                            new Expected(cell, placement.rotationDegrees())) != null) {
                throw new IOException("Generated ground truth contains duplicate or invalid grid cells.");
            }
        }
        return Map.copyOf(expected);
    }

    static Metrics evaluate(SyntheticPuzzle.Generated generated, Map<String, Expected> expected, SolveData data)
            throws IOException {
        return evaluate(generated, expected, data, generated.boardWidth(), generated.boardHeight(), null);
    }

    /** Scores scene-derived targets in the saved board coordinate frame. A null pose map preserves legacy scoring. */
    static Metrics evaluate(SyntheticPuzzle.Generated generated, Map<String, Expected> expected, SolveData data,
            int targetBoardWidth, int targetBoardHeight, Map<String, Double> expectedPoseRotations)
            throws IOException {
        if (data == null) {
            throw new IOException("Solver produced no result.");
        }
        if (targetBoardWidth <= 0 || targetBoardHeight <= 0) {
            throw new IOException("Solver target board dimensions must be positive.");
        }
        int rows = generated.dataset().rows();
        int columns = generated.dataset().columns();
        var parsed = predictions(data, expected, targetBoardWidth, targetBoardHeight, rows, columns);
        List<Prediction> predictions = parsed.predictions();
        int invalid = parsed.invalid();
        int placed = rows * columns - expected.size();
        List<Integer> turns = placed == 0 ? (rows == columns ? List.of(0, 1, 2, 3) : List.of(0, 2)) : List.of(0);
        int bestTurn = 0;
        int bestRowShift = 0;
        int bestColumnShift = 0;
        int bestPositions = -1;
        int bestPoses = -1;
        for (int turn : turns) {
            List<Prediction> rotated = new ArrayList<>();
            for (Prediction prediction : predictions) {
                rotated.add(new Prediction(prediction.pieceId(), rotate(prediction.cell(), rows, columns, turn),
                        prediction.rotationDegrees(), prediction.flipped()));
            }
            int minRow = rotated.stream().mapToInt(p -> p.cell().row()).min().orElse(0);
            int maxRow = rotated.stream().mapToInt(p -> p.cell().row()).max().orElse(0);
            int minColumn = rotated.stream().mapToInt(p -> p.cell().column()).min().orElse(0);
            int maxColumn = rotated.stream().mapToInt(p -> p.cell().column()).max().orElse(0);
            Map<Cell, int[]> offsets = new java.util.TreeMap<>(
                    Comparator.comparingInt(Cell::row).thenComparingInt(Cell::column));
            offsets.put(new Cell(0, 0), new int[2]);
            for (Prediction prediction : rotated) {
                Expected target = expected.get(prediction.pieceId());
                int rowShift = target.cell().row() - prediction.cell().row();
                int columnShift = target.cell().column() - prediction.cell().column();
                if (placed > 0 && (rowShift != 0 || columnShift != 0)
                        || minRow + rowShift < 0 || maxRow + rowShift >= rows
                        || minColumn + columnShift < 0 || maxColumn + columnShift >= columns) {
                    continue;
                }
                int[] counts = offsets.computeIfAbsent(new Cell(rowShift, columnShift), ignored -> new int[2]);
                counts[0]++;
                Double expectedRotation;
                if (expectedPoseRotations == null) {
                    expectedRotation = (double) target.rotationDegrees();
                } else {
                    expectedRotation = expectedPoseRotations.get(prediction.pieceId());
                }
                if (expectedRotation != null) {
                    double error = Math.abs(Math.IEEEremainder(
                            prediction.rotationDegrees() - turn * 90 + expectedRotation, 360));
                    if (!prediction.flipped() && Double.isFinite(error) && error <= ROTATION_TOLERANCE) {
                        counts[1]++;
                    }
                }
            }
            for (var entry : offsets.entrySet()) {
                int positions = entry.getValue()[0];
                int poses = entry.getValue()[1];
                if (positions > bestPositions || positions == bestPositions && poses > bestPoses) {
                    bestPositions = positions;
                    bestPoses = poses;
                    bestTurn = turn;
                    bestRowShift = entry.getKey().row();
                    bestColumnShift = entry.getKey().column();
                }
            }
        }
        NeighborCounts neighborCounts = countNeighbors(expected, predictions);
        return new Metrics(expected.size(), data.suggestions().size(), bestPositions, bestPoses, invalid,
                neighborCounts.correct(), neighborCounts.suggested(), neighborCounts.expected(),
                bestTurn, bestRowShift, bestColumnShift,
                bestPoses == expected.size() && data.suggestions().size() == expected.size());
    }

    private record ParsedPredictions(List<Prediction> predictions, int invalid) {
    }

    private static ParsedPredictions predictions(SolveData data, Map<String, Expected> expected,
            int targetBoardWidth, int targetBoardHeight, int rows, int columns) throws IOException {
        List<Prediction> predictions = new ArrayList<>();
        Set<String> seenPieces = new HashSet<>();
        Set<Cell> seenCells = new HashSet<>();
        int invalid = 0;
        for (SlotMatch match : data.suggestions()) {
            if (!expected.containsKey(match.pieceId()) || !seenPieces.add(match.pieceId())) {
                throw new IOException("Solver returned an unknown or duplicate piece: " + match.pieceId());
            }
            Double x = match.targetX();
            Double y = match.targetY();
            if (x == null || y == null || !Double.isFinite(x) || !Double.isFinite(y)
                    || x < 0 || y < 0 || x >= targetBoardWidth || y >= targetBoardHeight) {
                invalid++;
                continue;
            }
            Cell cell = new Cell((int) (y * rows / targetBoardHeight),
                    (int) (x * columns / targetBoardWidth));
            if (!seenCells.add(cell)) {
                throw new IOException("Solver returned multiple pieces for one grid cell: " + cell);
            }
            predictions.add(new Prediction(match.pieceId(), cell, match.rotationDegrees(), match.flipped()));
        }
        return new ParsedPredictions(predictions, invalid);
    }

    private record NeighborCounts(int correct, int suggested, int expected) {
    }

    private static NeighborCounts countNeighbors(Map<String, Expected> expected, List<Prediction> predictions) {
        int expectedNeighbors = 0;
        Set<Cell> targets = new HashSet<>();
        expected.values().forEach(target -> targets.add(target.cell()));
        for (Cell target : targets) {
            for (Cell next : List.of(new Cell(target.row() + 1, target.column()),
                    new Cell(target.row(), target.column() + 1))) {
                if (targets.contains(next)) {
                    expectedNeighbors++;
                }
            }
        }
        int suggestedNeighbors = 0;
        int correctNeighbors = 0;
        Map<Cell, Prediction> byCell = new HashMap<>();
        predictions.forEach(prediction -> byCell.put(prediction.cell(), prediction));
        for (Prediction a : predictions) {
            for (Cell next : List.of(new Cell(a.cell().row() + 1, a.cell().column()),
                    new Cell(a.cell().row(), a.cell().column() + 1))) {
                Prediction b = byCell.get(next);
                if (b != null) {
                    suggestedNeighbors++;
                    if (neighbors(expected.get(a.pieceId()).cell(), expected.get(b.pieceId()).cell())) {
                        correctNeighbors++;
                    }
                }
            }
        }
        return new NeighborCounts(correctNeighbors, suggestedNeighbors, expectedNeighbors);
    }

    private static Cell rotate(Cell cell, int rows, int columns, int turns) {
        int row = cell.row();
        int column = cell.column();
        for (int turn = 0; turn < turns; turn++) {
            int previousRow = row;
            row = column;
            column = rows - 1 - previousRow;
            int previousRows = rows;
            rows = columns;
            columns = previousRows;
        }
        return new Cell(row, column);
    }

    private static boolean neighbors(Cell first, Cell second) {
        return Math.abs(first.row() - second.row()) + Math.abs(first.column() - second.column()) == 1;
    }

    private static double median(List<Double> samples) {
        List<Double> sorted = samples.stream().sorted(Comparator.naturalOrder()).toList();
        int middle = sorted.size() / 2;
        return sorted.size() % 2 == 0 ? (sorted.get(middle - 1) + sorted.get(middle)) / 2 : sorted.get(middle);
    }

    private static void print(Report report) {
        System.out.printf(Locale.ROOT, "Generated %dx%d %s puzzle, seed %d: %d fixed, %d loose%n",
                report.rows(), report.columns(), report.mode(), report.seed(), report.placedPieces(), report.loosePieces());
        System.out.println("Positions and poses are scored over all loose pieces; pose requires rotation within 10 degrees.");
        System.out.println("Unstarted solutions may be globally rotated and shifted; neighbor pairs ignore orientation.");
        System.out.println("Time is median solve computation after one warmup, without publication or animation.");
        for (Result result : report.algorithms()) {
            if (!result.status().equals("ok")) {
                System.out.printf("%s: %s (%s)%n", result.algorithm(), result.status(), result.error());
                continue;
            }
            Metrics m = result.metrics();
            System.out.printf(Locale.ROOT, "%s: positions %d/%d, poses %d/%d, suggested %d/%d, "
                            + "neighbor pairs %d/%d suggested, %d expected, median %.3fs, solved=%s%s%s%n",
                    result.algorithm(), m.correctPositions(), m.pieces(), m.correctPoses(), m.pieces(),
                    m.suggested(), m.pieces(), m.correctNeighborPairs(), m.suggestedNeighborPairs(),
                    m.expectedNeighborPairs(), result.medianSeconds(), m.solved(),
                    m.invalidTargets() == 0 ? "" : ", invalid targets=" + m.invalidTargets(),
                    Boolean.TRUE.equals(result.stable()) ? "" : ", results varied across repetitions");
        }
    }
}
