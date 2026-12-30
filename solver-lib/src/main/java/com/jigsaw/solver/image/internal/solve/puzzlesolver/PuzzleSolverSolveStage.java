package com.jigsaw.solver.image.internal.solve.puzzlesolver;

import com.jigsaw.solver.core.AssemblySummary;

import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.board.BoardGridSlots;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PieceGeometrySupport;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Adapts saved cutouts and fixed board silhouettes to the contour-cluster assembler. */
public final class PuzzleSolverSolveStage {
    private PuzzleSolverSolveStage() {
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, Mat board,
            Consumer<String> progress) throws IOException {
        SolveAlgorithm algorithm = input.algorithm();
        String label = algorithm == SolveAlgorithm.PUZZLESOLVER ? "PuzzleSolver" : algorithm.cliName();
        var trace = input.boardTrace();
        if (trace == null || trace.boardWidth() != board.cols() || trace.boardHeight() != board.rows()
                || trace.progress() == null) {
            throw new IOException(label + " requires a saved board grid and piece count.");
        }
        var grid = trace.progress();
        int rows = grid.rows();
        int columns = grid.columns();
        if (rows < 2 || columns < 2 || rows > board.rows() || columns > board.cols()
                || (long) rows * columns != grid.totalPieces() || grid.placedPieces() < 0
                || grid.placedPieces() > grid.totalPieces()
                || input.pieces().size() != grid.totalPieces() - grid.placedPieces()) {
            throw new IOException(label + " requires a rectangular board with every remaining piece available.");
        }
        var slots = BoardGridSlots.fullGrid(board.cols(), board.rows(), columns, rows);
        var pieceSize = trace.estimatedPieceSize() != null ? trace.estimatedPieceSize()
                : new AnnotationData.EstimatedPieceSize(board.cols() / columns, board.rows() / rows);
        if (!input.synthetic() && !input.pieces().isEmpty()
                && (pieceSize.width() <= 0 || pieceSize.height() <= 0 || input.workspacePieceSize() == null
                || input.workspacePieceSize().width() <= 0 || input.workspacePieceSize().height() <= 0)) {
            throw new IOException(label + " requires valid board and workspace piece sizes to scale photo cutouts.");
        }
        Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
        if (foreground == null) {
            throw new IOException(label + " requires the saved board foreground mask.");
        }
        List<PuzzleSolverAssembly.Piece> pieces = new ArrayList<>();
        Map<String, Double> alignment = new HashMap<>();
        try {
            boolean[] occupied = occupied(foreground, slots, grid.placedPieces(), label);
            if (!input.pieces().isEmpty() && grid.placedPieces() > 0) {
                addAnchors(foreground, occupied, slots, columns, rows, pieces, input.canonicalPieces().keySet(), label);
            }
        } finally {
            foreground.release();
        }
        for (PieceCandidate candidate : input.pieces()) {
            String id = candidate.piece().id();
            Mat image = input.canonicalPieces().get(id);
            if (image == null || image.empty() || image.channels() != 4) {
                throw new IOException(label + " requires a transparent piece image: " + id);
            }
            Mat alpha = new Mat();
            Mat scaled = new Mat();
            try {
                Core.extractChannel(image, alpha, 3);
                Mat mask = alpha;
                if (!input.synthetic()) {
                    Imgproc.threshold(alpha, alpha, 127, 255, Imgproc.THRESH_BINARY);
                    int area = Core.countNonZero(alpha);
                    if (area == 0) {
                        throw new IOException(label + " piece has an empty transparent mask: " + id);
                    }
                    double scale = PieceGeometrySupport.sourceScale(candidate, area)
                            * Math.max(pieceSize.width(), pieceSize.height())
                            / Math.max(input.workspacePieceSize().width(), input.workspacePieceSize().height());
                    Imgproc.resize(alpha, scaled, new Size(), scale, scale, Imgproc.INTER_NEAREST);
                    mask = scaled;
                }
                var extracted = PuzzleSolverExtractor.extract(id, mask, true);
                pieces.add(new PuzzleSolverAssembly.Piece(id, extracted.edges()));
                alignment.put(id, extracted.alignmentDegrees());
            } finally {
                alpha.release();
                scaled.release();
            }
        }
        List<BoardSlotMatch> matches = new ArrayList<>();
        AssemblySummary assembly = new AssemblySummary(true, 1, grid.totalPieces(), grid.totalPieces(), List.of());
        if (!input.pieces().isEmpty()) {
            var result = switch (algorithm) {
                case PUZZLESOLVER -> PuzzleSolverAssembly.solve(pieces, rows, columns, progress);
                case BEST_BUDDY -> BestBuddyAssembly.solve(pieces, rows, columns, progress);
                case LOOP_CONSTRAINTS -> LoopAssembly.solve(pieces, rows, columns, progress);
                case GENETIC -> GeneticAssembly.solve(pieces, rows, columns, progress);
                default -> throw new IllegalArgumentException("Not a contour assembler: " + algorithm);
            };
            assembly = result.summary();
            for (var placement : result.placements()) {
                int index = placement.row() * columns + placement.column();
                Rect bounds = slots.get(index).bounds();
                double rotation = alignment.get(placement.pieceId()) + placement.rotation() * 90;
                rotation = (rotation % 360 + 360) % 360;
                matches.add(new BoardSlotMatch(String.format(Locale.ROOT, "slot-%04d", index + 1),
                        placement.pieceId(), rotation, Double.NaN, Double.NaN, null,
                        1 / (1 + placement.distance()), 1, Double.NaN, true,
                        bounds.x + bounds.width / 2.0, bounds.y + bounds.height / 2.0, false, true));
            }
        }
        String note = "Algorithm: puzzlesolver. Experimental PuzzleSolver contour-distance and rotating-cluster "
                + "assembly; " + grid.placedPieces() + " existing placements remain fixed. "
                + "Suggestions follow first participation in accepted cluster merges, using final coordinates. "
                + "Scores are relative edge similarities, not probabilities. Only selected candidates are reported; "
                + "shape overlap and outside-slot fraction were not measured. Reference artwork, flip, slot score "
                + "and margin options do not apply. Greedy assembly can fail or produce incorrect placements.";
        if (algorithm != SolveAlgorithm.PUZZLESOLVER) {
            note = "Algorithm: " + algorithm.cliName() + ". Experimental contour-based "
                    + switch (algorithm) {
                        case BEST_BUDDY -> "best-buddy";
                        case LOOP_CONSTRAINTS -> "loop-consistency";
                        case GENETIC -> "genetic";
                        default -> throw new IllegalArgumentException("Not a contour assembler: " + algorithm);
                    }
                    + " assembly; " + grid.placedPieces() + " existing placements remain fixed. "
                    + "This is an adaptation for irregular pieces, not a reproduction of the published solver. "
                    + "Scores are relative edge similarities, not probabilities. Only selected candidates are "
                    + "reported; shape overlap and outside-slot fraction were not measured. Reference artwork, "
                    + "flip, slot score and margin options do not apply. Placements can be incorrect.";
        }
        if (!assembly.complete()) {
            note = "PARTIAL " + label + " assembly: " + assembly.assembledPieces() + "/" + assembly.totalPieces()
                    + " pieces in the selected cluster; " + assembly.unresolvedPieceIds().size() + " unresolved pieces; "
                    + assembly.clustersRemaining() + " clusters remain. "
                    + (grid.placedPieces() == 0 ? "The selected unstarted cluster's board pose is provisional. " : "")
                    + "Independent clusters were not positioned relative to each other. " + note;
        }
        String referencePath = input.referencePath() == null ? null : input.referencePath().toString();
        var report = new BoardSlotReport(input.artifacts().resolve("board-region.jpg").toString(),
                referencePath, slots.size(), false, note, matches, assembly);
        progress.accept(note);
        return new BoardMatchingStage.Result(report,
                new BoardTraceStage.Result(slots, List.of(), pieceSize, columns, rows));
    }

    private static boolean[] occupied(Mat foreground, List<BoardPieceTracer.BoundaryTrace> slots,
            int expected, String label) throws IOException {
        boolean[] result = new boolean[slots.size()];
        int count = 0;
        for (int index = 0; index < slots.size(); index++) {
            Rect bounds = slots.get(index).bounds();
            int width = Math.max(1, bounds.width / 4);
            int height = Math.max(1, bounds.height / 4);
            Mat center = foreground.submat(new Rect(bounds.x + (bounds.width - width) / 2,
                    bounds.y + (bounds.height - height) / 2, width, height));
            try {
                double coverage = Core.countNonZero(center) / (double) center.total();
                if (coverage > 0.25 && coverage < 0.75) {
                    throw new IOException(label + " cannot determine whether grid cell "
                            + (index + 1) + " is occupied from the board foreground.");
                }
                result[index] = coverage >= 0.75;
                if (result[index]) {
                    count++;
                }
            } finally {
                center.release();
            }
        }
        if (count != expected || expected == 0 && Core.countNonZero(foreground) != 0) {
            throw new IOException(label + " board foreground disagrees with the saved placed-piece count: "
                    + count + " occupied grid cells, " + expected + " expected.");
        }
        return result;
    }

    private static void addAnchors(Mat foreground, boolean[] occupied,
            List<BoardPieceTracer.BoundaryTrace> slots, int columns, int rows,
            List<PuzzleSolverAssembly.Piece> pieces, Set<String> looseIds, String label) throws IOException {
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
            try {
                mask.put(0, 0, pixels);
                String id = "__board-cell-" + cell;
                while (looseIds.contains(id)) {
                    id += "_";
                }
                var extracted = PuzzleSolverExtractor.extract(id, mask, false);
                if (Math.abs(Math.IEEEremainder(extracted.alignmentDegrees(), 360)) > 20) {
                    throw new IOException(label + " placed-piece contour is not aligned with the saved grid: " + id);
                }
                int row = cell / columns;
                int column = cell % columns;
                boolean[] known = {column == 0 || !occupied[cell - 1],
                        row == rows - 1 || !occupied[cell + columns],
                        column == columns - 1 || !occupied[cell + 1],
                        row == 0 || !occupied[cell - columns]};
                pieces.add(new PuzzleSolverAssembly.Piece(id, extracted.edges(),
                        new PuzzleSolverAssembly.Anchor(row, column), known));
            } finally {
                mask.release();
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
