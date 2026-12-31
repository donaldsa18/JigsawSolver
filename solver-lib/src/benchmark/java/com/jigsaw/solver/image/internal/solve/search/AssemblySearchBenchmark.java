package com.jigsaw.solver.image.internal.solve.search;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

/** Repeated edge scans from the best-buddy seed, without timing the rest of the solver. */
@State(Scope.Thread)
@BenchmarkMode(Mode.SingleShotTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class AssemblySearchBenchmark {
    @Param({"16", "900"})
    public int pieces;

    @Param({"baseline", "candidate"})
    public String implementation;

    private List<ContourAssembly.Piece> fixture;
    private AssemblySearch search;
    private Map<Long, Double> legacyDistances;

    @Setup(Level.Trial)
    public void fixture() throws IOException {
        int size = pieces == 16 ? 4 : 30;
        var profiles = new ArrayList<ContourEdge>();
        profiles.add(new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100))));
        for (int i = 0; i < 12; i++) {
            double x = 20 + i;
            profiles.add(edge(-x));
            profiles.add(edge(x));
        }
        fixture = new ArrayList<>();
        for (int i = 0; i < pieces; i++) {
            int row = i / size;
            int column = i % size;
            var edges = List.of(column == 0 ? profiles.get(0) : profiles.get(1 + (i % 12) * 2),
                    row == size - 1 ? profiles.get(0) : profiles.get(2 + (i % 12) * 2),
                    column == size - 1 ? profiles.get(0) : profiles.get(2 + (i % 12) * 2),
                    row == 0 ? profiles.get(0) : profiles.get(1 + (i % 12) * 2));
            fixture.add(new ContourAssembly.Piece("p" + i, edges));
        }
        fixture = List.copyOf(fixture);
        reset();
        long baseline = scan(true);
        reset();
        long candidate = scan(false);
        if (baseline != candidate) {
            throw new IllegalStateException("Edge scores differ: " + baseline + " vs " + candidate);
        }
        System.out.println("Equivalent ordered score checksum (" + pieces + " pieces): " + baseline);
    }

    @Setup(Level.Iteration)
    public void reset() throws IOException {
        search = new AssemblySearch(fixture, pieces == 16 ? 4 : 30, pieces == 16 ? 4 : 30);
        legacyDistances = new LinkedHashMap<>(1024, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<Long, Double> eldest) {
                return size() > 200_000;
            }
        };
    }

    @Benchmark
    public long edgeScan() {
        return scan("baseline".equals(implementation));
    }

    /** Validate the entire ordered 900-piece edge-pair matrix without running a timing trial. */
    public static void main(String[] args) throws IOException {
        var benchmark = new AssemblySearchBenchmark();
        benchmark.pieces = 900;
        benchmark.fixture();
        benchmark.reset();
        int compared = 0;
        for (int a = 0; a < benchmark.pieces * 4; a++) {
            for (int b = 0; b < benchmark.pieces * 4; b++) {
                double expected = benchmark.legacyEdgeCost(a / 4, a % 4, b / 4, b % 4);
                double actual = benchmark.search.edgeCost(a / 4, a % 4, b / 4, b % 4);
                if (Double.doubleToRawLongBits(expected) != Double.doubleToRawLongBits(actual)) {
                    throw new IllegalStateException("Edge scores differ at " + a + ", " + b);
                }
                compared++;
            }
        }
        System.out.println("Exactly equal ordered scores: " + compared);
    }

    private long scan(boolean baseline) {
        long checksum = 1;
        for (int a = 0; a < Math.min(pieces * 4, 64); a++) {
            for (int b = 0; b < pieces * 4; b++) {
                double cost = baseline
                        ? legacyEdgeCost(a / 4, a % 4, b / 4, b % 4)
                        : search.edgeCost(a / 4, a % 4, b / 4, b % 4);
                checksum = 31 * checksum + Double.doubleToLongBits(cost);
            }
        }
        return checksum;
    }

    private double legacyEdgeCost(int firstPiece, int firstSide, int secondPiece, int secondSide) {
        if (firstPiece == secondPiece || !fixture.get(firstPiece).knownEdges()[firstSide]
                || !fixture.get(secondPiece).knownEdges()[secondSide]) {
            return Double.POSITIVE_INFINITY;
        }
        int first = firstPiece * 4 + firstSide;
        int second = secondPiece * 4 + secondSide;
        long key = ((long) Math.min(first, second) << 32) | (Math.max(first, second) & 0xffffffffL);
        return legacyDistances.computeIfAbsent(key, ignored -> {
            var a = fixture.get(firstPiece).edges().get(firstSide);
            var b = fixture.get(secondPiece).edges().get(secondSide);
            if (!a.compatible(b)) {
                return Double.POSITIVE_INFINITY;
            }
            return (a.distance(b) + b.distance(a)) / 2;
        });
    }

    private static ContourEdge edge(double x) {
        return new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 30),
                new ContourEdge.Sample(x, 40), new ContourEdge.Sample(x, 60),
                new ContourEdge.Sample(0, 70), new ContourEdge.Sample(0, 100)));
    }
}
