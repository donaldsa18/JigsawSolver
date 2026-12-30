package com.jigsaw.solver.image.internal.solve.puzzlesolver;

import com.jigsaw.solver.core.AssemblySummary;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Greedy rotating disjoint-set assembly ported from puzzle.cpp and PuzzleDisjointSet.cpp. */
final class PuzzleSolverAssembly {
    private static final int[] DX = {-1, 0, 1, 0};
    private static final int[] DY = {0, 1, 0, -1};

    record Anchor(int row, int column) {
    }

    record Piece(String id, List<ContourEdge> edges, Anchor anchor, boolean[] knownEdges) {
        Piece {
            if (id == null || id.isBlank() || edges == null || edges.size() != 4
                    || edges.stream().anyMatch(java.util.Objects::isNull)
                    || knownEdges == null || knownEdges.length != 4) {
                throw new IllegalArgumentException("A PuzzleSolver piece needs an id and four edges.");
            }
            edges = List.copyOf(edges);
            knownEdges = knownEdges.clone();
        }

        Piece(String id, List<ContourEdge> edges) {
            this(id, edges, null, new boolean[] {true, true, true, true});
        }
    }

    record Placement(String pieceId, int row, int column, int rotation, double distance) {
    }

    record Result(List<Placement> placements, AssemblySummary summary) {
        Result {
            placements = List.copyOf(placements);
        }
    }

    private record Pose(int piece, int x, int y, int rotation) {
    }

    private record EdgeRef(int piece, int side, ContourEdge edge) {
        int id() {
            return piece * 4 + side;
        }
    }

    private final List<Piece> pieces;
    private final int rows;
    private final int columns;
    private final int[] parents;
    private final List<List<Pose>> clusters;
    private final boolean[] anchored;
    private int components;

    private PuzzleSolverAssembly(List<Piece> pieces, int rows, int columns) throws IOException {
        if (rows < 2 || columns < 2 || (long) rows * columns != pieces.size()
                || pieces.stream().anyMatch(java.util.Objects::isNull)
                || pieces.stream().map(Piece::id).distinct().count() != pieces.size()
                || pieces.size() > Integer.MAX_VALUE / 4) {
            throw new IOException("PuzzleSolver needs one uniquely identified piece per rectangular grid cell.");
        }
        this.pieces = List.copyOf(pieces);
        this.rows = rows;
        this.columns = columns;
        parents = new int[pieces.size()];
        clusters = new ArrayList<>();
        anchored = new boolean[pieces.size()];
        int anchorRoot = -1;
        for (int index = 0; index < pieces.size(); index++) {
            parents[index] = index;
            Anchor anchor = pieces.get(index).anchor();
            if (anchor != null && (anchor.row() < 0 || anchor.row() >= rows
                    || anchor.column() < 0 || anchor.column() >= columns)) {
                throw new IOException("PuzzleSolver placed-piece anchor is outside the board.");
            }
            clusters.add(new ArrayList<>(List.of(new Pose(index,
                    anchor == null ? 0 : anchor.column(), anchor == null ? 0 : anchor.row(), 0))));
            components++;
            if (anchor != null) {
                if (anchorRoot < 0) {
                    anchorRoot = index;
                    anchored[index] = true;
                } else {
                    parents[index] = anchorRoot;
                    clusters.get(anchorRoot).addAll(clusters.get(index));
                    clusters.set(index, List.of());
                    components--;
                }
            }
        }
        if (anchorRoot >= 0 && (contacts(clusters.get(anchorRoot)) == null
                || fitted(clusters.get(anchorRoot), true) == null)) {
            throw new IOException("PuzzleSolver existing placements have inconsistent board geometry.");
        }
    }

    static Result solve(List<Piece> pieces, int rows, int columns, Consumer<String> progress)
            throws IOException {
        return new PuzzleSolverAssembly(pieces, rows, columns).assemble(progress);
    }

    private Result assemble(Consumer<String> progress) throws IOException {
        MatchHeap matches = costs(progress);
        Set<Integer> order = new LinkedHashSet<>();
        double[] selectedCosts = new double[pieces.size()];
        Arrays.fill(selectedCosts, Double.NaN);
        while (components > 1 && !matches.isEmpty()) {
            mergeNext(matches, order, selectedCosts, progress);
        }
        List<Pose> finalPoses = null;
        boolean selectedAnchored = false;
        for (int index = 0; index < clusters.size(); index++) {
            if (parents[index] != index || clusters.get(index).isEmpty()) {
                continue;
            }
            List<Pose> candidate = fitted(clusters.get(index), anchored[index]);
            if (candidate != null && (finalPoses == null || anchored[index] && !selectedAnchored
                    || anchored[index] == selectedAnchored && candidate.size() > finalPoses.size())) {
                finalPoses = candidate;
                selectedAnchored = anchored[index];
            }
        }
        if (finalPoses == null) {
            throw new IOException("PuzzleSolver could not produce a grid-fitting assembly, even as a partial result.");
        }
        Map<Integer, Pose> byPiece = new HashMap<>();
        for (Pose pose : finalPoses) {
            byPiece.put(pose.piece(), pose);
        }
        List<Placement> placements = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        for (int index = 0; index < pieces.size(); index++) {
            if (pieces.get(index).anchor() == null) {
                if (byPiece.containsKey(index)) {
                    order.add(index);
                } else {
                    unresolved.add(pieces.get(index).id());
                }
            }
        }
        for (int index : order) {
            Pose pose = byPiece.get(index);
            if (pose != null) {
                placements.add(new Placement(pieces.get(index).id(), pose.y(), pose.x(),
                        pose.rotation(), selectedCosts[index]));
            }
        }
        AssemblySummary summary = new AssemblySummary(components == 1, components, finalPoses.size(),
                pieces.size(), unresolved);
        if (!summary.complete()) {
            progress.accept("PARTIAL PuzzleSolver assembly: " + summary.assembledPieces() + "/" + summary.totalPieces()
                    + " pieces in the " + (selectedAnchored ? "anchored" : "largest grid-fitting") + " cluster; "
                    + unresolved.size() + " unresolved pieces; " + components + " clusters remain. "
                    + "No further valid greedy merges were found.");
        }
        return new Result(placements, summary);
    }

    private void mergeNext(MatchHeap matches, Set<Integer> order, double[] selectedCosts,
            Consumer<String> progress) {
        int match = matches.remove();
        long pair = matches.pairs[match];
        int first = (int) (pair >>> 32);
        int second = (int) pair;
        int a = root(first / 4);
        int b = root(second / 4);
        if (a == b) {
            return;
        }
        if (anchored[b]) {
            int swap = a;
            a = b;
            b = swap;
            swap = first;
            first = second;
            second = swap;
        }
        List<Pose> firstCluster = clusters.get(a);
        List<Pose> secondCluster = clusters.get(b);
        Pose firstPose = find(firstCluster, first / 4);
        if (!anchored[a]) {
            firstCluster = rotate(firstCluster, Math.floorMod(2 - first % 4 - firstPose.rotation(), 4));
            firstPose = find(firstCluster, first / 4);
        }
        int direction = Math.floorMod(first % 4 + firstPose.rotation(), 4);
        Pose secondPose = find(secondCluster, second / 4);
        secondCluster = rotate(secondCluster,
                Math.floorMod(direction + 2 - second % 4 - secondPose.rotation(), 4));
        secondPose = find(secondCluster, second / 4);
        int offsetX = firstPose.x() + DX[direction] - secondPose.x();
        int offsetY = firstPose.y() + DY[direction] - secondPose.y();
        List<Pose> joined = new ArrayList<>(firstCluster);
        for (Pose pose : secondCluster) {
            joined.add(new Pose(pose.piece(), pose.x() + offsetX, pose.y() + offsetY, pose.rotation()));
        }
        if (contacts(joined) == null || fitted(joined, anchored[a]) == null) {
            return;
        }
        clusters.set(a, joined);
        clusters.set(b, List.of());
        parents[b] = a;
        components--;
        for (Pose pose : joined) {
            if (pieces.get(pose.piece()).anchor() == null && order.add(pose.piece())) {
                selectedCosts[pose.piece()] = matches.costs[match];
            }
        }
        if (components == 1 || components % 32 == 0) {
            progress.accept("PuzzleSolver assembly: " + components + " clusters remaining.");
        }
    }

    private MatchHeap costs(Consumer<String> progress) throws IOException {
        List<EdgeRef> edges = new ArrayList<>();
        int[][] counts = new int[pieces.size()][2];
        int tabs = 0;
        int holes = 0;
        for (int piece = 0; piece < pieces.size(); piece++) {
            for (int side = 0; side < 4; side++) {
                ContourEdge edge = pieces.get(piece).edges().get(side);
                if (pieces.get(piece).knownEdges()[side] && edge.type() != ContourEdge.Type.FLAT) {
                    edges.add(new EdgeRef(piece, side, edge));
                    int type = edge.type() == ContourEdge.Type.TAB ? 0 : 1;
                    counts[root(piece)][type]++;
                    if (type == 0) {
                        tabs++;
                    } else {
                        holes++;
                    }
                }
            }
        }
        long total = (long) tabs * holes;
        for (int[] count : counts) {
            total -= (long) count[0] * count[1];
        }
        if (total > Integer.MAX_VALUE) {
            throw new IOException("PuzzleSolver edge-pair count exceeds the supported array size: " + total);
        }
        MatchHeap result = new MatchHeap((int) total);
        progress.accept("PuzzleSolver edge costs: 0/" + total + " pairs.");
        for (int first = 0; first < edges.size(); first++) {
            EdgeRef a = edges.get(first);
            for (int second = first + 1; second < edges.size(); second++) {
                EdgeRef b = edges.get(second);
                if (root(a.piece()) != root(b.piece()) && a.edge().compatible(b.edge())) {
                    double cost = a.edge().distance(b.edge());
                    if (!Double.isFinite(cost)) {
                        throw new IOException("PuzzleSolver produced an invalid contour-edge distance.");
                    }
                    result.add(a.id(), b.id(), cost);
                    if (result.size % 131072 == 0 || result.size == total) {
                        progress.accept(String.format(Locale.ROOT,
                                "PuzzleSolver edge costs: %d/%d pairs (%.1f%%).",
                                result.size, total, result.size * 100.0 / total));
                    }
                }
            }
        }
        result.heapify();
        return result;
    }

    private int root(int piece) {
        int result = piece;
        while (parents[result] != result) {
            result = parents[result];
        }
        while (parents[piece] != piece) {
            int next = parents[piece];
            parents[piece] = result;
            piece = next;
        }
        return result;
    }

    private static Pose find(List<Pose> poses, int piece) {
        return poses.stream().filter(pose -> pose.piece() == piece).findFirst().orElseThrow();
    }

    private static List<Pose> rotate(List<Pose> poses, int rotation) {
        List<Pose> result = new ArrayList<>();
        for (Pose pose : poses) {
            int x = pose.x();
            int y = pose.y();
            for (int turn = 0; turn < rotation; turn++) {
                int previousX = x;
                x = y;
                y = -previousX;
            }
            result.add(new Pose(pose.piece(), x, y, (pose.rotation() + rotation) & 3));
        }
        return result;
    }

    private Map<Long, Pose> contacts(List<Pose> poses) {
        Map<Long, Pose> locations = new HashMap<>();
        for (Pose pose : poses) {
            if (locations.put(key(pose.x(), pose.y()), pose) != null) {
                return null;
            }
        }
        for (Pose pose : poses) {
            for (int direction = 0; direction < 4; direction++) {
                Pose other = locations.get(key(pose.x() + DX[direction], pose.y() + DY[direction]));
                if (other != null) {
                    int side = Math.floorMod(direction - pose.rotation(), 4);
                    int otherSide = Math.floorMod(direction + 2 - other.rotation(), 4);
                    Piece first = pieces.get(pose.piece());
                    Piece second = pieces.get(other.piece());
                    if (first.knownEdges()[side] && second.knownEdges()[otherSide]
                            && !first.edges().get(side).compatible(second.edges().get(otherSide))) {
                        return null;
                    }
                }
            }
        }
        return locations;
    }

    private List<Pose> fitted(List<Pose> poses, boolean fixed) {
        for (int rotation = 0; rotation < (fixed ? 1 : 4); rotation++) {
            List<Pose> rotated = rotate(poses, rotation);
            FitBounds bounds = new FitBounds();
            for (Pose pose : rotated) {
                constrainBounds(bounds, pose);
            }
            int minX = bounds.minX;
            int maxX = bounds.maxX;
            int minY = bounds.minY;
            int maxY = bounds.maxY;
            if (minX <= maxX && minY <= maxY && (!fixed || minX <= 0 && maxX >= 0 && minY <= 0 && maxY >= 0)) {
                int offsetX = fixed ? 0 : minX;
                int offsetY = fixed ? 0 : minY;
                return rotated.stream().map(pose -> new Pose(pose.piece(),
                        pose.x() + offsetX, pose.y() + offsetY, pose.rotation())).toList();
            }
        }
        return null;
    }

    private static final class FitBounds {
        private int minX = Integer.MIN_VALUE;
        private int maxX = Integer.MAX_VALUE;
        private int minY = Integer.MIN_VALUE;
        private int maxY = Integer.MAX_VALUE;
    }

    private void constrainBounds(FitBounds bounds, Pose pose) {
        bounds.minX = Math.max(bounds.minX, -pose.x());
        bounds.maxX = Math.min(bounds.maxX, columns - 1 - pose.x());
        bounds.minY = Math.max(bounds.minY, -pose.y());
        bounds.maxY = Math.min(bounds.maxY, rows - 1 - pose.y());
        Piece piece = pieces.get(pose.piece());
        for (int side = 0; side < 4; side++) {
            if (!piece.knownEdges()[side]) {
                continue;
            }
            int direction = (side + pose.rotation()) & 3;
            boolean flat = piece.edges().get(side).type() == ContourEdge.Type.FLAT;
            switch (direction) {
                case 0 -> {
                    bounds.minX = Math.max(bounds.minX, (flat ? 0 : 1) - pose.x());
                    if (flat) {
                        bounds.maxX = Math.min(bounds.maxX, -pose.x());
                    }
                }
                case 1 -> {
                    bounds.maxY = Math.min(bounds.maxY, rows - (flat ? 1 : 2) - pose.y());
                    if (flat) {
                        bounds.minY = Math.max(bounds.minY, rows - 1 - pose.y());
                    }
                }
                case 2 -> {
                    bounds.maxX = Math.min(bounds.maxX, columns - (flat ? 1 : 2) - pose.x());
                    if (flat) {
                        bounds.minX = Math.max(bounds.minX, columns - 1 - pose.x());
                    }
                }
                case 3 -> {
                    bounds.minY = Math.max(bounds.minY, (flat ? 0 : 1) - pose.y());
                    if (flat) {
                        bounds.maxY = Math.min(bounds.maxY, -pose.y());
                    }
                }
                default -> throw new IllegalStateException("Invalid puzzle edge direction.");
            }
        }
    }

    private static long key(int x, int y) {
        return (long) x << 32 | y & 0xffffffffL;
    }

    private static final class MatchHeap {
        private final long[] pairs;
        private final double[] costs;
        private final int[] heap;
        private int size;
        private int remaining;

        MatchHeap(int capacity) {
            pairs = new long[capacity];
            costs = new double[capacity];
            heap = new int[capacity];
        }

        void add(int first, int second, double cost) {
            pairs[size] = (long) first << 32 | second & 0xffffffffL;
            costs[size] = cost;
            heap[size] = size;
            size++;
        }

        void heapify() {
            remaining = size;
            for (int index = remaining / 2 - 1; index >= 0; index--) {
                down(index);
            }
        }

        boolean isEmpty() {
            return remaining == 0;
        }

        int remove() {
            int result = heap[0];
            heap[0] = heap[--remaining];
            if (remaining > 0) {
                down(0);
            }
            return result;
        }

        private boolean less(int first, int second) {
            int comparison = Double.compare(costs[heap[first]], costs[heap[second]]);
            return comparison < 0 || comparison == 0 && pairs[heap[first]] < pairs[heap[second]];
        }

        private void down(int index) {
            while (index < remaining / 2) {
                int child = index * 2 + 1;
                if (child + 1 < remaining && less(child + 1, child)) {
                    child++;
                }
                if (!less(child, index)) {
                    return;
                }
                int swap = heap[index];
                heap[index] = heap[child];
                heap[child] = swap;
                index = child;
            }
        }
    }
}
