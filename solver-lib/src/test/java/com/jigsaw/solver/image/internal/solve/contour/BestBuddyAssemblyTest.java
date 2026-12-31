package com.jigsaw.solver.image.internal.solve.contour;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BestBuddyAssemblyTest {
    @Test
    void preservesSeedTieAssignmentsRotationsAndScores() throws Exception {
        var pieces = List.of(
                new ContourAssembly.Piece("a", List.of(flat(), edge(40, true), edge(40, true), flat())),
                new ContourAssembly.Piece("b", List.of(edge(40, true), flat(), flat(), edge(41, false))),
                new ContourAssembly.Piece("c", List.of(flat(), flat(), edge(40, true), edge(41, false))),
                new ContourAssembly.Piece("d", List.of(flat(), edge(41, false), edge(41, false), flat())));
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });
        assertEquals(List.of(
                new ContourAssembly.Placement("a", 0, 0, 0, Double.NaN),
                new ContourAssembly.Placement("b", 0, 1, 1, 0.006118717113529102),
                new ContourAssembly.Placement("c", 1, 0, 0, 0.006118717113529102),
                new ContourAssembly.Placement("d", 1, 1, 2, 0.006118717113529102)), result.placements());
        assertTrue(result.summary().complete());
    }

    @Test
    void preservesSeededPartialAssignmentsRotationsAndScores() throws Exception {
        var pieces = List.of(
                new ContourAssembly.Piece("a", List.of(flat(), edge(40, true), edge(50, true), flat())),
                new ContourAssembly.Piece("b", List.of(edge(51, false), edge(60, true), flat(), flat())),
                new ContourAssembly.Piece("c", List.of(flat(), flat(), edge(70, true), edge(80, true))),
                new ContourAssembly.Piece("d", List.of(edge(90, true), flat(), flat(), edge(100, true))));
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });
        assertEquals(List.of(
                new ContourAssembly.Placement("a", 0, 0, 0, Double.NaN),
                new ContourAssembly.Placement("b", 0, 1, 0, 0.005465635497979308)), result.placements());
        assertFalse(result.summary().complete());
        assertEquals(List.of("c", "d"), result.summary().unresolvedPieceIds());
    }

    @Test
    void preservesLargeLoosePartialPuzzle() throws Exception {
        var pieces = new ArrayList<ContourAssembly.Piece>();
        var tab = edge(40, true);
        var hole = edge(40, false);
        for (int i = 0; i < 225; i++) {
            pieces.add(partial("p" + i, 0, i % 2 == 0 ? tab : hole, null));
        }
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });
        assertEquals(List.of(
                new ContourAssembly.Placement("p0", 0, 0, 1, Double.NaN),
                new ContourAssembly.Placement("p1", 1, 0, 3, 0.0)), result.placements());
        assertFalse(result.summary().complete());
        assertEquals(2, result.summary().assembledPieces());
        assertEquals(pieces.subList(2, pieces.size()).stream().map(ContourAssembly.Piece::id).toList(),
                result.summary().unresolvedPieceIds());
    }

    @Test
    void precomputedNearestPreservesBuddyDecisionsIncludingTiesAndUnknownEdges() throws Exception {
        var pieces = List.of(
                partial("a", 0, edge(40, true), null),
                partial("b", 1, edge(40, false), null),
                partial("c", 2, edge(40, false), null),
                partial("d", 3, edge(55, true), null));
        var baseline = new AssemblySearch(pieces, 2, 2);
        var optimized = new AssemblySearch(pieces, 2, 2);
        for (int a = 0; a < pieces.size() * 4; a++) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int b = 0; b < pieces.size() * 4; b++) {
                nearest = Math.min(nearest, optimized.edgeCost(a / 4, a % 4, b / 4, b % 4));
            }
            optimized.cacheNearestCost(a, nearest);
        }
        for (int a = 0; a < pieces.size() * 4; a++) {
            for (int b = 0; b < pieces.size() * 4; b++) {
                assertEquals(baseline.bestBuddies(a / 4, a % 4, b / 4, b % 4),
                        optimized.bestBuddies(a / 4, a % 4, b / 4, b % 4));
            }
        }
    }

    @Test
    void growsFromFixedIslandsAndPreservesRotations() throws Exception {
        var flat = flat();
        var pieces = List.of(
                anchored("a", List.of(flat, edge(40, true), edge(50, true), flat), 0, 0),
                new ContourAssembly.Piece("b", List.of(flat, edge(50, false), edge(60, true), flat)),
                new ContourAssembly.Piece("c", List.of(flat, flat, edge(70, true), edge(40, false))),
                anchored("d", List.of(edge(70, false), flat, flat, edge(60, false)), 1, 1));
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });
        assertTrue(result.summary().complete());
        assertEquals(List.of(
                new ContourAssembly.Placement("b", 0, 1, 3, 0.0),
                new ContourAssembly.Placement("c", 1, 0, 0, 0.0)), result.placements());
        assertEquals(2, result.placements().size());
        var placed = result.placements().stream()
                .collect(Collectors.toMap(ContourAssembly.Placement::pieceId, Function.identity()));
        assertEquals(0, placed.get("b").row());
        assertEquals(1, placed.get("b").column());
        assertEquals(3, placed.get("b").rotation());
        assertEquals(1, placed.get("c").row());
        assertEquals(0, placed.get("c").column());
        assertEquals(0, placed.get("c").rotation());
    }

    @Test
    void prefersMutualContactOverCheaperNonMutualContact() throws Exception {
        var unknown = new boolean[]{false, false, false, false};
        var pieces = List.of(
                partial("a", 2, edge(50, true), new ContourAssembly.Anchor(0, 0)),
                partial("b", 0, edge(100, true), new ContourAssembly.Anchor(1, 2)),
                partial("c", 0, edge(51, false), null),
                partial("d", 0, edge(105, false), null),
                partial("e", 0, edge(51, true), null),
                new ContourAssembly.Piece("f", List.of(flat(), flat(), flat(), flat()), null, unknown));
        var search = new AssemblySearch(pieces, 2, 3);
        assertFalse(search.bestBuddies(0, 2, 2, 0));
        assertTrue(search.bestBuddies(1, 0, 3, 0));
        assertTrue(search.edgeCost(0, 2, 2, 0) < search.edgeCost(1, 0, 3, 0));
        var result = BestBuddyAssembly.solve(pieces, 2, 3, message -> {
        });
        assertEquals("d", result.placements().get(0).pieceId());
    }

    @Test
    void fallsBackToLegalNonBuddyContact() throws Exception {
        var pieces = List.of(
                partial("a", 2, edge(50, true), new ContourAssembly.Anchor(0, 0)),
                partial("b", 0, edge(51, false), null),
                partial("c", 0, edge(51, true), null),
                partial("d", 0, edge(90, true), null));
        var search = new AssemblySearch(pieces, 2, 2);
        assertFalse(search.bestBuddies(0, 2, 1, 0));
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });
        assertEquals("b", result.placements().get(0).pieceId());
        assertEquals(0, result.placements().get(0).row());
        assertEquals(1, result.placements().get(0).column());
    }

    @Test
    void seedsDeterministicallyAndReportsAStalledPartialAssembly() throws Exception {
        var pieces = List.of(
                new ContourAssembly.Piece("a", List.of(flat(), edge(40, true), edge(50, true), flat())),
                new ContourAssembly.Piece("b", List.of(edge(50, false), edge(60, true), flat(), flat())),
                new ContourAssembly.Piece("c", List.of(flat(), flat(), edge(70, true), edge(80, true))),
                new ContourAssembly.Piece("d", List.of(edge(90, true), flat(), flat(), edge(100, true))));
        List<String> messages = new ArrayList<>();
        var result = BestBuddyAssembly.solve(pieces, 2, 2, messages::add);
        assertFalse(result.summary().complete());
        assertEquals(2, result.summary().assembledPieces());
        assertEquals(List.of("c", "d"), result.summary().unresolvedPieceIds());
        assertEquals(result.placements(), BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        }).placements());
        assertTrue(messages.stream().anyMatch(message -> message.contains("PARTIAL")));
    }

    @Test
    void recoversFromAGreedyDeadEndWithoutMovingFixedPieces() throws Exception {
        // "c" rotated matches the fixed piece's right side best, but taking it there strands the other cells.
        var pieces = List.of(
                anchored("a", List.of(flat(), edge(40, true), edge(50, true), flat()), 0, 0),
                new ContourAssembly.Piece("b", List.of(edge(52, false), edge(60, true), flat(), flat())),
                new ContourAssembly.Piece("c", List.of(flat(), flat(), edge(50, false), edge(42, false))),
                new ContourAssembly.Piece("d", List.of(edge(50, true), flat(), flat(), edge(60, false))));
        var result = BestBuddyAssembly.solve(pieces, 2, 2, message -> {
        });

        assertTrue(result.summary().complete());
        assertEquals(List.of("b:0,1,0", "c:1,0,0", "d:1,1,0"), result.placements().stream()
                .map(p -> p.pieceId() + ":" + p.row() + "," + p.column() + "," + p.rotation())
                .sorted().toList());
    }

    private static ContourAssembly.Piece anchored(String id, List<ContourEdge> edges, int row, int column) {
        return new ContourAssembly.Piece(id, edges, new ContourAssembly.Anchor(row, column),
                new boolean[]{true, true, true, true});
    }

    private static ContourAssembly.Piece partial(String id, int side, ContourEdge edge,
            ContourAssembly.Anchor anchor) {
        var edges = new ArrayList<>(List.of(flat(), flat(), flat(), flat()));
        edges.set(side, edge);
        var known = new boolean[4];
        known[side] = true;
        return new ContourAssembly.Piece(id, edges, anchor, known);
    }

    private static ContourEdge edge(double amplitude, boolean tab) {
        return new ContourEdge(ContourEdgeTest.profile(amplitude, tab));
    }

    private static ContourEdge flat() {
        return new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
    }
}
