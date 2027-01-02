package com.jigsaw.solver.image.internal.solve.zolver;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ZolverEdgeCacheTest {
    @Test
    void preservesDirectedDistancesEvenWhenEntriesCollide() {
        var cache = new ZolverAssembly.EdgeDistanceCache(1);
        var tab = edge(ZolverAssembly.EdgeType.TAB, 1, true);
        var blank = edge(ZolverAssembly.EdgeType.BLANK, 2, true);
        var other = edge(ZolverAssembly.EdgeType.BLANK, 3, false);
        for (var pair : List.of(List.of(tab, blank), List.of(blank, tab),
                List.of(tab, other), List.of(tab, tab), List.of(tab, blank))) {
            double expected = ZolverAssembly.edgeDistance(pair.get(0), pair.get(1));
            assertEquals(expected, cache.applyAsDouble(pair.get(0), pair.get(1)));
        }
    }

    @Test
    void preservesWholeAssembliesWithAndWithoutColorAndAboveBeamLimit() throws Exception {
        for (int[] fixture : new int[][]{{2, 3, 1}, {3, 3, 7}, {4, 3, 42}, {9, 8, 19}}) {
            for (boolean color : new boolean[]{false, true}) {
                var pieces = pieces(fixture[0], fixture[1], fixture[2], color);
                var baseline = ZolverAssembly.solve(pieces, fixture[0], fixture[1], ZolverAssembly::edgeDistance);
                assertEquals(baseline, ZolverAssembly.solve(pieces, fixture[0], fixture[1]),
                        fixture[0] + "x" + fixture[1] + " color=" + color);
            }
        }
    }

    private static List<ZolverAssembly.Piece> pieces(int rows, int columns, int seed, boolean color) {
        List<ZolverAssembly.Piece> result = new ArrayList<>();
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                int id = row * columns + column;
                var top = row == 0 ? flat() : edge(ZolverAssembly.EdgeType.BLANK, id - columns, color);
                var right = column == columns - 1 ? flat() : edge(ZolverAssembly.EdgeType.TAB, id, color);
                var bottom = row == rows - 1 ? flat() : edge(ZolverAssembly.EdgeType.TAB, id, color);
                var left = column == 0 ? flat() : edge(ZolverAssembly.EdgeType.BLANK, id - 1, color);
                result.add(new ZolverAssembly.Piece(String.format("piece-%03d", id),
                        List.of(top, right, bottom, left)));
            }
        }
        Collections.shuffle(result, new Random(seed));
        return result;
    }

    private static ZolverAssembly.Edge flat() {
        return new ZolverAssembly.Edge(ZolverAssembly.EdgeType.FLAT, 10, new double[]{0, 0}, null);
    }

    private static ZolverAssembly.Edge edge(ZolverAssembly.EdgeType type, int id, boolean color) {
        double value = 0.1 + id * 0.01;
        double[][] colors = color ? new double[][]{{100, id * 2, id}, {100, id * 2, id}} : null;
        return new ZolverAssembly.Edge(type, 10,
                new double[]{0, type == ZolverAssembly.EdgeType.TAB ? -value : value}, colors);
    }
}
