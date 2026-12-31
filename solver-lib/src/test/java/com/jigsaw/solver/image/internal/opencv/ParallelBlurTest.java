package com.jigsaw.solver.image.internal.opencv;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ParallelBlurTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void matchesWholeImageBlurBitForBitAlsoInPlace() {
        Mat source = new Mat(401, 317, CvType.CV_32FC3);
        Core.randu(source, 0, 100);
        Mat expected = new Mat();
        Imgproc.GaussianBlur(source, expected, new Size(), 23.7);

        ParallelBlur.gaussian(source, source, 23.7);

        assertEquals(0, Core.norm(expected, source, Core.NORM_INF));
    }
}
