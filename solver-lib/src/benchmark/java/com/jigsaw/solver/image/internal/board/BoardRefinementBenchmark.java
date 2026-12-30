package com.jigsaw.solver.image.internal.board;

import com.jigsaw.solver.image.internal.benchmark.BenchmarkFixtures;
import com.jigsaw.solver.image.internal.board.BoardForegroundRefiner;
import com.jigsaw.solver.image.internal.reference.BoardReferenceCalibration;
import nu.pattern.OpenCV;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

import java.util.concurrent.TimeUnit;

/** The two halves of the reference-based board cutout refinement. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class BoardRefinementBenchmark {
    private Mat board;
    private Mat reference;
    private Mat foreground;
    private Mat rgba;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        reference = BenchmarkFixtures.artwork(2400, 1600);
        board = new Mat();
        reference.convertTo(board, -1, 0.85, 20);
        foreground = new Mat(board.size(), CvType.CV_8UC1, new Scalar(255));
        for (Rect gap : new Rect[] {new Rect(300, 300, 260, 220), new Rect(1400, 800, 300, 240)}) {
            Imgproc.rectangle(board, gap, new Scalar(60, 90, 140), Imgproc.FILLED);
            Imgproc.rectangle(foreground, gap, new Scalar(0), Imgproc.FILLED);
        }
        rgba = new Mat();
        Imgproc.cvtColor(board, rgba, Imgproc.COLOR_BGR2BGRA);
        Core.insertChannel(foreground, rgba, 3);
        BoardReferenceCalibration.Result check = BoardReferenceCalibration.correct(board, rgba, reference);
        if (!check.reliable()) {
            throw new IllegalStateException("Benchmark fixture was not calibrated: " + check.note());
        }
        check.correctedReference().release();
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        board.release();
        reference.release();
        foreground.release();
        rgba.release();
    }

    @Benchmark
    public boolean colorCalibration() {
        BoardReferenceCalibration.Result result = BoardReferenceCalibration.correct(board, rgba, reference);
        result.correctedReference().release();
        return result.reliable();
    }

    @Benchmark
    public int classifyForeground() {
        // The piece count the refiner assumes in production, which sets the size of its blurs and cleanups.
        Mat mask = BoardForegroundRefiner.classify(board, foreground, reference, 1000);
        try {
            return Core.countNonZero(mask);
        } finally {
            mask.release();
        }
    }
}
