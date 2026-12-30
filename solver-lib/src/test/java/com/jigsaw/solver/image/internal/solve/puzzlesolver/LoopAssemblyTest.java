package com.jigsaw.solver.image.internal.solve.puzzlesolver;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoopAssemblyTest {
    @Test
    void looksPastTheCheapestFirstEdgeToChooseTheBetterClosedLoop() throws Exception {
        var flat = flat();
        var pieces = List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat, edge(80, false), edge(50, true), flat),
                        new PuzzleSolverAssembly.Anchor(0, 0), new boolean[] {true, true, true, true}),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(55, false), edge(40, true), flat, flat)),
                new PuzzleSolverAssembly.Piece("c", List.of(flat, flat, edge(50, false), edge(81, true))),
                new PuzzleSolverAssembly.Piece("d", List.of(edge(50, true), flat, flat, edge(40, false))));
        var search = new AssemblySearch(pieces, 2, 2);
        assertTrue(search.moves().stream().anyMatch(move -> move.piece() == 2 && move.row() == 0
                && move.column() == 1 && move.cost() < 1e-10));
        var result = LoopAssembly.solve(pieces, 2, 2, message -> {});
        assertTrue(result.summary().complete());
        var byId = result.placements().stream()
                .collect(Collectors.toMap(PuzzleSolverAssembly.Placement::pieceId, placement -> placement));
        assertEquals(0, byId.get("b").row());
        assertEquals(1, byId.get("b").column());
        assertEquals(1, byId.get("c").row());
        assertEquals(0, byId.get("c").column());
    }

    @Test
    void completesDisconnectedAnchorsAndKeepsThemFixed() throws Exception {
        var pieces = pieces();
        anchor(pieces, 0, 0, 0, new boolean[] {true, true, true, true});
        anchor(pieces, 3, 1, 1, new boolean[] {true, true, true, true});
        var search = new AssemblySearch(pieces, 2, 2);
        assertEquals(0, LoopAssembly.loopEvidence(search, 0, 0).loops());

        var result = LoopAssembly.solve(pieces, 2, 2, message -> {});
        assertTrue(result.summary().complete());
        var byId = result.placements().stream()
                .collect(Collectors.toMap(PuzzleSolverAssembly.Placement::pieceId, placement -> placement));
        assertEquals(2, byId.size());
        assertEquals(0, byId.get("b").row());
        assertEquals(1, byId.get("b").column());
        assertEquals(1, byId.get("c").row());
        assertEquals(0, byId.get("c").column());
    }

    @Test
    void evaluatesAllFourRealContactsRatherThanCountingOccupiedNeighbors() throws Exception {
        var good = pieces();
        var poorer = pieces();
        var d = poorer.get(3);
        poorer.set(3, new PuzzleSolverAssembly.Piece("d",
                List.of(edge(170, false), d.edges().get(1), d.edges().get(2), d.edges().get(3))));
        for (int index = 0; index < 4; index++) {
            anchor(good, index, index / 2, index % 2, new boolean[] {true, true, true, true});
            anchor(poorer, index, index / 2, index % 2, new boolean[] {true, true, true, true});
        }
        var strong = LoopAssembly.loopEvidence(new AssemblySearch(good, 2, 2), 1, 1);
        var weak = LoopAssembly.loopEvidence(new AssemblySearch(poorer, 2, 2), 1, 1);
        assertEquals(1, strong.loops());
        assertEquals(1, weak.loops());
        assertTrue(strong.quality() > weak.quality());

        anchor(good, 0, 0, 0, new boolean[] {true, true, false, true});
        var unknown = LoopAssembly.loopEvidence(new AssemblySearch(good, 2, 2), 1, 1);
        assertEquals(0, unknown.loops());
        assertEquals(0.0, unknown.quality());
    }

    @Test
    void fallsBackDeterministicallyWhenNoLoopOrFurtherMatchIsPossible() throws Exception {
        var flat = flat();
        var pieces = List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat, edge(40, true), edge(50, true), flat)),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(60, true), edge(70, true), flat, flat)),
                new PuzzleSolverAssembly.Piece("c", List.of(flat, flat, edge(80, true), edge(90, true))),
                new PuzzleSolverAssembly.Piece("d", List.of(edge(100, true), flat, flat, edge(110, true))));
        var first = LoopAssembly.solve(pieces, 2, 2, message -> {});
        var second = LoopAssembly.solve(pieces, 2, 2, message -> {});
        assertFalse(first.summary().complete());
        assertEquals(1, first.summary().assembledPieces());
        assertEquals(3, first.summary().unresolvedPieceIds().size());
        assertEquals(first.placements(), second.placements());
    }

    @Test
    void doesNotExtendFromAnUnobservedAnchorContact() throws Exception {
        var pieces = pieces();
        anchor(pieces, 0, 0, 0, new boolean[] {true, false, false, true});
        var result = LoopAssembly.solve(pieces, 2, 2, message -> {});
        assertFalse(result.summary().complete());
        assertEquals(1, result.summary().assembledPieces());
        assertTrue(result.placements().isEmpty());
    }

    private static ArrayList<PuzzleSolverAssembly.Piece> pieces() {
        var flat = flat();
        return new ArrayList<>(List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat, edge(40, true), edge(50, true), flat)),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(50, false), edge(60, true), flat, flat)),
                new PuzzleSolverAssembly.Piece("c", List.of(flat, flat, edge(70, true), edge(40, false))),
                new PuzzleSolverAssembly.Piece("d", List.of(edge(70, false), flat, flat, edge(60, false)))));
    }

    private static void anchor(List<PuzzleSolverAssembly.Piece> pieces, int index, int row, int column,
                               boolean[] known) {
        var piece = pieces.get(index);
        pieces.set(index, new PuzzleSolverAssembly.Piece(piece.id(), piece.edges(),
                new PuzzleSolverAssembly.Anchor(row, column), known));
    }

    private static ContourEdge edge(double amplitude, boolean tab) {
        return new ContourEdge(ContourEdgeTest.profile(amplitude, tab));
    }

    private static ContourEdge flat() {
        return new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
    }
}
