package com.jigsaw.solver.image.internal.solve.zolver;

import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Adapts the edge-based assembly result to the existing solve report and renderer. */
public final class ZolverSolveStage {
    private ZolverSolveStage() {
    }

    public static BoardMatchingStage.Result process(BoardMatchingStage.Input input, Mat board, Consumer<String> progress)
            throws IOException {
        var trace = input.boardTrace();
        if (trace == null || trace.boardWidth() != board.cols() || trace.boardHeight() != board.rows()
                || trace.progress() == null) {
            throw new IOException("Zolver requires a saved board grid and piece count.");
        }
        var grid = trace.progress();
        int rows = grid.rows();
        int columns = grid.columns();
        if (rows < 2 || columns < 2 || rows > board.rows() || columns > board.cols()
                || (long) rows * columns != grid.totalPieces() || grid.placedPieces() != 0
                || input.pieces().size() != grid.totalPieces()) {
            throw new IOException("Zolver requires an unstarted rectangular puzzle with every piece available.");
        }
        Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
        if (foreground == null) {
            throw new IOException("Zolver requires the saved board foreground mask.");
        }
        try {
            if (Core.countNonZero(foreground) != 0) {
                throw new IOException("Zolver supports only a completely unstarted puzzle.");
            }
        } finally {
            foreground.release();
        }
        List<ZolverAssembly.Piece> pieces = new ArrayList<>();
        Map<String, Double> edgeAngles = new HashMap<>();
        for (PieceCandidate candidate : input.pieces()) {
            String id = candidate.piece().id();
            Mat image = input.canonicalPieces().get(id);
            var extracted = ZolverPieceExtractor.extract(id, image, input.artworkAvailable());
            pieces.add(extracted.piece());
            edgeAngles.put(id, extracted.firstEdgeAngle());
        }
        List<ZolverAssembly.Placement> placements = ZolverAssembly.solve(pieces, rows, columns);
        List<BoardPieceTracer.BoundaryTrace> slots = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            int top = (int) Math.round((double) row * board.rows() / rows);
            int bottom = (int) Math.round((double) (row + 1) * board.rows() / rows);
            for (int column = 0; column < columns; column++) {
                int left = (int) Math.round((double) column * board.cols() / columns);
                int right = (int) Math.round((double) (column + 1) * board.cols() / columns);
                Point[] polygon = {new Point(left, top), new Point(right - 1, top),
                        new Point(right - 1, bottom - 1), new Point(left, bottom - 1)};
                slots.add(new BoardPieceTracer.BoundaryTrace(
                        polygon, new Rect(left, top, right - left, bottom - top), 1));
            }
        }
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
        String note = "Algorithm: zolver. Experimental border-first edge assembly; scores are relative edge "
                + "similarities, not probabilities; the initial anchor has no score. Only the selected candidate is "
                + "reported. Shape overlap and "
                + "outside-slot fraction were not measured. Flip and slot score/margin options do not apply. "
                + "Placements are unverified and may be mostly wrong, especially for large puzzles with "
                + "repeated or blank artwork.";
        String referencePath = input.referencePath() == null ? null : input.referencePath().toString();
        var report = new BoardSlotReport(
                input.artifacts().resolve("board-region.jpg").toString(), referencePath,
                slots.size(), input.artworkAvailable(), note, matches);
        var pieceSize = trace.estimatedPieceSize() != null ? trace.estimatedPieceSize()
                : new AnnotationData.EstimatedPieceSize(
                        Math.max(1, board.cols() / columns), Math.max(1, board.rows() / rows));
        var resultTraces = new BoardTraceStage.Result(slots, List.of(), pieceSize, columns, rows);
        progress.accept(note);
        return new BoardMatchingStage.Result(report, resultTraces);
    }
}
