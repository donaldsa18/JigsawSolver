package com.jigsaw.solver.image.internal.synthetic;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneIlluminationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void tabletopUsesSeedSelectedTexture(@TempDir Path directory) throws Exception {
        Map<String, Path> textures = new HashMap<>();
        for (long seed = 0; seed < 128; seed++) {
            var texture = SceneTextureCache.select(seed);
            if (!textures.containsKey(texture.name())) {
                Mat color = new Mat(2, 2, CvType.CV_8UC3, new Scalar(50 + textures.size() * 60, 0, 0));
                try {
                    Path path = directory.resolve(texture.name() + ".png");
                    assertTrue(Imgcodecs.imwrite(path.toString(), color));
                    textures.put(texture.name(), path);
                } finally {
                    color.release();
                }
            }
        }
        Mat first = new Mat(100, 180, CvType.CV_8UC3);
        Mat repeat = new Mat(100, 180, CvType.CV_8UC3);
        Mat other = new Mat(100, 180, CvType.CV_8UC3);
        try {
            Rect table = new Rect(0, 0, 180, 100);
            SyntheticScene.drawTable(first, table, 1, 42, texture -> textures.get(texture.name()));
            SyntheticScene.drawTable(repeat, table, 1, 42, texture -> textures.get(texture.name()));
            SyntheticScene.drawTable(other, table, 1, 43, texture -> textures.get(texture.name()));
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(Core.norm(first, other, Core.NORM_INF) > 0);

            Mat pattern = Mat.zeros(2, 2, CvType.CV_8UC3);
            try {
                Imgproc.rectangle(pattern, new Rect(1, 0, 1, 2), new Scalar(255, 255, 255), Imgproc.FILLED);
                Path path = directory.resolve("pattern.png");
                assertTrue(Imgcodecs.imwrite(path.toString(), pattern));
                SyntheticScene.drawTable(first, table, 1, 42, texture -> path);
                SyntheticScene.drawTable(other, table, 1, 43, texture -> path);
                assertEquals(0, first.get(50, 45)[0]);
                assertEquals(255, other.get(50, 45)[0]);
            } finally {
                pattern.release();
            }
        } finally {
            first.release();
            repeat.release();
            other.release();
        }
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
    void pieceContactShadowsHugBothSilhouettesAndScaleWithSurfaceBrightness() {
        var light = new SyntheticScene.PointLight(0, 50, 100);
        Mat bright = new Mat(100, 200, CvType.CV_8UC3, new Scalar(200, 200, 200));
        Mat dim = new Mat(100, 200, CvType.CV_8UC3, new Scalar(100, 100, 100));
        Mat repeat = bright.clone();
        Mat silhouettes = Mat.zeros(bright.size(), CvType.CV_8UC1);
        try {
            Imgproc.rectangle(silhouettes, new Rect(50, 40, 20, 20), new Scalar(255), Imgproc.FILLED);
            Imgproc.rectangle(silhouettes, new Rect(140, 40, 20, 20), new Scalar(255), Imgproc.FILLED);
            SyntheticScene.drawPieceShadow(bright, silhouettes, light);
            SyntheticScene.drawPieceShadow(dim, silhouettes, light);
            SyntheticScene.drawPieceShadow(repeat, silhouettes, light);
            assertTrue(bright.get(50, 49)[0] < 176);
            assertTrue(bright.get(50, 139)[0] < 176);
            assertTrue(bright.get(50, 49)[0] < bright.get(50, 46)[0]);
            assertEquals(200, bright.get(50, 35)[0]);
            assertEquals(bright.get(50, 49)[0], 2 * dim.get(50, 49)[0], 2);
            assertEquals(0, Core.norm(bright, repeat, Core.NORM_INF));
        } finally {
            bright.release();
            dim.release();
            repeat.release();
            silhouettes.release();
        }
    }

    @Test
    void boxContactShadowHugsFootprintEvenOnLightFacingSide() {
        var light = new SyntheticScene.PointLight(0, 100, 200);
        Mat bright = new Mat(200, 200, CvType.CV_8UC3, new Scalar(200, 200, 200));
        Mat dim = new Mat(200, 200, CvType.CV_8UC3, new Scalar(100, 100, 100));
        try {
            Rect box = new Rect(80, 80, 40, 40);
            SyntheticScene.drawBoxShadow(bright, box, 30, light);
            SyntheticScene.drawBoxShadow(dim, box, 30, light);
            assertTrue(bright.get(100, 79)[0] < 170);
            assertTrue(bright.get(100, 79)[0] < bright.get(100, 74)[0]);
            assertEquals(200, bright.get(100, 50)[0]);
            assertEquals(bright.get(100, 79)[0], 2 * dim.get(100, 79)[0], 2);
        } finally {
            bright.release();
            dim.release();
        }
    }

    @Test
    void illuminationAndBoxFaceShadingUseSameSeededLight() {
        var light = SyntheticScene.pointLight(151, 101, 42);
        assertEquals(light, SyntheticScene.pointLight(151, 101, 42));
        assertNotEquals(light, SyntheticScene.pointLight(151, 101, 43));
        assertTrue(light.irradiance(light.x(), light.y(), 0, 0, 0, 1) > light.irradiance(150, 100, 0, 0, 0, 1));
        assertTrue(light.sideBrightness(100, 70, 5, -1, 0) > light.sideBrightness(100, 70, 5, 1, 0));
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
    void seededAreaLightSoftensSideAndHorizontalFalloff() {
        var light = SyntheticScene.pointLight(400, 300, 42);
        assertTrue(light.sideBrightness(light.x(), light.y(), 0, 1, 0) > 0.68);
        assertTrue(light.softIrradiance(light.x(), light.y(), 0, 0, 0, 1) < light.irradiance(light.x(), light.y(), 0, 0,
                0, 1));
        Mat image = new Mat(1, 301, CvType.CV_8UC3, new Scalar(128, 128, 128));
        try {
            SyntheticScene.applyIllumination(image, light, 0, (int) light.x(), (int) light.y());
            double centre = image.get(0, 0)[1];
            double middle = image.get(0, 150)[1];
            double edge = image.get(0, 300)[1];
            assertTrue(centre > middle && middle > edge);
            assertTrue(centre - middle < middle - edge);
        } finally {
            image.release();
        }
    }

    @Test
    void cameraExposureAndWhiteBalanceAreSeededAndBounded() {
        Mat first = new Mat(1, 3, CvType.CV_8UC3, new Scalar(128, 128, 128));
        Mat repeat = first.clone();
        Mat other = first.clone();
        try {
            first.put(0, 0, new byte[]{0, 0, 0});
            repeat.put(0, 0, new byte[]{0, 0, 0});
            other.put(0, 0, new byte[]{0, 0, 0});
            first.put(0, 2, new byte[]{-1, -1, -1});
            repeat.put(0, 2, new byte[]{-1, -1, -1});
            other.put(0, 2, new byte[]{-1, -1, -1});
            SyntheticScene.applyCameraResponse(first, SyntheticScene.pointLight(400, 300, 42));
            SyntheticScene.applyCameraResponse(repeat, SyntheticScene.pointLight(400, 300, 42));
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            int minGreen = 255;
            int maxGreen = 0;
            int minBalance = 255;
            int maxBalance = -255;
            for (int seed = 0; seed < 16; seed++) {
                other.put(0, 1, new byte[]{-128, -128, -128});
                SyntheticScene.applyCameraResponse(other, SyntheticScene.pointLight(400, 300, seed));
                double[] pixel = other.get(0, 1);
                minGreen = Math.min(minGreen, (int) pixel[1]);
                maxGreen = Math.max(maxGreen, (int) pixel[1]);
                int balance = (int) (pixel[2] - pixel[0]);
                minBalance = Math.min(minBalance, balance);
                maxBalance = Math.max(maxBalance, balance);
            }
            assertTrue(maxGreen - minGreen >= 3);
            assertTrue(maxBalance - minBalance >= 3);
            assertEquals(0, first.get(0, 0)[0]);
            assertEquals(255, first.get(0, 2)[2]);
        } finally {
            first.release();
            repeat.release();
            other.release();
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
