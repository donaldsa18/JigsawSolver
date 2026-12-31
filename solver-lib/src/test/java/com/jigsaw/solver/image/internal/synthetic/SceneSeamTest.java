package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SceneSeamTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void removesExposedOutlineButKeepsInternalSeam() {
        Mat foreground = new Mat(20, 20, CvType.CV_8UC1, new Scalar(255));
        Mat seams = Mat.zeros(20, 20, CvType.CV_8UC1);
        try {
            Imgproc.rectangle(seams, new Rect(0, 0, 20, 20), new Scalar(255), 1);
            Imgproc.line(seams, new Point(10, 0), new Point(10, 19), new Scalar(255), 1);
            SyntheticScene.restrictSeamsToInterior(foreground, seams);
            assertEquals(0, seams.get(0, 5)[0]);
            assertEquals(0, seams.get(19, 5)[0]);
            assertEquals(0, seams.get(5, 0)[0]);
            assertEquals(0, seams.get(5, 19)[0]);
            assertEquals(255, seams.get(10, 10)[0]);
        } finally {
            foreground.release();
            seams.release();
        }
    }
}
