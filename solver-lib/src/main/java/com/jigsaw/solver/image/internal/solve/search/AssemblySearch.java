package com.jigsaw.solver.image.internal.solve.search;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdge;

/** Shared grid constraints and contour comparisons for experimental assemblers. */
public final class AssemblySearch {
    private static final int[] DR = {0, 1, 0, -1};
    private static final int[] DC = {-1, 0, 1, 0};
    private static final long MAXIMUM_DENSE_CACHE_BYTES = 128L * 1024 * 1024;

    public record Move(int piece, int row, int column, int rotation, double cost, int neighbors) {
    }

    private final List<ContourAssembly.Piece> pieces;
    private final boolean[][] knownEdges;
    private final int rows;
    private final int columns;
    private final int[][] board;
    private final int[] rotations;
    private final boolean[] used;
    private final List<Move> placements;
    private final Map<Long, Double> distances;
    private final double[] denseDistances;
    private final BitSet computedDistances;
    private final double[] nearestCosts;
    private int occupied;

    public AssemblySearch(List<ContourAssembly.Piece> pieces, int rows, int columns) throws IOException {
        if (pieces == null || pieces.isEmpty() || rows < 2 || columns < 2
                || pieces.stream().anyMatch(java.util.Objects::isNull)
                || pieces.stream().map(ContourAssembly.Piece::id).distinct().count() != pieces.size()
                || pieces.size() > Integer.MAX_VALUE / 4) {
            throw new IOException("Assembly requires uniquely identified pieces and a rectangular grid.");
        }
        this.pieces = List.copyOf(pieces);
        knownEdges = new boolean[pieces.size()][];
        for (int index = 0; index < pieces.size(); index++) {
            knownEdges[index] = pieces.get(index).knownEdges();
        }
        this.rows = rows;
        this.columns = columns;
        board = new int[rows][columns];
        for (int[] row : board) {
            Arrays.fill(row, -1);
        }
        rotations = new int[pieces.size()];
        used = new boolean[pieces.size()];
        placements = new ArrayList<>();
        distances = new BoundedDistanceCache();
        long edgeCount = (long) pieces.size() * 4;
        long pairs = edgeCount * (edgeCount - 1) / 2;
        // Nine bytes per pair conservatively includes the double and its computed bit.
        denseDistances = pairs <= MAXIMUM_DENSE_CACHE_BYTES / 9 ? new double[(int) pairs] : null;
        computedDistances = new BitSet(denseDistances == null ? 0 : denseDistances.length);
        nearestCosts = new double[pieces.size() * 4];
        Arrays.fill(nearestCosts, Double.NaN);
        for (int index = 0; index < pieces.size(); index++) {
            var anchor = pieces.get(index).anchor();
            if (anchor == null) {
                continue;
            }
            if (anchor.row() < 0 || anchor.row() >= rows || anchor.column() < 0 || anchor.column() >= columns
                    || board[anchor.row()][anchor.column()] != -1) {
                throw new IOException("Fixed pieces have invalid or duplicate board cells.");
            }
            board[anchor.row()][anchor.column()] = index;
            used[index] = true;
            occupied++;
        }
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                int piece = board[row][column];
                if (piece >= 0 && !validFixedPiece(piece, row, column)) {
                    throw new IOException("Fixed pieces have inconsistent board geometry.");
                }
            }
        }
    }

    private AssemblySearch(AssemblySearch source) {
        pieces = source.pieces;
        knownEdges = source.knownEdges;
        rows = source.rows;
        columns = source.columns;
        board = new int[rows][];
        for (int row = 0; row < rows; row++) {
            board[row] = source.board[row].clone();
        }
        rotations = source.rotations.clone();
        used = source.used.clone();
        placements = new ArrayList<>(source.placements);
        distances = source.distances;
        denseDistances = source.denseDistances;
        computedDistances = source.computedDistances;
        nearestCosts = source.nearestCosts;
        occupied = source.occupied;
    }

    public AssemblySearch copy() {
        return new AssemblySearch(this);
    }

    public int rows() {
        return rows;
    }

    public int columns() {
        return columns;
    }

    public List<ContourAssembly.Piece> pieces() {
        return pieces;
    }

    public int pieceAt(int row, int column) {
        return board[row][column];
    }

    public int rotationAt(int row, int column) {
        int piece = board[row][column];
        if (piece < 0) {
            throw new IllegalArgumentException("The board cell is empty.");
        }
        return rotations[piece];
    }

    public int remaining() {
        return pieces.size() - occupied;
    }

    public List<Move> moves() {
        List<Move> result = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                if (board[row][column] >= 0 || (occupied > 0 && !hasNeighbor(row, column))) {
                    continue;
                }
                result.addAll(movesAt(row, column));
            }
        }
        return result;
    }

    /** Legal placements of unused pieces into one empty cell. */
    List<Move> movesAt(int row, int column) {
        List<Move> result = new ArrayList<>();
        for (int piece = 0; piece < pieces.size(); piece++) {
            if (!used[piece]) {
                for (int rotation = 0; rotation < 4; rotation++) {
                    Move move = candidate(piece, row, column, rotation);
                    if (move != null && (occupied == 0 || move.neighbors() > 0)) {
                        result.add(move);
                    }
                }
            }
        }
        return result;
    }

    /**
     * Row-major index of the empty cell bounded by the most observed contacts and board sides, or -1. Once a
     * piece is on the board, only cells with an observed contact can be filled.
     */
    int mostConstrainedCell() {
        int best = -1;
        int bestScore = -1;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                if (board[row][column] >= 0) {
                    continue;
                }
                int placed = 0;
                int sides = 0;
                for (int direction = 0; direction < 4; direction++) {
                    int r = row + DR[direction];
                    int c = column + DC[direction];
                    if (r < 0 || r >= rows || c < 0 || c >= columns) {
                        sides++;
                    } else if (board[r][c] >= 0
                            && knownEdges[board[r][c]][Math.floorMod(direction + 2 - rotations[board[r][c]], 4)]) {
                        placed++;
                    }
                }
                if (occupied > 0 && placed == 0) {
                    continue;
                }
                // Total constraints dominate; placed neighbors break ties.
                int score = (placed + sides) * 5 + placed;
                if (score > bestScore) {
                    best = row * columns + column;
                    bestScore = score;
                }
            }
        }
        return best;
    }

    public void place(Move move) {
        if (move.piece() < 0 || move.piece() >= pieces.size() || used[move.piece()]
                || move.row() < 0 || move.row() >= rows || move.column() < 0 || move.column() >= columns
                || move.rotation() < 0 || move.rotation() >= 4
                || board[move.row()][move.column()] >= 0) {
            throw new IllegalArgumentException("Invalid assembly placement.");
        }
        Move checked = candidate(move.piece(), move.row(), move.column(), move.rotation());
        if (checked == null || (occupied > 0 && checked.neighbors() == 0)) {
            throw new IllegalArgumentException("Placement does not fit the assembly.");
        }
        board[move.row()][move.column()] = move.piece();
        rotations[move.piece()] = move.rotation();
        used[move.piece()] = true;
        occupied++;
        placements.add(checked);
    }

    private boolean hasNeighbor(int row, int column) {
        for (int direction = 0; direction < 4; direction++) {
            int r = row + DR[direction];
            int c = column + DC[direction];
            if (r >= 0 && r < rows && c >= 0 && c < columns && board[r][c] >= 0) {
                return true;
            }
        }
        return false;
    }

    private boolean validFixedPiece(int piece, int row, int column) {
        var current = pieces.get(piece);
        for (int direction = 0; direction < 4; direction++) {
            if (!knownEdges[piece][direction]) {
                continue;
            }
            int r = row + DR[direction];
            int c = column + DC[direction];
            boolean outside = r < 0 || r >= rows || c < 0 || c >= columns;
            if (outside != (current.edges().get(direction).type() == ContourEdge.Type.FLAT)) {
                return false;
            }
            if (!outside && board[r][c] >= 0) {
                int other = board[r][c];
                int otherSide = (direction + 2) % 4;
                if (knownEdges[other][otherSide]
                        && !Double.isFinite(edgeCost(piece, direction, other, otherSide))) {
                    return false;
                }
            }
        }
        return true;
    }

    private Move candidate(int piece, int row, int column, int rotation) {
        var current = pieces.get(piece);
        double cost = 0;
        int neighbors = 0;
        for (int direction = 0; direction < 4; direction++) {
            int side = Math.floorMod(direction - rotation, 4);
            int r = row + DR[direction];
            int c = column + DC[direction];
            boolean outside = r < 0 || r >= rows || c < 0 || c >= columns;
            if (knownEdges[piece][side]
                    && outside != (current.edges().get(side).type() == ContourEdge.Type.FLAT)) {
                return null;
            }
            if (!outside && board[r][c] >= 0) {
                int other = board[r][c];
                int otherSide = Math.floorMod(direction + 2 - rotations[other], 4);
                if (knownEdges[piece][side] && knownEdges[other][otherSide]) {
                    double distance = edgeCost(piece, side, other, otherSide);
                    if (!Double.isFinite(distance)) {
                        return null;
                    }
                    cost += distance;
                    neighbors++;
                }
            }
        }
        return new Move(piece, row, column, rotation, neighbors == 0 ? Double.NaN : cost / neighbors, neighbors);
    }

    public double edgeCost(int firstPiece, int firstSide, int secondPiece, int secondSide) {
        if (firstPiece == secondPiece || !knownEdges[firstPiece][firstSide]
                || !knownEdges[secondPiece][secondSide]) {
            return Double.POSITIVE_INFINITY;
        }
        int first = firstPiece * 4 + firstSide;
        int second = secondPiece * 4 + secondSide;
        if (denseDistances != null) {
            int low = Math.min(first, second);
            int high = Math.max(first, second);
            int index = (int) ((long) high * (high - 1) / 2 + low);
            if (!computedDistances.get(index)) {
                denseDistances[index] = computeEdgeCost(firstPiece, firstSide, secondPiece, secondSide);
                computedDistances.set(index);
            }
            return denseDistances[index];
        }
        long key = ((long) Math.min(first, second) << 32) | (Math.max(first, second) & 0xffffffffL);
        return distances.computeIfAbsent(key,
                ignored -> computeEdgeCost(firstPiece, firstSide, secondPiece, secondSide));
    }

    private double computeEdgeCost(int firstPiece, int firstSide, int secondPiece, int secondSide) {
        var a = pieces.get(firstPiece).edges().get(firstSide);
        var b = pieces.get(secondPiece).edges().get(secondSide);
        if (!a.compatible(b)) {
            return Double.POSITIVE_INFINITY;
        }
        return (a.distance(b) + b.distance(a)) / 2;
    }

    public boolean bestBuddies(int firstPiece, int firstSide, int secondPiece, int secondSide) {
        double cost = edgeCost(firstPiece, firstSide, secondPiece, secondSide);
        if (!Double.isFinite(cost)) {
            return false;
        }
        return cost <= nearestCost(firstPiece, firstSide) + 1e-12
                && cost <= nearestCost(secondPiece, secondSide) + 1e-12;
    }

    private double nearestCost(int firstPiece, int firstSide) {
        int edge = firstPiece * 4 + firstSide;
        if (!Double.isNaN(nearestCosts[edge])) {
            return nearestCosts[edge];
        }
        double best = Double.POSITIVE_INFINITY;
        for (int piece = 0; piece < pieces.size(); piece++) {
            for (int side = 0; side < 4; side++) {
                best = Math.min(best, edgeCost(firstPiece, firstSide, piece, side));
            }
        }
        nearestCosts[edge] = best;
        return best;
    }

    public ContourAssembly.Result result(String label, Consumer<String> progress) throws IOException {
        if (occupied == 0) {
            throw new IOException(label + " could not place any piece on the board.");
        }
        List<ContourAssembly.Placement> result = new ArrayList<>();
        for (Move move : placements) {
            result.add(new ContourAssembly.Placement(pieces.get(move.piece()).id(),
                    move.row(), move.column(), move.rotation(), move.cost()));
        }
        List<String> unresolved = new ArrayList<>();
        for (int piece = 0; piece < pieces.size(); piece++) {
            if (!used[piece]) {
                unresolved.add(pieces.get(piece).id());
            }
        }
        var summary = new AssemblySummary(unresolved.isEmpty(), unresolved.size() + 1,
                occupied, pieces.size(), unresolved);
        if (!summary.complete()) {
            progress.accept("PARTIAL " + label + " assembly: " + occupied + "/" + pieces.size()
                    + " pieces placed; " + unresolved.size() + " unresolved pieces.");
        }
        return new ContourAssembly.Result(result, summary);
    }

    private static final class BoundedDistanceCache extends LinkedHashMap<Long, Double> {
        private static final long serialVersionUID = 1L;

        BoundedDistanceCache() {
            super(1024, 0.75f, true);
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Double> eldest) {
            return size() > 200_000;
        }
    }
}
