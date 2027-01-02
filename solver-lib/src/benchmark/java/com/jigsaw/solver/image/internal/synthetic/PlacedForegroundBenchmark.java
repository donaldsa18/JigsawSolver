package com.jigsaw.solver.image.internal.synthetic;

import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;

import nu.pattern.OpenCV;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@State(Scope.Thread)
public class PlacedForegroundBenchmark {
    @Param({"4", "81", "500"})
    public int pieces;

    @Param({"0", "50", "100"})
    public int completion;

    @Param({"baseline", "candidate"})
    public String implementation;

    private Mat labels;
    private Set<Integer> missing;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        int rows = pieces == 4 ? 2 : pieces == 81 ? 9 : 20;
        int columns = pieces / rows;
        labels = SyntheticPieceCuts.labels(rows, columns, CutStyle.JITTERED_GRID, new java.util.Random(42));
        int placed = pieces * completion / 100;
        missing = IntStream.rangeClosed(placed + 1, pieces).boxed().collect(Collectors.toSet());
        Mat baseline = baseline();
        Mat candidate = SyntheticPuzzleGenerator.placedForeground(labels, missing, pieces);
        try {
            if (Core.norm(baseline, candidate, Core.NORM_INF) != 0) {
                throw new IllegalStateException("Foreground masks differ.");
            }
        } finally {
            baseline.release();
            candidate.release();
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        labels.release();
    }

    @Benchmark
    public int foreground() {
        Mat result = "baseline".equals(implementation)
                ? baseline()
                : SyntheticPuzzleGenerator.placedForeground(labels, missing, pieces);
        try {
            return Core.countNonZero(result);
        } finally {
            result.release();
        }
    }

    private Mat baseline() {
        Mat foreground = Mat.zeros(labels.size(), CvType.CV_8UC1);
        Mat piece = new Mat();
        try {
            for (int id = 1; id <= pieces; id++) {
                if (!missing.contains(id)) {
                    Core.compare(labels, new Scalar(id), piece, Core.CMP_EQ);
                    Core.bitwise_or(foreground, piece, foreground);
                }
            }
            return foreground;
        } finally {
            piece.release();
        }
    }
}
