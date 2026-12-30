package com.jigsaw.solver.image.internal.detection;

import com.jigsaw.solver.image.internal.detection.GrabCutPieceSlicer;
import nu.pattern.OpenCV;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

import java.util.ArrayList;
import java.util.List;

@State(Scope.Thread)
public class FillHolesBenchmark {
    private static final Scalar ON = new Scalar(255);

    @Param({"100", "900"})
    public int holes;

    private Mat source;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        source = new Mat(1024, 1024, CvType.CV_8UC1, new Scalar(255));
        int columns = holes == 100 ? 10 : 30;
        for (int i = 0; i < holes; i++) {
            Imgproc.circle(source, new Point(20 + (i % columns) * 32, 20 + (i / columns) * 32),
                    6, new Scalar(0), Imgproc.FILLED);
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        source.release();
    }

    @Benchmark
    public void baseline() {
        Mat mask = source.clone();
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        try {
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_SIMPLE);
            for (int index = 0; index < contours.size(); index++) {
                if (hierarchy.get(0, index)[3] >= 0 && Imgproc.contourArea(contours.get(index)) < 1000) {
                    Imgproc.drawContours(mask, contours, index, ON, Imgproc.FILLED);
                }
            }
        } finally {
            hierarchy.release();
            contours.forEach(MatOfPoint::release);
            mask.release();
        }
    }

    @Benchmark
    public void optimized() {
        Mat mask = source.clone();
        try {
            GrabCutPieceSlicer.fillHoles(mask, 1000);
        } finally {
            mask.release();
        }
    }
}
