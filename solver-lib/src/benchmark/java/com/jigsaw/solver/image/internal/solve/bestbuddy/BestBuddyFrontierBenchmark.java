package com.jigsaw.solver.image.internal.solve.bestbuddy;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;

import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.contour.ContourEdge;
import com.jigsaw.solver.image.internal.solve.search.AssemblySearch;

/** One cold best-buddy frontier selection on a half-anchored synthetic grid. */
@State(Scope.Thread)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class BestBuddyFrontierBenchmark {
    @Param({"16", "32"})
    public int side;

    private List<ContourAssembly.Piece> pieces;
    private AssemblySearch search;
    private Method choose;

    @Setup(Level.Trial)
    // Benchmark the private phase without widening production visibility.
    @SuppressWarnings("PMD.AvoidAccessibilityAlteration")
    public void fixture() throws ReflectiveOperationException {
        choose = BestBuddyAssembly.class.getDeclaredMethod("choose", AssemblySearch.class, List.class);
        choose.setAccessible(true);
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
        ContourEdge[][] profiles = new ContourEdge[2][16];
        for (int type = 0; type < profiles.length; type++) {
            for (int i = 0; i < profiles[type].length; i++) {
                double x = type == 0 ? -(30 + i) : 30 + i;
                profiles[type][i] = new ContourEdge(List.of(new ContourEdge.Sample(0, 0),
                        new ContourEdge.Sample(0, 30), new ContourEdge.Sample(x, 40),
                        new ContourEdge.Sample(x, 60), new ContourEdge.Sample(0, 70),
                        new ContourEdge.Sample(0, 100)));
            }
        }
        pieces = new ArrayList<>();
        for (int row = 0; row < side; row++) {
            for (int column = 0; column < side; column++) {
                int type = (row + column) % 2;
                List<ContourEdge> edges = List.of(
                        column == 0 ? flat : profiles[type][(row * 7 + column * 3) % 16],
                        row == side - 1 ? flat : profiles[type][(row * 7 + column * 3 + 1) % 16],
                        column == side - 1 ? flat : profiles[type][(row * 7 + column * 3 + 2) % 16],
                        row == 0 ? flat : profiles[type][(row * 7 + column * 3 + 3) % 16]);
                ContourAssembly.Anchor anchor = row < side / 2 ? new ContourAssembly.Anchor(row, column) : null;
                pieces.add(new ContourAssembly.Piece(row + ":" + column, edges, anchor,
                        new boolean[]{true, true, true, true}));
            }
        }
    }

    @Setup(Level.Invocation)
    public void reset() throws IOException {
        search = new AssemblySearch(pieces, side, side);
    }

    @Benchmark
    public Object select() throws ReflectiveOperationException {
        List<AssemblySearch.Move> moves = search.moves();
        if (moves.isEmpty()) {
            throw new IllegalStateException("Fixture has no frontier candidates");
        }
        return choose.invoke(null, search, moves);
    }
}
