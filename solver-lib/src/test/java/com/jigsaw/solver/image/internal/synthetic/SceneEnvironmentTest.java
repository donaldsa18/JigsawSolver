package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneEnvironmentTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void floorShadingUsesProjectedRoomCoordinatesAndIsBounded() {
        Mat floor = new Mat(100, 200, CvType.CV_8UC3, new Scalar(150, 160, 170));
        Mat repeat = floor.clone();
        Mat transform = Mat.eye(3, 3, CvType.CV_64F);
        var light = new SyntheticScene.PointLight(20, 50, 80);
        try {
            SyntheticScene.shadeFloor(floor, transform, 73, light);
            SyntheticScene.shadeFloor(repeat, transform, 73, light);
            assertEquals(0, Core.norm(floor, repeat, Core.NORM_INF));
            assertTrue(floor.get(50, 20)[1] > floor.get(50, 190)[1] + 4);
            assertTrue(floor.get(50, 190)[1] >= 136);
            assertTrue(floor.get(50, 20)[1] <= 170);
        } finally {
            floor.release();
            repeat.release();
            transform.release();
        }
    }

    @Test
    void floorShadingIsIndependentOfImageScale() {
        Mat small = new Mat(60, 80, CvType.CV_8UC3, new Scalar(150, 160, 170));
        Mat large = new Mat(120, 160, CvType.CV_8UC3, new Scalar(150, 160, 170));
        Mat unit = Mat.eye(3, 3, CvType.CV_64F);
        Mat doubled = Mat.eye(3, 3, CvType.CV_64F);
        doubled.put(0, 0, 2);
        doubled.put(1, 1, 2);
        var light = new SyntheticScene.PointLight(15, 20, 80);
        try {
            SyntheticScene.shadeFloor(small, unit, 73, light);
            SyntheticScene.shadeFloor(large, doubled, 73, light);
            assertEquals(small.get(30, 40)[1], large.get(60, 80)[1], 1);
        } finally {
            small.release();
            large.release();
            unit.release();
            doubled.release();
        }
    }

    @Test
    void beyondTheFloorHorizonUsesAmbientFill() {
        Mat floor = new Mat(1, 150, CvType.CV_8UC3, new Scalar(150, 160, 170));
        Mat transform = Mat.eye(3, 3, CvType.CV_64F);
        transform.put(2, 0, 0.01);
        try {
            SyntheticScene.shadeFloor(floor, transform, 73, new SyntheticScene.PointLight(0, 0, 80));
            assertEquals(144, floor.get(0, 100)[1]);
            assertEquals(144, floor.get(0, 140)[1]);
            assertTrue(floor.get(0, 0)[1] > 144);
        } finally {
            floor.release();
            transform.release();
        }
    }

    @Test
    void edgeFinishVariesSmoothlyAndUsesPhysicalScale() {
        double low = Double.POSITIVE_INFINITY;
        double high = Double.NEGATIVE_INFINITY;
        for (int x = 0; x <= 200; x++) {
            double finish = SyntheticScene.edgeFinish(x, 30, 1, 42);
            low = Math.min(low, finish);
            high = Math.max(high, finish);
            assertEquals(finish, SyntheticScene.edgeFinish(x * 3, 90, 3, 42), 1e-12);
            assertTrue(Math.abs(finish - SyntheticScene.edgeFinish(x + 1, 30, 1, 42)) < 0.01);
        }
        assertTrue(low >= 0.96 && high <= 1.04);
        assertTrue(high - low > 0.02);
        assertTrue(Math.abs(SyntheticScene.edgeFinish(50, 30, 1, 42)
                - SyntheticScene.edgeFinish(50, 30, 1, 43)) > 0.0001);
    }
}
