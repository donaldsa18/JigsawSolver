package com.jigsaw.solver.image.internal.solve.zolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.opencv.core.Mat;
import org.opencv.core.Rect;

import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.board.BoardGridSlots;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.AssemblyValidator;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import com.jigsaw.solver.image.internal.solve.PreparedPuzzle;

/** Adapts the edge-based assembly result to the existing solve report and renderer. */
public final class ZolverSolveStage {
    private ZolverSolveStage() {
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, Mat board,
            Consumer<String> progress)
            throws IOException {
        if (input.algorithm() != SolveAlgorithm.ZOLVER) {
            throw new IOException("Prepared puzzle algorithm does not match Zolver.");
        }
        return BoardMatchingStage.process(input, board, progress);
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, PreparedPuzzle prepared,
            Consumer<String> progress) throws IOException {
        if (input.algorithm() != prepared.algorithm()) {
            throw new IOException("Prepared puzzle algorithm does not match Zolver.");
        }
        Mat board = prepared.board();
        var trace = input.boardTrace();
        var grid = prepared.grid();
        Assembly assembly = assemble(prepared);
        int rows = grid.rows();
        int columns = grid.columns();
        var slots = assembly.slots();
        var matches = assembly.matches();
        String note = "Algorithm: zolver. Experimental border-first edge assembly; scores are relative edge "
                + "similarities, not probabilities; the initial anchor has no score. Only the selected candidate is "
                + "reported. Shape overlap and "
                + "outside-slot fraction were not measured. Flip and slot score/margin options do not apply. "
                + "Placements are unverified and may be mostly wrong, especially for large puzzles with "
                + "repeated or blank artwork.";
        String referencePath = input.referencePath() == null ? null : input.referencePath().toString();
        var report = new BoardSlotReport(
                input.artifacts().resolve("board-region.jpg").toString(), referencePath,
                slots.size(), prepared.artworkAvailable(), note, matches);
        var pieceSize = trace.estimatedPieceSize() != null
                ? trace.estimatedPieceSize()
                : new AnnotationData.EstimatedPieceSize(
                        Math.max(1, board.cols() / columns), Math.max(1, board.rows() / rows));
        var resultTraces = new BoardTraceStage.Result(slots, List.of(), pieceSize, columns, rows);
        progress.accept(note);
        return BoardMatchingStage.screen(prepared, new BoardMatchingStage.Result(report, resultTraces),
                assembly.centers(), progress);
    }

    public record Assembly(List<BoardPieceTracer.BoundaryTrace> slots, List<BoardSlotMatch> matches,
            Map<String, AssemblyValidator.Center> centers) {
        public Assembly {
            slots = List.copyOf(slots);
            matches = List.copyOf(matches);
            centers = Map.copyOf(centers);
        }
    }

    /** Assembles validated computational inputs without reading annotation data or artifacts. */
    public static Assembly assemble(PreparedPuzzle prepared) throws IOException {
        prepared.readiness().requireReady();
        if (prepared.algorithm() != com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm.ZOLVER) {
            throw new IOException("Prepared puzzle algorithm does not match Zolver.");
        }
        Mat board = prepared.board();
        var grid = prepared.grid();
        int rows = grid.rows();
        int columns = grid.columns();
        List<ZolverAssembly.Piece> pieces = new ArrayList<>();
        Map<String, Double> edgeAngles = new HashMap<>();
        Map<String, AssemblyValidator.Center> centers = new HashMap<>();
        for (PreparedPuzzle.Piece piece : prepared.pieces()) {
            String id = piece.id();
            var extracted = ZolverPieceExtractor.extract(id, piece.cutout(), prepared.artworkAvailable());
            pieces.add(extracted.piece());
            edgeAngles.put(id, extracted.firstEdgeAngle());
            if (Double.isFinite(piece.boardScale()) && piece.boardScale() > 0) {
                centers.put(id, new AssemblyValidator.Center(
                        extracted.centerX() * piece.boardScale(), extracted.centerY() * piece.boardScale()));
            }
        }
        List<ZolverAssembly.Placement> placements = ZolverAssembly.solve(pieces, rows, columns);
        var slots = BoardGridSlots.fullGrid(board.cols(), board.rows(), columns, rows);
        List<BoardSlotMatch> matches = new ArrayList<>();
        for (var placement : placements) {
            int index = placement.row() * columns + placement.column();
            Rect bounds = slots.get(index).bounds();
            double rotation = Math.floorMod(
                    (int) Math.round(edgeAngles.get(placement.pieceId()) - placement.rotation() * 90), 360);
            matches.add(new BoardSlotMatch(
                    String.format("slot-%04d", index + 1), placement.pieceId(), rotation,
                    Double.NaN, Double.NaN, null,
                    placement.neighbors() == 0 ? Double.NaN : 1 / (1 + placement.distance()),
                    1, Double.NaN, true,
                    bounds.x + bounds.width / 2.0, bounds.y + bounds.height / 2.0, false, true));
        }
        return new Assembly(slots, matches, centers);
    }
}
