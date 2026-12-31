package com.jigsaw.solver.image.internal.solve.contour;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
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

/** Compares the seed's nearest-edge scans, excluding pose enumeration and assembly. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class BestBuddyNearestBenchmark {
    @Param({"64", "256"})
    public int pieces;

    private List<ContourAssembly.Piece> contours;
    private AssemblySearch search;

    @Setup(Level.Trial)
    public void fixture() {
        contours = new ArrayList<>();
        for (int piece = 0; piece < pieces; piece++) {
            List<ContourEdge> edges = new ArrayList<>();
            for (int side = 0; side < 4; side++) {
                double amplitude = 20 + (piece * 7 + side * 13) % 40;
                double x = (piece + side) % 2 == 0 ? -amplitude : amplitude;
                edges.add(new ContourEdge(List.of(new ContourEdge.Sample(0, 0),
                        new ContourEdge.Sample(0, 30), new ContourEdge.Sample(x, 40),
                        new ContourEdge.Sample(x, 60), new ContourEdge.Sample(0, 70),
                        new ContourEdge.Sample(0, 100))));
            }
            contours.add(new ContourAssembly.Piece(Integer.toString(piece), edges));
        }
    }

    @Setup(Level.Invocation)
    public void reset() throws IOException {
        search = new AssemblySearch(contours, 2, 2);
    }

    @Benchmark
    public int baseline() {
        return scan(false);
    }

    @Benchmark
    public int optimized() {
        return scan(true);
    }

    private int scan(boolean cacheNearest) {
        int edges = pieces * 4;
        double[] first = new double[edges];
        double[] second = new double[edges];
        Arrays.fill(first, Double.POSITIVE_INFINITY);
        Arrays.fill(second, Double.POSITIVE_INFINITY);
        for (int a = 0; a < edges; a++) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int b = 0; b < edges; b++) {
                if (a / 4 == b / 4) {
                    continue;
                }
                double cost = search.edgeCost(a / 4, a % 4, b / 4, b % 4);
                if (cacheNearest) {
                    nearest = Math.min(nearest, cost);
                }
                if (cost < first[a]) {
                    second[a] = first[a];
                    first[a] = cost;
                } else if (cost < second[a]) {
                    second[a] = cost;
                }
            }
            if (cacheNearest) {
                search.cacheNearestCost(a, nearest);
            }
        }
        int buddies = 0;
        for (int a = 0; a < edges; a++) {
            for (int b = a + 1; b < edges; b++) {
                if (a / 4 == b / 4) {
                    continue;
                }
                double cost = search.edgeCost(a / 4, a % 4, b / 4, b % 4);
                if (Double.isFinite(cost) && cost <= first[a] + 1e-12 && cost <= first[b] + 1e-12
                        && search.bestBuddies(a / 4, a % 4, b / 4, b % 4)) {
                    buddies++;
                }
            }
        }
        return buddies;
    }
}
