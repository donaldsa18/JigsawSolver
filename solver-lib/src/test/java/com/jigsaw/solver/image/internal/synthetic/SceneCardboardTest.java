package com.jigsaw.solver.image.internal.synthetic;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneCardboardTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rendersWarmVariedEdgesWithoutChangingSilhouetteOrUnrelatedPixels() throws Exception {
        for (int scale : new int[]{1, 3}) {
            Mat scene = new Mat(40, 100, CvType.CV_8UC3, Scalar.all(150));
            Mat repeat = scene.clone();
            Mat mask = Mat.zeros(scene.size(), CvType.CV_8UC1);
            try {
                Imgproc.rectangle(mask, new Point(10, 10), new Point(89, 29), Scalar.all(255), -1);
                drawEdges(scene, mask, scale);
                drawEdges(repeat, mask, scale);
                Set<Integer> values = new HashSet<>();
                double minWarmth = Double.POSITIVE_INFINITY;
                double maxWarmth = Double.NEGATIVE_INFINITY;
                double totalWarmth = 0;
                for (int y = 0; y < scene.rows(); y++) {
                    for (int x = 0; x < scene.cols(); x++) {
                        double[] pixel = scene.get(y, x);
                        assertArrayEquals(pixel, repeat.get(y, x));
                        assertArrayEquals(new double[]{x >= 10 && x <= 89 && y >= 10 && y <= 29 ? 255 : 0},
                                mask.get(y, x));
                        if (x >= 10 && x <= 89 && y >= 30 && y < 30 + scale) {
                            double warmth = pixel[2] - pixel[0];
                            totalWarmth += warmth;
                            minWarmth = Math.min(minWarmth, warmth);
                            maxWarmth = Math.max(maxWarmth, warmth);
                            values.add((int) pixel[1]);
                        } else {
                            assertArrayEquals(new double[]{150, 150, 150}, pixel);
                        }
                    }
                }
                assertTrue(totalWarmth > 80 * scale * 5, "cut edge should have a warm cardboard tint");
                assertTrue(values.size() >= 4, "edge should have fine material texture");
                assertTrue(maxWarmth - minWarmth >= 5, "edge opacity should vary subtly like fibers");
            } finally {
                scene.release();
                repeat.release();
                mask.release();
            }
        }
    }

    @Test
    void leavesSceneAloneForEmptyMask() throws Exception {
        Mat scene = new Mat(8, 8, CvType.CV_8UC3, Scalar.all(150));
        Mat mask = Mat.zeros(scene.size(), CvType.CV_8UC1);
        try {
            drawEdges(scene, mask, 2);
            assertArrayEquals(new double[]{150, 150, 150}, scene.get(4, 4));
        } finally {
            scene.release();
            mask.release();
        }
    }

    private static void drawEdges(Mat scene, Mat mask, int scale) throws Exception {
        Method method = SyntheticScene.class.getDeclaredMethod("drawCardboardEdges", Mat.class, Mat.class, int.class);
        method.setAccessible(true);
        method.invoke(null, scene, mask, scale);
    }
}
