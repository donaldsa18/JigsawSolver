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

class PuzzleSolverAssemblyTest {
    @Test
    void assemblesAnUnstartedPuzzleWithTheCorrectNeighborGraph() throws Exception {
        var result = PuzzleSolverAssembly.solve(pieces(false), 2, 2, message -> {});
        assertEquals(4, result.size());
        var byId = result.stream().collect(Collectors.toMap(PuzzleSolverAssembly.Placement::pieceId, Function.identity()));
        for (String[] pair : List.of(new String[] {"a", "b"}, new String[] {"a", "c"},
                new String[] {"b", "d"}, new String[] {"c", "d"})) {
            var first = byId.get(pair[0]);
            var second = byId.get(pair[1]);
            assertEquals(1, Math.abs(first.row() - second.row()) + Math.abs(first.column() - second.column()));
        }
    }

    @Test
    void assemblesAnUnstartedRectangularGridWithoutTransposingItsDimensions() throws Exception {
        var flat = flat();
        var pieces = List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat, edge(40, true), edge(50, true), flat)),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(50, false), edge(60, true), edge(70, true), flat)),
                new PuzzleSolverAssembly.Piece("c", List.of(edge(70, false), edge(80, true), flat, flat)),
                new PuzzleSolverAssembly.Piece("d", List.of(flat, flat, edge(90, true), edge(40, false))),
                new PuzzleSolverAssembly.Piece("e", List.of(edge(90, false), flat, edge(100, true), edge(60, false))),
                new PuzzleSolverAssembly.Piece("f", List.of(edge(100, false), flat, flat, edge(80, false))));
        var result = PuzzleSolverAssembly.solve(pieces, 2, 3, message -> {});
        assertEquals(6, result.size());
        var byId = result.stream().collect(Collectors.toMap(PuzzleSolverAssembly.Placement::pieceId, Function.identity()));
        for (var placement : result) {
            assertEquals(true, placement.row() >= 0 && placement.row() < 2);
            assertEquals(true, placement.column() >= 0 && placement.column() < 3);
        }
        for (String[] pair : List.of(new String[] {"a", "b"}, new String[] {"b", "c"}, new String[] {"a", "d"},
                new String[] {"b", "e"}, new String[] {"c", "f"}, new String[] {"d", "e"}, new String[] {"e", "f"})) {
            var first = byId.get(pair[0]);
            var second = byId.get(pair[1]);
            assertEquals(1, Math.abs(first.row() - second.row()) + Math.abs(first.column() - second.column()));
        }
    }

    @Test
    void keepsAnchorsFixedAndCorrectsLoosePieceRotation() throws Exception {
        var pieces = pieces(false);
        var first = pieces.get(0);
        pieces.set(0, new PuzzleSolverAssembly.Piece(first.id(), first.edges(),
                new PuzzleSolverAssembly.Anchor(0, 0), new boolean[] {true, true, true, true}));
        var second = pieces.get(1);
        pieces.set(1, new PuzzleSolverAssembly.Piece(second.id(), List.of(second.edges().get(3),
                second.edges().get(0), second.edges().get(1), second.edges().get(2))));
        var result = PuzzleSolverAssembly.solve(pieces, 2, 2, message -> {});
        assertEquals(3, result.size());
        assertFalse(result.stream().anyMatch(placement -> placement.pieceId().equals("a")));
        Map<String, int[]> cells = Map.of("b", new int[] {0, 1, 3},
                "c", new int[] {1, 0, 0}, "d", new int[] {1, 1, 0});
        for (var placement : result) {
            int[] expected = cells.get(placement.pieceId());
            assertEquals(expected[0], placement.row());
            assertEquals(expected[1], placement.column());
            assertEquals(expected[2], placement.rotation());
        }
    }

    @Test
    void joinsLoosePiecesToDisconnectedFixedIslands() throws Exception {
        var pieces = pieces(false);
        for (int index : new int[] {0, 3}) {
            var piece = pieces.get(index);
            pieces.set(index, new PuzzleSolverAssembly.Piece(piece.id(), piece.edges(),
                    new PuzzleSolverAssembly.Anchor(index == 0 ? 0 : 1, index == 0 ? 0 : 1),
                    new boolean[] {true, true, true, true}));
        }
        var result = PuzzleSolverAssembly.solve(pieces, 2, 2, message -> {});
        assertEquals(2, result.size());
        for (var placement : result) {
            assertEquals(placement.pieceId().equals("b") ? 0 : 1, placement.row());
            assertEquals(placement.pieceId().equals("b") ? 1 : 0, placement.column());
            assertEquals(0, placement.rotation());
        }
    }

    @Test
    void rejectedOverlappingJoinDoesNotChangeTheSubsequentAssembly() throws Exception {
        var expected = PuzzleSolverAssembly.solve(pieces(false), 2, 2, message -> {});
        var actual = PuzzleSolverAssembly.solve(pieces(true), 2, 2, message -> {});
        assertEquals(expected.stream().map(placement -> List.of(placement.pieceId(),
                        placement.row(), placement.column(), placement.rotation())).toList(),
                actual.stream().map(placement -> List.of(placement.pieceId(),
                        placement.row(), placement.column(), placement.rotation())).toList());
    }

    @Test
    void rejectsIncompleteAndIncompatiblePuzzlesRatherThanForcingMerges() {
        assertThrows(IOException.class, () -> PuzzleSolverAssembly.solve(pieces(false).subList(0, 3), 2, 2, message -> {}));
        var flat = flat();
        List<PuzzleSolverAssembly.Piece> invalid = new ArrayList<>();
        for (int index = 0; index < 4; index++) {
            invalid.add(new PuzzleSolverAssembly.Piece("piece-" + index, List.of(flat, flat, flat, flat)));
        }
        assertThrows(IOException.class, () -> PuzzleSolverAssembly.solve(invalid, 2, 2, message -> {}));
    }

    private static ArrayList<PuzzleSolverAssembly.Piece> pieces(boolean falseJoin) {
        var flat = flat();
        return new ArrayList<>(List.of(
                new PuzzleSolverAssembly.Piece("a", List.of(flat, edge(40, true), edge(50, true), flat)),
                new PuzzleSolverAssembly.Piece("b", List.of(edge(50, false), edge(60, true), flat, flat)),
                new PuzzleSolverAssembly.Piece("c", List.of(flat, flat,
                        edge(falseJoin ? 50 : 70, true), edge(40.001, false))),
                new PuzzleSolverAssembly.Piece("d", List.of(edge(70, false), flat, flat, edge(60.002, false)))));
    }

    private static ContourEdge edge(double amplitude, boolean tab) {
        return new ContourEdge(ContourEdgeTest.profile(amplitude, tab));
    }

    private static ContourEdge flat() {
        return new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
    }
}
