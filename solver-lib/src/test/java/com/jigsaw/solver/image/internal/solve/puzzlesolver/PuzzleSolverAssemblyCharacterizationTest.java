package com.jigsaw.solver.image.internal.solve.puzzlesolver;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdge;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdgeTest;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PuzzleSolverAssemblyCharacterizationTest {
    private static ContourEdge edge(double amplitude, boolean tab) {
        return new ContourEdge(ContourEdgeTest.profile(amplitude, tab));
    }

    @Test
    void preservesPlacementsCostsAndProgress() throws Exception {
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
        var pieces = List.of(
                new ContourAssembly.Piece("a", List.of(flat, edge(40, true), edge(50, true), flat)),
                new ContourAssembly.Piece("b", List.of(edge(50, false), edge(60, true), flat, flat)),
                new ContourAssembly.Piece("c", List.of(flat, flat, edge(70, true), edge(40.001, false))),
                new ContourAssembly.Piece("d", List.of(edge(70, false), flat, flat, edge(60.002, false))));
        List<String> progress = new ArrayList<>();
        var result = PuzzleSolverAssembly.solve(pieces, 2, 2, progress::add);
        assertEquals(List.of(
                new ContourAssembly.Placement("a", 1, 0, 1, 0.0),
                new ContourAssembly.Placement("b", 0, 0, 1, 0.0),
                new ContourAssembly.Placement("c", 1, 1, 1, 0.0),
                new ContourAssembly.Placement("d", 0, 1, 1, 0.0)), result.placements());
        assertEquals(new com.jigsaw.solver.core.AssemblySummary(true, 1, 4, 4, List.of()), result.summary());
        assertEquals(List.of("PuzzleSolver edge costs: 0/14 pairs.",
                "PuzzleSolver edge costs: 14/14 pairs (100.0%).",
                "PuzzleSolver assembly: 1 clusters remaining."), progress);
    }
}
