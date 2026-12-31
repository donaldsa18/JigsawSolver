package com.jigsaw.solver.image.internal.solve.loop;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.search.AssemblySearch;
import com.jigsaw.solver.image.internal.solve.search.BeamCompletion;

/**
 * A bounded, loop-consistency-guided contour assembler. This is an original
 * heuristic inspired by loop constraints, not a reproduction of Son et al.
 */
public final class LoopAssembly {
    private static final int LOOKAHEAD = 4;
    private static final int BEAM_WIDTH = 12;
    private static final int BRANCH_LIMIT = 16;
    private static final double LOOP_WEIGHT = 0.5;

    private static final Comparator<AssemblySearch.Move> MOVE_ORDER = Comparator
            .comparingDouble(AssemblySearch.Move::cost)
            .thenComparingInt(AssemblySearch.Move::row)
            .thenComparingInt(AssemblySearch.Move::column)
            .thenComparingInt(AssemblySearch.Move::piece)
            .thenComparingInt(AssemblySearch.Move::rotation);

    private record Candidate(AssemblySearch state, AssemblySearch.Move first, double score) {
    }

    record LoopEvidence(int loops, double quality) {
    }

    private LoopAssembly() {
    }

    public static ContourAssembly.Result solve(List<ContourAssembly.Piece> pieces, int rows, int columns,
            Consumer<String> progress) throws IOException {
        AssemblySearch search = new AssemblySearch(pieces, rows, columns);
        AssemblySearch initial = search.copy();
        progress.accept("Loop-consistency assembly: evaluating candidate cycles.");
        while (search.remaining() > 0) {
            AssemblySearch.Move move = choose(search);
            if (move == null) {
                break;
            }
            search.place(move);
            if (search.remaining() == 0 || search.remaining() % 8 == 0) {
                progress.accept("Loop-consistency assembly: " + search.remaining() + " pieces remaining.");
            }
        }
        return BeamCompletion.completeIfPartial(initial, search, progress).result("Loop-consistency", progress);
    }

    private static AssemblySearch.Move choose(AssemblySearch state) {
        List<Candidate> beam = List.of(new Candidate(state, null, 0));
        Candidate best = null;
        Comparator<Candidate> order = Comparator.comparingDouble(Candidate::score)
                .thenComparing(Candidate::first, MOVE_ORDER);
        for (int depth = 0; depth < LOOKAHEAD && !beam.isEmpty(); depth++) {
            List<Candidate> next = new ArrayList<>();
            for (Candidate candidate : beam) {
                List<AssemblySearch.Move> moves = new ArrayList<>(candidate.state().moves());
                if (candidate.state().remaining() < candidate.state().pieces().size()) {
                    moves.removeIf(move -> move.neighbors() == 0);
                }
                moves.sort(MOVE_ORDER);
                List<AssemblySearch.Move> selected = new ArrayList<>();
                int closing = 0;
                for (int index = 0; index < moves.size(); index++) {
                    AssemblySearch.Move move = moves.get(index);
                    boolean closes = closesSquare(candidate.state(), move.row(), move.column());
                    if (index < BRANCH_LIMIT || (closes && closing < BRANCH_LIMIT)) {
                        selected.add(move);
                    }
                    if (closes) {
                        closing++;
                    }
                }
                List<Candidate> children = new ArrayList<>();
                for (AssemblySearch.Move move : selected) {
                    AssemblySearch child = candidate.state().copy();
                    child.place(move);
                    LoopEvidence evidence = loopEvidence(child, move.row(), move.column());
                    double cost = Double.isFinite(move.cost()) && move.cost() >= 0
                            ? move.cost() / (1 + move.cost())
                            : 1;
                    double score = candidate.score() + cost - LOOP_WEIGHT * evidence.quality();
                    children.add(new Candidate(child, candidate.first() == null ? move : candidate.first(),
                            score));
                }
                children.sort(order);
                next.addAll(children.subList(0, Math.min(BRANCH_LIMIT, children.size())));
            }
            if (next.isEmpty()) {
                break;
            }
            next.sort(order);
            beam = new ArrayList<>(next.subList(0, Math.min(BEAM_WIDTH, next.size())));
            best = beam.get(0);
        }
        return best == null ? null : best.first();
    }

    private static boolean closesSquare(AssemblySearch state, int row, int column) {
        for (int top = row - 1; top <= row; top++) {
            for (int left = column - 1; left <= column; left++) {
                if (top < 0 || left < 0 || top + 1 >= state.rows() || left + 1 >= state.columns()) {
                    continue;
                }
                boolean complete = true;
                for (int r = top; r <= top + 1; r++) {
                    for (int c = left; c <= left + 1; c++) {
                        if ((r != row || c != column) && state.pieceAt(r, c) < 0) {
                            complete = false;
                        }
                    }
                }
                if (complete) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Scores only fully observed 2x2 cycles containing the newly placed cell.
     * Each of the four contacts must have two known sides; fixed but
     * disconnected islands and unobserved anchor edges are not loop evidence.
     */
    static LoopEvidence loopEvidence(AssemblySearch state, int row, int column) {
        int loops = 0;
        double quality = 0;
        for (int top = row - 1; top <= row; top++) {
            for (int left = column - 1; left <= column; left++) {
                if (top < 0 || left < 0 || top + 1 >= state.rows() || left + 1 >= state.columns()) {
                    continue;
                }
                int[] cells = {state.pieceAt(top, left), state.pieceAt(top, left + 1),
                        state.pieceAt(top + 1, left + 1), state.pieceAt(top + 1, left)};
                if (java.util.Arrays.stream(cells).anyMatch(piece -> piece < 0)) {
                    continue;
                }
                int[] rotations = {state.rotationAt(top, left), state.rotationAt(top, left + 1),
                        state.rotationAt(top + 1, left + 1), state.rotationAt(top + 1, left)};
                int[] directions = {2, 1, 0, 3};
                double cost = 0;
                int buddies = 0;
                boolean observed = true;
                for (int edge = 0; edge < 4; edge++) {
                    int next = (edge + 1) % 4;
                    int firstSide = Math.floorMod(directions[edge] - rotations[edge], 4);
                    int secondSide = Math.floorMod(directions[edge] + 2 - rotations[next], 4);
                    if (!state.pieces().get(cells[edge]).knownEdges()[firstSide]
                            || !state.pieces().get(cells[next]).knownEdges()[secondSide]) {
                        observed = false;
                        break;
                    }
                    double distance = state.edgeCost(cells[edge], firstSide, cells[next], secondSide);
                    if (!Double.isFinite(distance) || distance < 0) {
                        observed = false;
                        break;
                    }
                    cost += distance / 4;
                    if (state.bestBuddies(cells[edge], firstSide, cells[next], secondSide)) {
                        buddies++;
                    }
                }
                if (observed) {
                    loops++;
                    quality += (0.25 + 0.75 * buddies / 4.0) / (1 + cost);
                }
            }
        }
        return new LoopEvidence(loops, quality);
    }
}
