package com.jigsaw.solver.image.internal.synthetic;

import java.lang.reflect.Method;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneBoxAppearanceTest {
    private static final Rect BOX = new Rect(20, 20, 180, 140);
    private static final Rect PRINT = new Rect(50, 50, 100, 80);
    private static final Size SIZE = new Size(240, 200);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void paperAndPrintHaveSubtleVariationWithoutChangingBounds() throws Exception {
        Mat photo = Mat.zeros(SIZE, CvType.CV_8UC3);
        Mat repeat = Mat.zeros(SIZE, CvType.CV_8UC3);
        Mat identity = Mat.eye(3, 3, CvType.CV_64F);
        try {
            draw(photo, identity);
            draw(repeat, identity);
            assertEquals(0, Core.norm(photo, repeat, Core.NORM_INF));
            assertTrue(range(photo, new Rect(55, 55, 90, 70)) >= 3, "print should vary");
            assertTrue(range(photo, new Rect(24, 24, 170, 20)) >= 3, "paper should vary");
            assertTrue(range(photo, new Rect(55, 55, 90, 70)) < 25, "variation should be subtle");
            assertTrue(photo.get(80, 49)[0] < 150);
            assertTrue(photo.get(80, 150)[0] < 150);
            assertEquals(0, photo.get(80, 19)[0]);
            assertEquals(0, photo.get(80, 200)[0]);
        } finally {
            photo.release();
            repeat.release();
            identity.release();
        }
    }

    @Test
    void appearanceFollowsTheSavedPlaneProjection() throws Exception {
        Mat flat = Mat.zeros(SIZE, CvType.CV_8UC3);
        Mat projected = Mat.zeros(SIZE, CvType.CV_8UC3);
        Mat expected = new Mat();
        Mat identity = Mat.eye(3, 3, CvType.CV_64F);
        Mat perspective = Mat.eye(3, 3, CvType.CV_64F);
        perspective.put(0, 0, 0.9, 0.04, 8, 0.02, 0.85, 7, 0.0004, 0.0002, 1);
        try {
            draw(flat, identity);
            draw(projected, perspective);
            Imgproc.warpPerspective(flat, expected, perspective, SIZE, Imgproc.INTER_LINEAR);
            Mat actualInterior = projected.submat(new Rect(60, 60, 60, 50));
            Mat expectedInterior = expected.submat(new Rect(60, 60, 60, 50));
            try {
                assertTrue(Core.norm(actualInterior, expectedInterior, Core.NORM_INF) <= 1);
            } finally {
                actualInterior.release();
                expectedInterior.release();
            }
        } finally {
            flat.release();
            projected.release();
            expected.release();
            identity.release();
            perspective.release();
        }
    }

    private static void draw(Mat photo, Mat top) throws Exception {
        Mat artwork = new Mat(80, 100, CvType.CV_8UC3, Scalar.all(110));
        try {
            Method method = SyntheticScene.class.getDeclaredMethod("drawBox", Mat.class, Mat.class, Rect.class,
                    Rect.class, Size.class, Mat.class, Mat.class, int.class, SyntheticScene.PointLight.class,
                    int.class, SceneBrand.class);
            method.setAccessible(true);
            method.invoke(null, photo, artwork, PRINT, BOX, SIZE, top, top, 0,
                    new SyntheticScene.PointLight(100, 100, 1_000_000_000), 4,
                    SceneBrand.of(Manufacturer.RAVENSBURGER));
        } finally {
            artwork.release();
        }
    }

    private static double range(Mat photo, Rect region) {
        Mat crop = photo.submat(region);
        Mat channel = new Mat();
        try {
            Core.extractChannel(crop, channel, 0);
            Core.MinMaxLocResult limits = Core.minMaxLoc(channel);
            return limits.maxVal - limits.minVal;
        } finally {
            crop.release();
            channel.release();
        }
    }
}
