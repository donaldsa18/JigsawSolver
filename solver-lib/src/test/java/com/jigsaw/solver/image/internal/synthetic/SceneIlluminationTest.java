package com.jigsaw.solver.image.internal.synthetic;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneIlluminationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void lightingIsSeededSpatialAndSubtle() {
        Mat first = new Mat(101, 151, CvType.CV_8UC3, new Scalar(128, 128, 128));
        Mat repeat = first.clone();
        Mat other = first.clone();
        Mat original = first.clone();
        try {
            SyntheticScene.applyIllumination(first, 42);
            SyntheticScene.applyIllumination(repeat, 42);
            SyntheticScene.applyIllumination(other, 43);
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(Core.norm(first, other, Core.NORM_INF) > 0);
            assertNotEquals(first.get(0, 0)[1], first.get(100, 150)[1]);
            assertTrue(first.get(50, 75)[2] > first.get(50, 75)[0]);
            assertTrue(first.get(50, 75)[1] > 128);
            assertTrue(Core.norm(first, original, Core.NORM_INF) < 30);
        } finally {
            first.release();
            repeat.release();
            other.release();
            original.release();
        }
    }

    @Test
    void lightingKeepsChannelValuesInRange() {
        Mat image = new Mat(1, 1, CvType.CV_8UC3, new Scalar(0, 254, 255));
        try {
            SyntheticScene.applyIllumination(image, 42);
            assertEquals(0, image.get(0, 0)[0]);
            assertEquals(254, image.get(0, 0)[1]);
            assertEquals(255, image.get(0, 0)[2]);
        } finally {
            image.release();
        }
    }
}
