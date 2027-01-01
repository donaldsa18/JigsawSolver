package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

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

import nu.pattern.OpenCV;

@BenchmarkMode(Mode.SingleShotTime)
@Measurement(iterations = 5)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@State(Scope.Thread)
@Warmup(iterations = 3)
public class PieceImageExporterBenchmark {
    @Param({"256", "1024"})
    public int side;

    @Param({"baseline", "candidate"})
    public String implementation;

    private Mat crop;
    private Mat alpha;
    private Mat piece;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        crop = new Mat(side, side, CvType.CV_8UC3, new Scalar(20, 40, 60));
        alpha = new Mat(side, side, CvType.CV_8UC1, new Scalar(128));
        piece = new Mat();
        mergeCandidate();
        if (piece.channels() != 4) {
            throw new IllegalStateException("Four-channel merge fixture failed.");
        }
        piece.release();
        piece = new Mat();
        mergeBaseline();
        if (piece.channels() != 4) {
            throw new IllegalStateException("Baseline merge fixture failed.");
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        crop.release();
        alpha.release();
        piece.release();
    }

    @Benchmark
    public int merge() {
        piece = new Mat();
        if ("baseline".equals(implementation)) {
            mergeBaseline();
        } else {
            mergeCandidate();
        }
        int checksum = piece.rows() * piece.cols() * piece.channels();
        piece.release();
        piece = new Mat();
        return checksum;
    }

    private void mergeBaseline() {
        List<Mat> channels = new ArrayList<>();
        Core.split(crop, channels);
        channels.add(alpha.clone());
        try {
            Core.merge(channels, piece);
        } finally {
            channels.forEach(Mat::release);
        }
    }

    private void mergeCandidate() {
        PieceImageExporter.mergeChannels(crop, alpha, piece);
    }
}
