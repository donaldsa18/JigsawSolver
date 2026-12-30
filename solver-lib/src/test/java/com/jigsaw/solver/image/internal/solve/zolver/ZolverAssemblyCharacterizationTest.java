package com.jigsaw.solver.image.internal.solve.zolver;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.assertEquals;

class ZolverAssemblyCharacterizationTest {
    @Test
    void preservesTiesPlacementsAndDistances() throws Exception {
        var flat = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.FLAT, 10, new double[] {0, 0}, null);
        var tab = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.TAB, 10, new double[] {0, -0.2, 0}, null);
        var blank = new ZolverAssembly.Edge(ZolverAssembly.EdgeType.BLANK, 10, new double[] {0, 0.2, 0}, null);
        var pieces = List.of(
                new ZolverAssembly.Piece("d", List.of(blank, flat, flat, blank)),
                new ZolverAssembly.Piece("c", List.of(blank, tab, flat, flat)),
                new ZolverAssembly.Piece("b", List.of(flat, flat, tab, blank)),
                new ZolverAssembly.Piece("a", List.of(flat, tab, tab, flat)));
        assertEquals(List.of(
                new ZolverAssembly.Placement("a", 0, 0, 0, 0, 0.0),
                new ZolverAssembly.Placement("b", 0, 1, 0, 1, 0.0),
                new ZolverAssembly.Placement("c", 1, 0, 0, 1, 0.0),
                new ZolverAssembly.Placement("d", 1, 1, 0, 2, 0.0)), ZolverAssembly.solve(pieces, 2, 2));
    }
}
