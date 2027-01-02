package com.jigsaw.solver.image.internal.solve.pipeline;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.board.BoardGridSlots;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.board.GridOccupancy;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.AssemblyValidator;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import com.jigsaw.solver.image.internal.solve.PreparedPuzzle;
import com.jigsaw.solver.image.internal.solve.bestbuddy.BestBuddyAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourExtractor;
import com.jigsaw.solver.image.internal.solve.genetic.GeneticAssembly;
import com.jigsaw.solver.image.internal.solve.loop.LoopAssembly;
import com.jigsaw.solver.image.internal.solve.puzzlesolver.PuzzleSolverAssembly;

/** Adapts saved cutouts and fixed board silhouettes to the contour assemblers. */
public final class ContourSolveStage {
    private ContourSolveStage() {
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, Mat board,
            Consumer<String> progress) throws IOException {
        if (!input.algorithm().isContourAssembly()) {
            throw new IOException("Prepared puzzle algorithm does not match the contour assembler.");
        }
        return SolverDispatcher.process(input, board, progress);
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, PreparedPuzzle prepared,
            Consumer<String> progress) throws IOException {
        if (prepared.algorithm() != input.algorithm()) {
            throw new IOException("Prepared puzzle algorithm does not match the contour assembler.");
        }
        Mat board = prepared.board();
        SolveAlgorithm algorithm = input.algorithm();
        String label = algorithm == SolveAlgorithm.PUZZLESOLVER ? "PuzzleSolver" : algorithm.cliName();
        var trace = input.boardTrace();
        var grid = prepared.grid();
        Assembly result = assemble(prepared, progress);
        int rows = grid.rows();
        int columns = grid.columns();
        var slots = result.slots();
        var matches = result.matches();
        var assembly = result.summary();
        var pieceSize = trace.estimatedPieceSize() != null
                ? trace.estimatedPieceSize()
                : new AnnotationData.EstimatedPieceSize(board.cols() / columns, board.rows() / rows);
        String note = "Algorithm: puzzlesolver. Experimental PuzzleSolver contour-distance and rotating-cluster "
                + "assembly; " + grid.savedPlacedPieces() + " existing placements remain fixed. "
                + "Suggestions follow first participation in accepted cluster merges, using final coordinates. "
                + "Scores are relative edge similarities, not probabilities. Only selected candidates are reported; "
                + "shape overlap and outside-slot fraction were not measured. Reference artwork, flip, slot score "
                + "and margin options do not apply. Greedy assembly can fail or produce incorrect placements.";
        if (algorithm != SolveAlgorithm.PUZZLESOLVER) {
            note = "Algorithm: " + algorithm.cliName() + ". Experimental contour-based "
                    + switch (algorithm) {
                        case BEST_BUDDY, BEST_BUDDY_ELASTIC -> "best-buddy";
                        case LOOP_CONSTRAINTS -> "loop-consistency";
                        case GENETIC -> "genetic";
                        default -> throw new IllegalArgumentException("Not a contour assembler: " + algorithm);
                    }
                    + " assembly; " + grid.savedPlacedPieces() + " existing placements remain fixed. "
                    + "This is an adaptation for irregular pieces, not a reproduction of the published solver. "
                    + "Scores are relative edge similarities, not probabilities. Only selected candidates are "
                    + "reported; shape overlap and outside-slot fraction were not measured. Reference artwork, "
                    + "flip, slot score and margin options do not apply. Placements can be incorrect.";
        }
        if (!assembly.complete()) {
            note = "PARTIAL " + label + " assembly: " + assembly.assembledPieces() + "/" + assembly.totalPieces()
                    + " pieces in the selected cluster; " + assembly.unresolvedPieceIds().size()
                    + " unresolved pieces; "
                    + (assembly.missingPieces() > 0
                            ? assembly.missingPieces() + " pieces missing by inventory count; "
                            : "")
                    + assembly.clustersRemaining() + " clusters remain. "
                    + (grid.savedPlacedPieces() == 0
                            ? "The selected unstarted cluster's board pose is provisional. "
                            : "")
                    + "Independent clusters were not positioned relative to each other. " + note;
        }
        if (prepared.readiness().expectedLoosePieces() != prepared.readiness().detectedLoosePieces()) {
            note = "Inventory mismatch: expected " + prepared.readiness().expectedLoosePieces() + " loose pieces, "
                    + "detected " + prepared.readiness().detectedLoosePieces()
                    + "; suggestions are provisional and detections may be incorrect. " + note;
        }
        if (!result.rejectedContours().isEmpty()) {
            note = "Unusable detected contours (left unresolved): " + String.join("; ", result.rejectedContours())
                    + ". " + note;
        }
        String referencePath = input.referencePath() == null ? null : input.referencePath().toString();
        var report = new BoardSlotReport(input.artifacts().resolve("board-region.jpg").toString(),
                referencePath, slots.size(), algorithm == SolveAlgorithm.BEST_BUDDY_ELASTIC
                        && prepared.artworkAvailable(),
                note, matches, assembly);
        progress.accept(note);
        var centers = result.features().entrySet().stream().collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey, entry -> new AssemblyValidator.Center(
                        entry.getValue().centerX(), entry.getValue().centerY())));
        return BoardMatchingStage.screen(prepared, new BoardMatchingStage.Result(report,
                new BoardTraceStage.Result(slots, List.of(), pieceSize, columns, rows)), centers, progress);
    }

    public record Assembly(List<BoardPieceTracer.BoundaryTrace> slots, List<BoardSlotMatch> matches,
            AssemblySummary summary, Map<String, ContourExtractor.Extracted> features, List<String> rejectedContours) {
        public Assembly {
            slots = List.copyOf(slots);
            matches = List.copyOf(matches);
            features = Map.copyOf(features);
            rejectedContours = List.copyOf(rejectedContours);
        }
    }

    /** Assembles validated computational inputs without reading annotation data or artifacts. */
    public static Assembly assemble(PreparedPuzzle prepared, Consumer<String> progress) throws IOException {
        prepared.readiness().requireReady();
        SolveAlgorithm algorithm = prepared.algorithm();
        if (!algorithm.isContourAssembly()) {
            throw new IOException("Prepared puzzle algorithm does not match the contour assembler.");
        }
        String label = algorithm == SolveAlgorithm.PUZZLESOLVER ? "PuzzleSolver" : algorithm.cliName();
        var grid = prepared.grid();
        int rows = grid.rows();
        int columns = grid.columns();
        var slots = BoardGridSlots.fullGrid(prepared.board().cols(), prepared.board().rows(), columns, rows);
        List<ContourAssembly.Piece> pieces = new ArrayList<>();
        Map<String, ContourExtractor.Extracted> features = new HashMap<>();
        List<String> rejectedIds = new ArrayList<>();
        List<String> rejectedContours = new ArrayList<>();
        boolean[] occupied = new boolean[slots.size()];
        for (int i = 0; i < occupied.length; i++) {
            occupied[i] = prepared.readiness().cells().get(i).state() == GridOccupancy.State.OCCUPIED;
        }
        if (!prepared.pieces().isEmpty() && grid.savedPlacedPieces() > 0) {
            addAnchors(prepared.foreground(), prepared.board(),
                    algorithm == SolveAlgorithm.BEST_BUDDY_ELASTIC && prepared.artworkAvailable(),
                    occupied, slots, columns, rows, pieces,
                    prepared.pieces().stream().map(PreparedPuzzle.Piece::id)
                            .collect(java.util.stream.Collectors.toSet()),
                    label);
        }
        for (PreparedPuzzle.Piece piece : prepared.pieces()) {
            Mat mask = piece.boardMask();
            Mat scaled = new Mat();
            Mat bgr = new Mat();
            try {
                boolean color = algorithm == SolveAlgorithm.BEST_BUDDY_ELASTIC && prepared.artworkAvailable();
                if (color) {
                    Imgproc.resize(piece.cutout(), scaled, mask.size(), 0, 0, Imgproc.INTER_LINEAR);
                    Imgproc.cvtColor(scaled, bgr, Imgproc.COLOR_BGRA2BGR);
                }
                var extracted = ContourExtractor.extract(piece.id(), mask, true, color ? bgr : null);
                pieces.add(new ContourAssembly.Piece(piece.id(), extracted.edges()));
                features.put(piece.id(), extracted);
            } catch (IOException exception) {
                rejectedIds.add(piece.id());
                String detail = piece.id() + ": " + exception.getMessage();
                rejectedContours.add(detail);
                progress.accept("Unusable detected contour (left unresolved): " + detail);
            } finally {
                mask.release();
                scaled.release();
                bgr.release();
            }
        }
        List<BoardSlotMatch> matches = new ArrayList<>();
        int missing = Math.max(0, grid.totalPieces() - grid.savedPlacedPieces() - prepared.pieces().size());
        int total = grid.savedPlacedPieces() + prepared.pieces().size() + missing;
        if (pieces.isEmpty() && grid.savedPlacedPieces() == 0) {
            throw new IOException("No usable detected pieces or fixed placements are available for assembly: "
                    + String.join("; ", rejectedContours));
        }
        AssemblySummary summary = prepared.pieces().isEmpty()
                ? new AssemblySummary(missing == 0, 1, grid.savedPlacedPieces(), total, List.of(), missing)
                : null;
        if (!prepared.pieces().isEmpty()) {
            var result = switch (algorithm) {
                case PUZZLESOLVER -> PuzzleSolverAssembly.solve(pieces, rows, columns, progress);
                case BEST_BUDDY, BEST_BUDDY_ELASTIC -> BestBuddyAssembly.solve(pieces, rows, columns, progress);
                case LOOP_CONSTRAINTS -> LoopAssembly.solve(pieces, rows, columns, progress);
                case GENETIC -> GeneticAssembly.solve(pieces, rows, columns, progress);
                default -> throw new IllegalArgumentException("Not a contour assembler: " + algorithm);
            };
            var observed = result.summary();
            List<String> unresolved = new ArrayList<>(observed.unresolvedPieceIds());
            unresolved.addAll(rejectedIds);
            summary = new AssemblySummary(observed.complete() && missing == 0 && rejectedIds.isEmpty(),
                    observed.clustersRemaining(), observed.assembledPieces(), total, unresolved, missing);
            for (var placement : result.placements()) {
                int index = placement.row() * columns + placement.column();
                Rect bounds = slots.get(index).bounds();
                double rotation = features.get(placement.pieceId()).alignmentDegrees() + placement.rotation() * 90;
                rotation = (rotation % 360 + 360) % 360;
                matches.add(new BoardSlotMatch(String.format(Locale.ROOT, "slot-%04d", index + 1),
                        placement.pieceId(), rotation, Double.NaN, Double.NaN, null,
                        1 / (1 + placement.distance()), 1, Double.NaN, true,
                        bounds.x + bounds.width / 2.0, bounds.y + bounds.height / 2.0, false, true));
            }
        }
        return new Assembly(slots, matches, summary, features, rejectedContours);
    }

    private static void addAnchors(Mat foreground, Mat board, boolean color, boolean[] occupied,
            List<BoardPieceTracer.BoundaryTrace> slots, int columns, int rows,
            List<ContourAssembly.Piece> pieces, Set<String> looseIds, String label) throws IOException {
        long pixelCount = foreground.total();
        if (pixelCount > Integer.MAX_VALUE) {
            throw new IOException(label + " board foreground exceeds the supported array size.");
        }
        int width = foreground.cols();
        int height = foreground.rows();
        byte[] alpha = new byte[(int) pixelCount];
        foreground.get(0, 0, alpha);
        int[] owners = new int[alpha.length];
        Arrays.fill(owners, -1);
        assignOwners(alpha, owners, occupied, width, height, columns, rows, label);
        for (int cell = 0; cell < slots.size(); cell++) {
            if (!occupied[cell]) {
                continue;
            }
            Rect bounds = slots.get(cell).bounds();
            int left = Math.max(0, bounds.x - bounds.width / 2);
            int top = Math.max(0, bounds.y - bounds.height / 2);
            int right = Math.min(width, bounds.x + bounds.width * 3 / 2);
            int bottom = Math.min(height, bounds.y + bounds.height * 3 / 2);
            byte[] pixels = new byte[(right - left) * (bottom - top)];
            for (int y = top; y < bottom; y++) {
                for (int x = left; x < right; x++) {
                    if (owners[y * width + x] == cell) {
                        pixels[(y - top) * (right - left) + x - left] = (byte) 255;
                    }
                }
            }
            Mat mask = new Mat(bottom - top, right - left, CvType.CV_8UC1);
            Mat artwork = color ? board.submat(new Rect(left, top, right - left, bottom - top)) : null;
            try {
                mask.put(0, 0, pixels);
                String id = "__board-cell-" + cell;
                while (looseIds.contains(id)) {
                    id += "_";
                }
                var extracted = ContourExtractor.extract(id, mask, false, artwork);
                if (Math.abs(Math.IEEEremainder(extracted.alignmentDegrees(), 360)) > 20) {
                    throw new IOException(label + " placed-piece contour is not aligned with the saved grid: " + id);
                }
                int row = cell / columns;
                int column = cell % columns;
                boolean[] known = {column == 0 || !occupied[cell - 1],
                        row == rows - 1 || !occupied[cell + columns],
                        column == columns - 1 || !occupied[cell + 1],
                        row == 0 || !occupied[cell - columns]};
                pieces.add(new ContourAssembly.Piece(id, extracted.edges(),
                        new ContourAssembly.Anchor(row, column), known));
            } finally {
                mask.release();
                if (artwork != null) {
                    artwork.release();
                }
            }
        }
    }

    private static void assignOwners(byte[] alpha, int[] owners, boolean[] occupied, int width, int height,
            int columns, int rows, String label) throws IOException {
        double pitchX = (double) width / columns;
        double pitchY = (double) height / rows;
        // Partition only observed foreground. Hidden seams between fixed pieces are never scored.
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int pixel = y * width + x;
                if ((alpha[pixel] & 0xff) < 128) {
                    continue;
                }
                int row = Math.min(rows - 1, (int) (y / pitchY));
                int column = Math.min(columns - 1, (int) (x / pitchX));
                double best = Double.POSITIVE_INFINITY;
                for (int r = Math.max(0, row - 1); r <= Math.min(rows - 1, row + 1); r++) {
                    for (int c = Math.max(0, column - 1); c <= Math.min(columns - 1, column + 1); c++) {
                        int cell = r * columns + c;
                        if (occupied[cell]) {
                            double dx = (x + 0.5) / pitchX - c - 0.5;
                            double dy = (y + 0.5) / pitchY - r - 0.5;
                            double distance = dx * dx + dy * dy;
                            if (distance < best) {
                                best = distance;
                                owners[pixel] = cell;
                            }
                        }
                    }
                }
                if (owners[pixel] < 0) {
                    throw new IOException(label + " board foreground contains pixels outside placed-piece cells.");
                }
            }
        }
    }
}
