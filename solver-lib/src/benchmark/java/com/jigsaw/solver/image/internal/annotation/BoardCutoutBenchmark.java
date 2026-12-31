package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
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

import com.jigsaw.solver.image.internal.benchmark.BenchmarkFixtures;
import com.jigsaw.solver.image.internal.board.BoardForegroundRefiner;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

/**
 * Writes the refinement evidence and the final board cutout. For a baseline run, put baseline classes first on the
 * classpath; baselines without {@code writeBoardCutout} encode the cutout directly, as their stage did.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class BoardCutoutBenchmark {
    @Param({"2400x1600", "7723x4900"})
    public String size;

    @Param({"true", "false"})
    public boolean refinedMask;

    private Path output;
    private Mat original;
    private Mat cutout;
    private Mat reference;
    private Mat mask;
    private Method writeCutout;

    @Setup(Level.Trial)
    public void setUp() throws IOException {
        OpenCV.loadLocally();
        String[] dimensions = size.split("x", 2);
        int width = Integer.parseInt(dimensions[0]);
        int height = Integer.parseInt(dimensions[1]);
        reference = BenchmarkFixtures.artwork(width, height);
        // Sensor-like noise keeps PNG compression from being unrealistically easy.
        Core.setRNGSeed(42);
        Mat noise = new Mat(height, width, CvType.CV_8UC3);
        Core.randu(noise, 0, 12);
        Core.add(reference, noise, reference);
        noise.release();
        original = new Mat();
        Imgproc.cvtColor(reference, original, Imgproc.COLOR_BGR2BGRA);
        cutout = original.clone();
        if (refinedMask) {
            mask = new Mat(height, width, CvType.CV_8UC1, new Scalar(255));
            Imgproc.circle(mask, new Point(width / 2.0, height / 2.0), height / 4, new Scalar(0), Imgproc.FILLED);
            Core.insertChannel(mask, cutout, 3);
        }
        output = Files.createDirectories(Path.of("target", "board-cutout-benchmark"));
        try {
            writeCutout = DatasetAnnotationImageStages.class.getDeclaredMethod(
                    "writeBoardCutout", Mat.class, boolean.class, Path.class);
        } catch (NoSuchMethodException baseline) {
            writeCutout = null;
        }
    }

    @Benchmark
    public void evidenceAndCutout() throws IOException, IllegalAccessException, InvocationTargetException {
        DatasetAnnotationImageStages.writeRefinementEvidence(original,
                new BoardForegroundRefiner.Result(mask, reference, "benchmark", Map.of()), output);
        if (writeCutout == null) {
            OpenCvImages.writeImage(output.resolve("board-region-background-removed.png"), cutout);
        } else {
            writeCutout.invoke(null, cutout, true, output);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() throws IOException {
        original.release();
        cutout.release();
        reference.release();
        if (mask != null) {
            mask.release();
        }
        try (var files = Files.list(output)) {
            for (Path file : files.toList()) {
                Files.delete(file);
            }
        }
        Files.delete(output);
    }
}
