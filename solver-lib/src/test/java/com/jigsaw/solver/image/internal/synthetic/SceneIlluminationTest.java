package com.jigsaw.solver.image.internal.synthetic;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneIlluminationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void shadowsDivergeFromLightAndDependOnHeightAndPosition() {
        var light = new SyntheticScene.PointLight(40, 60, 200);
        Point near = light.shadow(100, 100, 2.5);
        Point far = light.shadow(160, 140, 2.5);
        Point box = light.shadow(100, 100, 30);
        assertTrue(near.x > 100 && near.y > 100);
        assertTrue(far.x - 160 > near.x - 100);
        assertTrue(far.y - 140 > near.y - 100);
        assertTrue(box.x - 100 > near.x - 100);
        assertTrue(box.y - 100 > near.y - 100);
        assertEquals((100 - light.x()) / (100 - light.y()),
                (box.x - light.x()) / (box.y - light.y()), 1e-12);
        assertEquals(100, light.shadow(100, 100, 0).x, 1e-12);
    }

    @Test
    void sharedPieceShadowIsSubtleAndFallsAwayFromLight() {
        var light = new SyntheticScene.PointLight(0, 50, 100);
        Mat scene = new Mat(100, 200, CvType.CV_8UC3, new Scalar(150, 150, 150));
        Mat silhouettes = Mat.zeros(scene.size(), CvType.CV_8UC1);
        try {
            Imgproc.rectangle(silhouettes, new Rect(50, 40, 20, 20), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(silhouettes, new Rect(140, 40, 20, 20), new Scalar(255), Imgproc.FILLED);
            SyntheticScene.drawPieceShadow(scene, silhouettes, light);
            assertTrue(scene.get(50, 162)[0] < scene.get(50, 137)[0]);
            assertTrue(scene.get(50, 70)[0] < 150);
            assertTrue(scene.get(50, 150)[0] >= 100);
        } finally {
            scene.release();
            silhouettes.release();
        }
    }

    @Test
    void boxShadowConnectsItsFootprintToItsProjectedTop() {
        Mat scene = new Mat(200, 200, CvType.CV_8UC3, new Scalar(150, 150, 150));
        try {
            SyntheticScene.drawBoxShadow(scene, new Rect(80, 80, 40, 40), 30,
                    new SyntheticScene.PointLight(0, 0, 200));
            assertTrue(scene.get(110, 128)[0] < scene.get(110, 70)[0]);
            assertTrue(scene.get(110, 128)[0] < 145);
            assertEquals(150, scene.get(40, 40)[0]);
        } finally {
            scene.release();
        }
    }

    @Test
    void illuminationAndBoxFaceShadingUseSameSeededLight() {
        var light = SyntheticScene.pointLight(151, 101, 42);
        assertEquals(light, SyntheticScene.pointLight(151, 101, 42));
        assertNotEquals(light, SyntheticScene.pointLight(151, 101, 43));
        assertTrue(light.irradiance(light.x(), light.y(), 0, 0, 0, 1)
                > light.irradiance(150, 100, 0, 0, 0, 1));
        assertTrue(light.sideBrightness(100, 70, 5, -1, 0)
                > light.sideBrightness(100, 70, 5, 1, 0));
        Mat first = new Mat(101, 151, CvType.CV_8UC3, new Scalar(128, 128, 128));
        Mat repeat = first.clone();
        Mat other = first.clone();
        Mat original = first.clone();
        try {
            SyntheticScene.applyIllumination(first, light, 0, 0, 0);
            SyntheticScene.applyIllumination(repeat, light, 0, 0, 0);
            SyntheticScene.applyIllumination(other, SyntheticScene.pointLight(151, 101, 43), 0, 0, 0);
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(Core.norm(first, other, Core.NORM_INF) > 0);
            assertTrue(first.get(15, 30)[1] > first.get(100, 150)[1]);
            assertTrue(first.get(50, 75)[2] > first.get(50, 75)[0]);
            assertTrue(Core.norm(first, original, Core.NORM_INF) < 30);
        } finally {
            first.release();
            repeat.release();
            other.release();
            original.release();
        }
    }

    @Test
    void boxTopUsesItsTableCoordinatesForIllumination() {
        var light = SyntheticScene.pointLight(151, 101, 42);
        Mat full = new Mat(101, 151, CvType.CV_8UC3, new Scalar(128, 128, 128));
        Mat crop = new Mat(20, 30, CvType.CV_8UC3, new Scalar(128, 128, 128));
        Mat region = null;
        try {
            SyntheticScene.applyIllumination(full, light, 10, 0, 0);
            SyntheticScene.applyIllumination(crop, light, 10, 40, 30);
            region = full.submat(new Rect(40, 30, 30, 20));
            assertEquals(0, Core.norm(region, crop, Core.NORM_INF));
        } finally {
            full.release();
            crop.release();
            if (region != null) {
                region.release();
            }
        }
    }

    @Test
    void lightingKeepsChannelValuesInRange() {
        Mat image = new Mat(1, 1, CvType.CV_8UC3, new Scalar(0, 254, 255));
        try {
            SyntheticScene.applyIllumination(image, SyntheticScene.pointLight(151, 101, 42), 0, 0, 0);
            assertEquals(0, image.get(0, 0)[0]);
            assertEquals(254, image.get(0, 0)[1]);
            assertEquals(255, image.get(0, 0)[2]);
        } finally {
            image.release();
        }
    }
}
