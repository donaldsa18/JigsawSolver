package com.jigsaw.solver.image.internal.solve.contour;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A grid-constrained greedy heuristic inspired by best-buddy assembly, not an
 * implementation of the original paper's square-piece algorithm.
 */
public final class BestBuddyAssembly {
    private static final int[] DR = {0, 1, 0, -1};
    private static final int[] DC = {-1, 0, 1, 0};
    private static final Comparator<AssemblySearch.Move> MOVE_ORDER = Comparator
            .comparingInt(AssemblySearch.Move::piece)
            .thenComparingInt(AssemblySearch.Move::row)
            .thenComparingInt(AssemblySearch.Move::column)
            .thenComparingInt(AssemblySearch.Move::rotation);

    private BestBuddyAssembly() {
    }

    public static ContourAssembly.Result solve(List<ContourAssembly.Piece> pieces, int rows, int columns,
            Consumer<String> progress) throws IOException {
        AssemblySearch search = new AssemblySearch(pieces, rows, columns);
        AssemblySearch initial = search.copy();
        progress.accept("Best-buddy assembly: comparing contour edges.");
        while (search.remaining() > 0) {
            boolean empty = search.remaining() == search.pieces().size();
            List<AssemblySearch.Move> moves = search.moves();
            if (!empty) {
                moves = moves.stream().filter(move -> move.neighbors() > 0).toList();
            }
            if (moves.isEmpty()) {
                break;
            }
            AssemblySearch.Move chosen = empty ? seed(search, moves) : choose(search, moves);
            search.place(chosen);
            if (search.remaining() == 0 || search.remaining() % 8 == 0) {
                progress.accept("Best-buddy assembly: " + search.remaining() + " pieces remaining.");
            }
        }
        return BeamCompletion.completeIfPartial(initial, search, progress).result("Best-buddy greedy", progress);
    }

    private static AssemblySearch.Move choose(AssemblySearch search, List<AssemblySearch.Move> moves) {
        AssemblySearch.Move best = null;
        int bestBuddies = -1;
        for (AssemblySearch.Move move : moves) {
            int buddies = buddyContacts(search, move);
            if (best == null || buddies > bestBuddies
                    || (buddies == bestBuddies && (Double.compare(move.cost(), best.cost()) < 0
                            || (Double.compare(move.cost(), best.cost()) == 0
                                    && MOVE_ORDER.compare(move, best) < 0)))) {
                best = move;
                bestBuddies = buddies;
            }
        }
        return best;
    }

    private static int buddyContacts(AssemblySearch search, AssemblySearch.Move move) {
        int count = 0;
        for (int direction = 0; direction < 4; direction++) {
            int row = move.row() + DR[direction];
            int column = move.column() + DC[direction];
            if (row < 0 || row >= search.rows() || column < 0 || column >= search.columns()) {
                continue;
            }
            int other = search.pieceAt(row, column);
            if (other >= 0 && search.bestBuddies(move.piece(), Math.floorMod(direction - move.rotation(), 4),
                    other, Math.floorMod(direction + 2 - search.rotationAt(row, column), 4))) {
                count++;
            }
        }
        return count;
    }

    private record Pose(int piece, int row, int column, int rotation) {
    }

    private record Seed(AssemblySearch.Move move, boolean buddy, double confidence, double cost) {
    }

    // The first feasible move is intentional; later moves must not change tie-breaking.
    @SuppressWarnings("PMD.AvoidBranchingStatementAsLastInLoop")
    private static AssemblySearch.Move seed(AssemblySearch search, List<AssemblySearch.Move> moves) {
        int n = search.pieces().size();
        double[] first = new double[n * 4];
        double[] second = new double[n * 4];
        java.util.Arrays.fill(first, Double.POSITIVE_INFINITY);
        java.util.Arrays.fill(second, Double.POSITIVE_INFINITY);
        for (int a = 0; a < n * 4; a++) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int b = 0; b < n * 4; b++) {
                if (a / 4 == b / 4) {
                    continue;
                }
                double cost = search.edgeCost(a / 4, a % 4, b / 4, b % 4);
                nearest = Math.min(nearest, cost);
                if (cost < first[a]) {
                    second[a] = first[a];
                    first[a] = cost;
                } else if (cost < second[a]) {
                    second[a] = cost;
                }
            }
            // Math.min deliberately matches nearestCost for NaN and signed zero.
            search.cacheNearestCost(a, nearest);
        }

        Map<Pose, AssemblySearch.Move> poses = new HashMap<>();
        List<List<AssemblySearch.Move>> byPiece = new ArrayList<>();
        for (int piece = 0; piece < n; piece++) {
            byPiece.add(new ArrayList<>());
        }
        for (AssemblySearch.Move move : moves) {
            poses.put(new Pose(move.piece(), move.row(), move.column(), move.rotation()), move);
            byPiece.get(move.piece()).add(move);
        }
        byPiece.forEach(list -> list.sort(MOVE_ORDER));

        Seed best = null;
        for (int a = 0; a < n * 4; a++) {
            for (int b = a + 1; b < n * 4; b++) {
                if (a / 4 == b / 4) {
                    continue;
                }
                double cost = search.edgeCost(a / 4, a % 4, b / 4, b % 4);
                if (!Double.isFinite(cost)) {
                    continue;
                }
                boolean buddy = cost <= first[a] + 1e-12 && cost <= first[b] + 1e-12
                        && search.bestBuddies(a / 4, a % 4, b / 4, b % 4);
                double confidence = buddy
                        ? Math.min(margin(first[a], second[a]),
                                margin(first[b], second[b]))
                        : 0;
                for (AssemblySearch.Move move : byPiece.get(a / 4)) {
                    int direction = (a % 4 + move.rotation()) & 3;
                    int row = move.row() + DR[direction];
                    int column = move.column() + DC[direction];
                    int rotation = Math.floorMod(direction + 2 - b % 4, 4);
                    if (!poses.containsKey(new Pose(b / 4, row, column, rotation))) {
                        continue;
                    }
                    Seed candidate = new Seed(move, buddy, confidence, cost);
                    if (betterSeed(candidate, best)) {
                        best = candidate;
                    }
                    break;
                }
            }
        }
        return best == null ? moves.stream().min(MOVE_ORDER).orElseThrow() : best.move();
    }

    private static double margin(double best, double next) {
        if (!Double.isFinite(best) || !Double.isFinite(next) || next <= 0) {
            return 0;
        }
        return Math.max(0, (next - best) / next);
    }

    private static boolean betterSeed(Seed candidate, Seed best) {
        if (best == null) {
            return true;
        }
        if (candidate.buddy() != best.buddy()) {
            return candidate.buddy();
        }
        int confidence = Double.compare(candidate.confidence(), best.confidence());
        if (confidence != 0) {
            return confidence > 0;
        }
        int cost = Double.compare(candidate.cost(), best.cost());
        return cost < 0 || (cost == 0 && MOVE_ORDER.compare(candidate.move(), best.move()) < 0);
    }
}
