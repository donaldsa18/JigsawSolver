package com.jigsaw.solver.image.internal.solve.zolver;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Border-first assembly using complementary edge shapes and edge artwork.
 * Inspired by Zolver, Copyright (c) 2018 Kawaboongawa and co, MIT License.
 */
final class ZolverAssembly {
    private static final int MAX_BACKTRACKS = 2048;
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

    private ZolverAssembly() {
    }

    static List<Placement> solve(List<Piece> pieces, int rows, int columns) throws IOException {
        Objects.requireNonNull(pieces, "pieces");
        if (rows < 2 || columns < 2 || (long) rows * columns != pieces.size()
                || pieces.stream().anyMatch(Objects::isNull)
                || pieces.stream().map(Piece::id).distinct().count() != pieces.size()) {
            throw new IOException("A complete rectangular puzzle needs one uniquely identified piece per cell.");
        }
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
            Choice best = choose(board, remaining, rejected.get(step), step);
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

    private static Choice choose(Choice[][] board, List<Piece> remaining, Set<Choice> rejected, int step) {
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
                        double distance = distance(board, piece, row, column, rotation);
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
    @SuppressWarnings("PMD.CompareObjectsWithEquals")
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
                double value = edgeDistance(edge, other.piece().edge((direction + 2) % 4, other.rotation()));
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
}
