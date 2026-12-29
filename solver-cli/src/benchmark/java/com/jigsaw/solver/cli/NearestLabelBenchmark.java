package com.jigsaw.solver.cli;

import java.util.Random;
import java.util.concurrent.TimeUnit;
import nu.pattern.OpenCV;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class NearestLabelBenchmark {
    @Param({"100", "300"})
    public int radius;

    @Param({"sparse", "dense"})
    public String density;

    private Mat labels;
    private Point seed;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        int width = radius * 2 + 1;
        labels = Mat.zeros(width, width, CvType.CV_32SC1);
        int[] values = new int[width * width];
        Random random = new Random(17);
        for (int index = 0; index < values.length; index++) {
            if (random.nextDouble() < (density.equals("dense") ? 0.5 : 0.005)) {
                values[index] = 1 + random.nextInt(20);
            }
        }
        values[radius * width + radius] = 0;
        labels.put(0, 0, values);
        seed = new Point(radius + 0.25, radius + 0.25);
        if (baseline() != optimized()) {
            throw new IllegalStateException("Nearest-label results differ");
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        labels.release();
    }

    @Benchmark
    public int baseline() {
        int centerX = (int) Math.round(seed.x);
        int centerY = (int) Math.round(seed.y);
        int bestLabel = 0;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int y = Math.max(0, centerY - radius); y <= Math.min(labels.rows() - 1, centerY + radius); y++) {
            for (int x = Math.max(0, centerX - radius); x <= Math.min(labels.cols() - 1, centerX + radius); x++) {
                int label = (int) labels.get(y, x)[0];
                double distance = Math.hypot(seed.x - x, seed.y - y);
                if (label > 0 && distance < bestDistance) {
                    bestDistance = distance;
                    bestLabel = label;
                }
            }
        }
        return bestLabel;
    }

    @Benchmark
    public int optimized() {
        return PieceBoundaryProposer.nearestLabel(labels, seed, radius);
    }
}
