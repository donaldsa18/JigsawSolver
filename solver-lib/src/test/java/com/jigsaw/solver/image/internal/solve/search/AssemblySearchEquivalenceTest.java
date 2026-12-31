package com.jigsaw.solver.image.internal.solve.search;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.image.internal.solve.bestbuddy.BestBuddyAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdge;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdgeTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AssemblySearchEquivalenceTest {
    @Test
    void edgeCostsMatchDirectSymmetricScoringAndCopies() throws Exception {
        var tab = new ContourEdge(ContourEdgeTest.profile(40, true));
        var hole = new ContourEdge(ContourEdgeTest.profile(55, false));
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
        var known = new boolean[]{true, true, false, true};
        var pieces = List.of(new ContourAssembly.Piece("a", List.of(tab, flat, hole, tab), null, known),
                new ContourAssembly.Piece("b", List.of(hole, tab, flat, hole)));
        known[0] = false;
        var search = new AssemblySearch(pieces, 2, 2);
        var copy = search.copy();
        var returnedMask = pieces.get(0).knownEdges();
        returnedMask[0] = false;
        for (int first = 0; first < 2; first++) {
            for (int a = 0; a < 4; a++) {
                for (int second = 0; second < 2; second++) {
                    for (int b = 0; b < 4; b++) {
                        var p = pieces.get(first);
                        var q = pieces.get(second);
                        double expected = first == second || !p.knownEdges()[a] || !q.knownEdges()[b]
                                || !p.edges().get(a).compatible(q.edges().get(b))
                                        ? Double.POSITIVE_INFINITY
                                        : (p.edges().get(a).distance(q.edges().get(b))
                                                + q.edges().get(b).distance(p.edges().get(a))) / 2;
                        assertEquals(Double.doubleToLongBits(expected),
                                Double.doubleToLongBits(search.edgeCost(first, a, second, b)));
                        assertEquals(Double.doubleToLongBits(expected),
                                Double.doubleToLongBits(copy.edgeCost(second, b, first, a)));
                    }
                }
            }
        }
    }

    @Test
    void moveOrderAndScoresAreStableAcrossSearchCopies() throws Exception {
        var tab = new ContourEdge(ContourEdgeTest.profile(40, true));
        var hole = new ContourEdge(ContourEdgeTest.profile(55, false));
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
        var pieces = new ArrayList<ContourAssembly.Piece>();
        pieces.add(new ContourAssembly.Piece("a", List.of(flat, tab, tab, flat)));
        pieces.add(new ContourAssembly.Piece("b", List.of(hole, tab, flat, flat)));
        pieces.add(new ContourAssembly.Piece("c", List.of(flat, flat, tab, hole)));
        pieces.add(new ContourAssembly.Piece("d", List.of(hole, flat, flat, hole)));
        var search = new AssemblySearch(pieces, 2, 2);
        search.place(search.moves().get(0));
        var copy = search.copy();
        double score = 0x1.5adbc5f01d5d2p-4;
        assertEquals(List.of(new AssemblySearch.Move(1, 0, 1, 0, score, 1),
                new AssemblySearch.Move(3, 0, 1, 1, score, 1),
                new AssemblySearch.Move(2, 1, 0, 0, score, 1),
                new AssemblySearch.Move(3, 1, 0, 3, score, 1)), search.moves());
        assertEquals(search.moves(), copy.moves());
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });
        assertEquals(List.of(new ContourAssembly.Placement("a", 0, 0, 0, Double.NaN),
                new ContourAssembly.Placement("b", 0, 1, 0, score),
                new ContourAssembly.Placement("c", 1, 0, 0, score),
                new ContourAssembly.Placement("d", 1, 1, 0, score)), result.placements());
        assertEquals(result, BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        }));
    }

    @Test
    void completeRotatedEightyOnePieceSolutionMatchesOriginalAssemblySearch() throws Exception {
        var tab = new ContourEdge(ContourEdgeTest.profile(40, true));
        var hole = new ContourEdge(ContourEdgeTest.profile(45, false));
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
        var pieces = new ArrayList<ContourAssembly.Piece>();
        var expected = new ArrayList<ContourAssembly.Placement>();
        double score = 0x1.e993386335506p-6;
        for (int i = 0; i < 81; i++) {
            int row = i / 9;
            int column = i % 9;
            var edges = List.of(column == 0 ? flat : tab, row == 8 ? flat : hole,
                    column == 8 ? flat : hole, row == 0 ? flat : tab);
            int shift = (i * 3 + 1) % 4;
            pieces.add(new ContourAssembly.Piece("p" + i, List.of(edges.get(shift), edges.get((shift + 1) % 4),
                    edges.get((shift + 2) % 4), edges.get((shift + 3) % 4))));
            expected.add(new ContourAssembly.Placement("p" + i, row, column, shift, i == 0 ? Double.NaN : score));
        }
        var result = BestBuddyAssembly.solve(pieces, 9, 9, message -> {
        });
        assertEquals(expected, result.placements());
        assertTrue(result.summary().complete());
        assertEquals(81, result.summary().assembledPieces());
        assertEquals(List.of(), result.summary().unresolvedPieceIds());
    }
}
