package com.jigsaw.solver.image.internal.solve.puzzlesolver;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeneticAssemblyTest {
    @Test
    void reproduciblyAssemblesMatchingContourNeighbors() throws Exception {
        var first = GeneticAssembly.solve(pieces(), 2, 2, message -> {});
        var second = GeneticAssembly.solve(pieces(), 2, 2, message -> {});
        assertEquals(first, second);
        assertTrue(first.summary().complete());
        assertEquals(4, first.placements().size());
        var byId = first.placements().stream()
                .collect(Collectors.toMap(PuzzleSolverAssembly.Placement::pieceId, Function.identity()));
        for (String[] pair : List.of(new String[] {"a", "b"}, new String[] {"a", "c"},
                new String[] {"b", "d"}, new String[] {"c", "d"})) {
            var a = byId.get(pair[0]);
            var b = byId.get(pair[1]);
            assertEquals(1, Math.abs(a.row() - b.row()) + Math.abs(a.column() - b.column()));
        }
    }

    @Test
    void retainsDisconnectedAnchorsAndCorrectsRotatedLoosePiece() throws Exception {
        var pieces = pieces();
        for (int index : new int[] {0, 3}) {
            var piece = pieces.get(index);
            pieces.set(index, new PuzzleSolverAssembly.Piece(piece.id(), piece.edges(),
                    new PuzzleSolverAssembly.Anchor(index == 0 ? 0 : 1, index == 0 ? 0 : 1),
                    new boolean[] {true, true, true, true}));
        }
        var b = pieces.get(1);
        pieces.set(1, new PuzzleSolverAssembly.Piece(b.id(), List.of(b.edges().get(3),
                b.edges().get(0), b.edges().get(1), b.edges().get(2))));
        var result = GeneticAssembly.solve(pieces, 2, 2, message -> {});
        assertTrue(result.summary().complete());
        assertEquals(2, result.placements().size());
        var byId = result.placements().stream()
                .collect(Collectors.toMap(PuzzleSolverAssembly.Placement::pieceId, Function.identity()));
        assertEquals(Map.of("b", List.of(0, 1, 3), "c", List.of(1, 0, 0)),
                byId.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, entry ->
                        List.of(entry.getValue().row(), entry.getValue().column(), entry.getValue().rotation()))));
    }

    @Test
    void returnsPartialInsteadOfForcingIncompatibleContacts() throws Exception {
        var pieces = pieces();
        var a = pieces.get(0);
        pieces.set(0, new PuzzleSolverAssembly.Piece(a.id(), a.edges(),
                new PuzzleSolverAssembly.Anchor(0, 0), new boolean[] {true, true, true, true}));
        pieces.set(1, new PuzzleSolverAssembly.Piece("b", List.of(edge(60, true), edge(70, true), flat(), flat())));
        pieces.set(2, new PuzzleSolverAssembly.Piece("c", List.of(flat(), flat(), edge(80, true), edge(90, true))));
        pieces.set(3, new PuzzleSolverAssembly.Piece("d", List.of(edge(100, true), flat(), flat(), edge(110, true))));
        List<String> progress = new ArrayList<>();
        var result = GeneticAssembly.solve(pieces, 2, 2, progress::add);
        assertFalse(result.summary().complete());
        assertEquals(1, result.summary().assembledPieces());
        assertEquals(List.of("b", "c", "d"), result.summary().unresolvedPieceIds());
        assertTrue(result.placements().isEmpty());
        assertTrue(progress.stream().anyMatch(message -> message.startsWith("PARTIAL Genetic assembly:")));
    }

    @Test
    void reportsAnUnanchoredSeedThatCannotBeExtended() throws Exception {
        var pieces = List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat(), edge(40, true), edge(50, true), flat())),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(60, true), edge(70, true), flat(), flat())),
                new PuzzleSolverAssembly.Piece("c", List.of(flat(), flat(), edge(80, true), edge(90, true))),
                new PuzzleSolverAssembly.Piece("d", List.of(edge(100, true), flat(), flat(), edge(110, true))));
        List<String> progress = new ArrayList<>();
        var result = GeneticAssembly.solve(pieces, 2, 2, progress::add);
        assertFalse(result.summary().complete());
        assertEquals(1, result.summary().assembledPieces());
        assertEquals(3, result.summary().unresolvedPieceIds().size());
        assertEquals(1, result.placements().size());
        assertTrue(progress.stream().anyMatch(message -> message.startsWith("PARTIAL Genetic assembly:")));
    }

    @Test
    void reportsWhenNoSeedFitsTheGrid() {
        var pieces = List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat(), flat(), flat(), flat())),
                new PuzzleSolverAssembly.Piece("b", List.of(flat(), flat(), flat(), flat())),
                new PuzzleSolverAssembly.Piece("c", List.of(flat(), flat(), flat(), flat())),
                new PuzzleSolverAssembly.Piece("d", List.of(flat(), flat(), flat(), flat())));
        assertThrows(IOException.class, () -> GeneticAssembly.solve(pieces, 2, 2, message -> {}));
    }

    private static ArrayList<PuzzleSolverAssembly.Piece> pieces() {
        return new ArrayList<>(List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat(), edge(40, true), edge(50, true), flat())),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(50, false), edge(60, true), flat(), flat())),
                new PuzzleSolverAssembly.Piece("c", List.of(flat(), flat(), edge(70, true), edge(40, false))),
                new PuzzleSolverAssembly.Piece("d", List.of(edge(70, false), flat(), flat(), edge(60, false)))));
    }

    private static ContourEdge edge(double amplitude, boolean tab) {
        return new ContourEdge(ContourEdgeTest.profile(amplitude, tab));
    }

    private static ContourEdge flat() {
        return new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
    }
}
