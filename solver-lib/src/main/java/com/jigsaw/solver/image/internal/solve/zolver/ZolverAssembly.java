package com.jigsaw.solver.image.internal.solve.zolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.ToDoubleBiFunction;

import com.jigsaw.solver.image.internal.solve.contour.EdgeArtwork;
/**
 * Border-first assembly using complementary edge shapes and edge artwork.
 * Inspired by Zolver, Copyright (c) 2018 Kawaboongawa and co, MIT License.
 */
final class ZolverAssembly {
    private static final int MAX_BACKTRACKS = 2048;
    private static final int BEAM_WIDTH = 256;
    private static final int MAX_BEAM_PIECES = 64;
    private static final Comparator<Piece> PIECE_ORDER = Comparator.comparing(Piece::id);

    enum EdgeType {
        FLAT, TAB, BLANK
    }

    record Edge(EdgeType type, double length, double[] shape, double[][] colors) {
        Edge {
            Objects.requireNonNull(type, "type");
            if (!Double.isFinite(length) || length <= 0 || shape == null || shape.length < 2) {
                throw new IllegalArgumentException("Invalid puzzle edge.");
            }
            shape = shape.clone();
            for (double value : shape) {
                if (!Double.isFinite(value)) {
                    throw new IllegalArgumentException("Invalid edge shape.");
                }
            }
            if (colors != null) {
                if (colors.length != shape.length) {
                    throw new IllegalArgumentException("Edge colors must match the shape samples.");
                }
                double[][] copy = new double[colors.length][];
                for (int i = 0; i < colors.length; i++) {
                    if (colors[i] == null || colors[i].length != 3) {
                        throw new IllegalArgumentException("Invalid edge color.");
                    }
                    copy[i] = colors[i].clone();
                    for (double value : copy[i]) {
                        if (!Double.isFinite(value)) {
                            throw new IllegalArgumentException("Invalid edge color.");
                        }
                    }
                }
                colors = copy;
            }
        }
    }

    record Piece(String id, List<Edge> edges) {
        Piece {
            if (id == null || id.isBlank() || edges == null || edges.size() != 4
                    || edges.stream().anyMatch(Objects::isNull)) {
                throw new IllegalArgumentException("Each puzzle piece needs an id and four edges.");
            }
            edges = List.copyOf(edges);
        }

        Edge edge(int direction, int rotation) {
            return edges.get(Math.floorMod(direction - rotation, 4));
        }
    }

    record Placement(String pieceId, int row, int column, int rotation, int neighbors, double distance) {
    }

    private record Choice(Piece piece, int row, int column, int rotation, int neighbors, double distance) {
    }

    private record State(Choice[][] board, List<Piece> remaining, List<Placement> placements, double cost) {
    }

    static final class EdgeDistanceCache implements ToDoubleBiFunction<Edge, Edge> {
        private final Edge[] first;
        private final Edge[] second;
        private final double[] distances;
        private final ToDoubleBiFunction<Edge, Edge> scorer;

        EdgeDistanceCache(int capacity) {
            this(capacity, ZolverAssembly::edgeDistance);
        }

        EdgeDistanceCache(int capacity, ToDoubleBiFunction<Edge, Edge> scorer) {
            first = new Edge[capacity];
            second = new Edge[capacity];
            distances = new double[capacity];
            this.scorer = scorer;
        }

        @Override
        @SuppressWarnings({"PMD.CompareObjectsWithEquals", "ReferenceEquality"})
        public double applyAsDouble(Edge a, Edge b) {
            int index = (31 * System.identityHashCode(a) + System.identityHashCode(b)) & (first.length - 1);
            if (first[index] != a || second[index] != b) {
                distances[index] = scorer.applyAsDouble(a, b);
                first[index] = a;
                second[index] = b;
            }
            return distances[index];
        }
    }

    private ZolverAssembly() {
    }

    static List<Placement> solve(List<Piece> pieces, int rows, int columns) throws IOException {
        return solve(pieces, rows, columns, false);
    }

    static List<Placement> solve(List<Piece> pieces, int rows, int columns, boolean elastic) throws IOException {
        Objects.requireNonNull(pieces, "pieces");
        ToDoubleBiFunction<Edge, Edge> scorer = elastic
                ? ZolverAssembly::elasticEdgeDistance
                : ZolverAssembly::edgeDistance;
        return solve(pieces, rows, columns, pieces.size() > MAX_BEAM_PIECES
                ? new EdgeDistanceCache(1 << 16, scorer)
                : scorer);
    }

    static List<Placement> solve(List<Piece> pieces, int rows, int columns,
            ToDoubleBiFunction<Edge, Edge> edgeDistance) throws IOException {
        Objects.requireNonNull(pieces, "pieces");
        if (rows < 2 || columns < 2 || (long) rows * columns != pieces.size()
                || pieces.stream().anyMatch(Objects::isNull)
                || pieces.stream().map(Piece::id).distinct().count() != pieces.size()) {
            throw new IOException("A complete rectangular puzzle needs one uniquely identified piece per cell.");
        }
        List<Placement> greedy = null;
        IOException failure = null;
        try {
            greedy = solveGreedy(pieces, rows, columns, edgeDistance);
        } catch (IOException exception) {
            failure = exception;
        }
        if (pieces.size() <= MAX_BEAM_PIECES) {
            List<Placement> searched = search(pieces, rows, columns, edgeDistance);
            if (searched != null && (greedy == null || totalDistance(searched) < totalDistance(greedy))) {
                return searched;
            }
        }
        if (greedy != null) {
            return greedy;
        }
        throw failure;
    }

    private static double totalDistance(List<Placement> placements) {
        return placements.stream().mapToDouble(Placement::distance).sum();
    }

    private static List<Placement> search(List<Piece> pieces, int rows, int columns,
            ToDoubleBiFunction<Edge, Edge> edgeDistance) {
        List<Piece> ordered = pieces.stream().sorted(PIECE_ORDER).toList();
        Piece anchor = rows == columns ? firstCorner(ordered) : null;
        // The concrete type makes the intentional identity-based keys explicit.
        @SuppressWarnings("PMD.LooseCoupling")
        IdentityHashMap<Edge, Integer> indexes = new IdentityHashMap<>();
        List<Edge> edges = new ArrayList<>();
        for (Piece piece : ordered) {
            for (Edge edge : piece.edges()) {
                if (!indexes.containsKey(edge)) {
                    indexes.put(edge, edges.size());
                    edges.add(edge);
                }
            }
        }
        double[][] distances = new double[edges.size()][edges.size()];
        for (int a = 0; a < edges.size(); a++) {
            for (int b = 0; b < edges.size(); b++) {
                distances[a][b] = edgeDistance.applyAsDouble(edges.get(a), edges.get(b));
            }
        }
        List<State> states = List.of(new State(new Choice[rows][columns], ordered, List.of(), 0));
        for (int step = 0; step < pieces.size(); step++) {
            int[] cell = nextCell(states.get(0).board(), step);
            List<State> next = new ArrayList<>();
            for (State state : states) {
                for (Piece piece : state.remaining()) {
                    // A square puzzle can always rotate its lowest-id corner into the initial cell.
                    if (step == 0 && anchor != null && !piece.equals(anchor)) {
                        continue;
                    }
                    for (int rotation = 0; rotation < 4; rotation++) {
                        double distance = distance(state.board(), piece, cell[0], cell[1], rotation,
                                (first, second) -> distances[indexes.get(first)][indexes.get(second)]);
                        if (!Double.isFinite(distance)) {
                            continue;
                        }
                        Choice[][] board = new Choice[rows][];
                        for (int row = 0; row < rows; row++) {
                            board[row] = state.board()[row].clone();
                        }
                        int neighbors = neighbors(board, cell[0], cell[1]);
                        board[cell[0]][cell[1]] = new Choice(
                                piece, cell[0], cell[1], rotation, neighbors, distance);
                        List<Piece> remaining = new ArrayList<>(state.remaining());
                        remaining.remove(piece);
                        List<Placement> placements = new ArrayList<>(state.placements());
                        placements.add(new Placement(piece.id(), cell[0], cell[1], rotation, neighbors, distance));
                        next.add(new State(board, remaining, placements, state.cost() + distance));
                    }
                }
            }
            if (next.isEmpty()) {
                return null;
            }
            // Stable sorting keeps equal-cost assemblies deterministic.
            next.sort(Comparator.comparingDouble(State::cost));
            states = List.copyOf(next.subList(0, Math.min(BEAM_WIDTH, next.size())));
        }
        return List.copyOf(states.get(0).placements());
    }

    private static Piece firstCorner(List<Piece> ordered) {
        return ordered.stream()
                .filter(piece -> piece.edges().stream().filter(edge -> edge.type() == EdgeType.FLAT).count() == 2)
                .findFirst().orElse(null);
    }

    private static int[] nextCell(Choice[][] board, int step) {
        int[] best = null;
        int mostNeighbors = -1;
        boolean borderPhase = step < 2 * board.length + 2 * board[0].length - 4;
        for (int row = 0; row < board.length; row++) {
            for (int column = 0; column < board[0].length; column++) {
                if (board[row][column] == null
                        && borderPhase == border(row, column, board.length, board[0].length)) {
                    int count = neighbors(board, row, column);
                    if (count > mostNeighbors) {
                        mostNeighbors = count;
                        best = new int[]{row, column};
                    }
                }
            }
        }
        return best;
    }

    private static List<Placement> solveGreedy(List<Piece> pieces, int rows, int columns,
            ToDoubleBiFunction<Edge, Edge> edgeDistance) throws IOException {
        List<Piece> remaining = new ArrayList<>(pieces);
        remaining.sort(PIECE_ORDER);
        Choice[][] board = new Choice[rows][columns];
        List<Placement> result = new ArrayList<>();
        List<Set<Choice>> rejected = new ArrayList<>();
        int backtracks = 0;
        while (result.size() < rows * columns) {
            int step = result.size();
            if (rejected.size() <= step) {
                rejected.add(new HashSet<>());
            }
            Choice best = choose(board, remaining, rejected.get(step), step, edgeDistance);
            if (best == null) {
                if (step == 0) {
                    throw new IOException("Could not assemble the puzzle: no compatible assembly was found.");
                }
                if (backtracks >= MAX_BACKTRACKS) {
                    throw new IOException("Could not assemble the puzzle after placing " + step + " of "
                            + pieces.size() + " pieces: the backtracking limit of " + MAX_BACKTRACKS
                            + " was reached. A compatible assembly may still exist.");
                }
                backtracks++;
                rejected.remove(step);
                Placement previous = result.remove(step - 1);
                Choice undone = board[previous.row()][previous.column()];
                board[previous.row()][previous.column()] = null;
                int insertion = java.util.Collections.binarySearch(remaining, undone.piece(), PIECE_ORDER);
                remaining.add(-insertion - 1, undone.piece());
                rejected.get(step - 1).add(undone);
                continue;
            }
            board[best.row()][best.column()] = best;
            remaining.remove(best.piece());
            result.add(new Placement(best.piece().id(), best.row(), best.column(), best.rotation(),
                    best.neighbors(), best.distance()));
        }
        return List.copyOf(result);
    }

    private static Choice choose(Choice[][] board, List<Piece> remaining, Set<Choice> rejected, int step,
            ToDoubleBiFunction<Edge, Edge> edgeDistance) {
        int rows = board.length;
        int columns = board[0].length;
        boolean borderPhase = step < 2 * rows + 2 * columns - 4;
        Choice best = null;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                if (board[row][column] != null || borderPhase != border(row, column, rows, columns)) {
                    continue;
                }
                int neighbors = neighbors(board, row, column);
                if (step > 0 && neighbors == 0) {
                    continue;
                }
                for (Piece piece : remaining) {
                    for (int rotation = 0; rotation < 4; rotation++) {
                        double distance = distance(board, piece, row, column, rotation, edgeDistance);
                        if (!Double.isFinite(distance)) {
                            continue;
                        }
                        Choice candidate = new Choice(piece, row, column, rotation, neighbors, distance);
                        if (rejected.contains(candidate)) {
                            continue;
                        }
                        if (better(candidate, best)
                                && (!borderPhase || cornersFeasible(board, candidate, remaining))) {
                            best = candidate;
                        }
                    }
                }
            }
        }
        return best;
    }

    private static boolean better(Choice candidate, Choice best) {
        return best == null || candidate.neighbors() > best.neighbors()
                || (candidate.neighbors() == best.neighbors() && candidate.distance() < best.distance());
    }

    // The candidate is the same instance drawn from remaining; identity excludes only that piece.
    @SuppressWarnings({"PMD.CompareObjectsWithEquals", "ReferenceEquality"})
    private static boolean cornersFeasible(Choice[][] board, Choice candidate, List<Piece> remaining) {
        int rows = board.length;
        int columns = board[0].length;
        int[][] corners = {{0, 0}, {0, columns - 1}, {rows - 1, 0}, {rows - 1, columns - 1}};
        List<Piece> available = new ArrayList<>();
        for (Piece piece : remaining) {
            if (piece != candidate.piece()
                    && piece.edges().stream().filter(edge -> edge.type() == EdgeType.FLAT).count() == 2) {
                available.add(piece);
            }
        }
        board[candidate.row()][candidate.column()] = candidate;
        try {
            return cornersFeasible(board, corners, 0, available);
        } finally {
            board[candidate.row()][candidate.column()] = null;
        }
    }

    private static boolean cornersFeasible(Choice[][] board, int[][] corners, int index, List<Piece> available) {
        if (index == corners.length) {
            return true;
        }
        int row = corners[index][0];
        int column = corners[index][1];
        if (board[row][column] != null) {
            return cornersFeasible(board, corners, index + 1, available);
        }
        for (int i = 0; i < available.size(); i++) {
            Piece piece = available.get(i);
            for (int rotation = 0; rotation < 4; rotation++) {
                if (Double.isFinite(distance(board, piece, row, column, rotation))) {
                    available.remove(i);
                    boolean feasible = cornersFeasible(board, corners, index + 1, available);
                    available.add(i, piece);
                    if (feasible) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean border(int row, int column, int rows, int columns) {
        return row == 0 || column == 0 || row == rows - 1 || column == columns - 1;
    }

    private static int neighbors(Choice[][] board, int row, int column) {
        int count = 0;
        if (row > 0 && board[row - 1][column] != null) {
            count++;
        }
        if (column + 1 < board[0].length && board[row][column + 1] != null) {
            count++;
        }
        if (row + 1 < board.length && board[row + 1][column] != null) {
            count++;
        }
        if (column > 0 && board[row][column - 1] != null) {
            count++;
        }
        return count;
    }

    private static double distance(Choice[][] board, Piece piece, int row, int column, int rotation) {
        return distance(board, piece, row, column, rotation, ZolverAssembly::edgeDistance);
    }

    private static double distance(Choice[][] board, Piece piece, int row, int column, int rotation,
            ToDoubleBiFunction<Edge, Edge> edgeDistance) {
        int[] dr = {-1, 0, 1, 0};
        int[] dc = {0, 1, 0, -1};
        double result = 0;
        for (int direction = 0; direction < 4; direction++) {
            int r = row + dr[direction];
            int c = column + dc[direction];
            Edge edge = piece.edge(direction, rotation);
            if (r < 0 || r >= board.length || c < 0 || c >= board[0].length) {
                if (edge.type() != EdgeType.FLAT) {
                    return Double.POSITIVE_INFINITY;
                }
            } else if (edge.type() == EdgeType.FLAT) {
                return Double.POSITIVE_INFINITY;
            } else if (board[r][c] != null) {
                Choice other = board[r][c];
                double value = edgeDistance.applyAsDouble(
                        edge, other.piece().edge((direction + 2) % 4, other.rotation()));
                if (!Double.isFinite(value)) {
                    return value;
                }
                result += value;
            }
        }
        return result;
    }

    static double edgeDistance(Edge first, Edge second) {
        if (first.type() == EdgeType.FLAT || second.type() == EdgeType.FLAT
                || first.type() == second.type()) {
            return Double.POSITIVE_INFINITY;
        }
        double meanLength = (first.length() + second.length()) / 2;
        double lengthError = Math.abs(first.length() - second.length()) / meanLength;
        if (lengthError >= 0.2) {
            return Double.POSITIVE_INFINITY;
        }
        int samples = Math.max(first.shape().length, second.shape().length);
        double shapeError = 0;
        double colorError = 0;
        boolean hasColor = first.colors() != null && second.colors() != null;
        for (int i = 0; i < samples; i++) {
            int a = i * (first.shape().length - 1) / (samples - 1);
            int b = (samples - 1 - i) * (second.shape().length - 1) / (samples - 1);
            double delta = first.shape()[a] + second.shape()[b];
            shapeError += delta * delta;
            if (hasColor) {
                double da = first.colors()[a][1] - second.colors()[b][1];
                double db = first.colors()[a][2] - second.colors()[b][2];
                colorError += Math.hypot(da, db) / 255;
            }
        }
        return lengthError + Math.sqrt(shapeError / samples) + colorError / samples;
    }

    static double elasticEdgeDistance(Edge first, Edge second) {
        double baseline = edgeDistance(first, second);
        if (!Double.isFinite(baseline) || first.colors() == null || second.colors() == null) {
            return baseline;
        }
        int samples = Math.max(first.shape().length, second.shape().length);
        double pointwise = 0;
        for (int i = 0; i < samples; i++) {
            int a = i * (first.shape().length - 1) / (samples - 1);
            int b = (samples - 1 - i) * (second.shape().length - 1) / (samples - 1);
            pointwise += EdgeArtwork.colorDistance(first.colors()[a], second.colors()[b]);
        }
        return baseline - pointwise / samples + EdgeArtwork.distance(first.colors(), second.colors());
    }
}
