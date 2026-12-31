package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneCameraPipelineTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void seededCameraEffectsAreSubtleAndRepeatableWithoutChangingDimensions() throws Exception {
        Mat original = new Mat(96, 128, CvType.CV_8UC3, Scalar.all(128));
        Mat first = original.clone();
        Mat repeat = original.clone();
        Mat other = original.clone();
        Mat center = null;
        Mat corner = null;
        try {
            SyntheticScene.applyCameraPipeline(first, 42L);
            SyntheticScene.applyCameraPipeline(repeat, 42L);
            SyntheticScene.applyCameraPipeline(other, 43L);
            assertEquals(96, first.rows());
            assertEquals(128, first.cols());
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(Core.norm(first, other, Core.NORM_INF) > 0);
            assertTrue(Core.norm(first, original, Core.NORM_INF) <= 25);
            center = first.submat(new Rect(54, 38, 20, 20));
            corner = first.submat(new Rect(0, 0, 20, 20));
            assertTrue(Core.mean(center).val[0] > Core.mean(corner).val[0] + 4);
        } finally {
            original.release();
            first.release();
            repeat.release();
            other.release();
            if (center != null) {
                center.release();
            }
            if (corner != null) {
                corner.release();
            }
        }
    }

    @Test
    void cameraPipelineHandlesSinglePixelAndClipsExtremes() throws Exception {
        Mat image = new Mat(1, 1, CvType.CV_8UC3, new Scalar(0, 0, 0));
        try {
            SyntheticScene.applyCameraPipeline(image, 42);
            assertEquals(1, image.rows());
            assertEquals(1, image.cols());
            assertTrue(Core.norm(image, Core.NORM_INF) <= 5);
            image.setTo(Scalar.all(255));
            SyntheticScene.applyCameraPipeline(image, 42);
            assertTrue(Core.mean(image).val[0] >= 250);
        } finally {
            image.release();
        }
    }

    @Test
    void jpegCompressionSoftensFineColorDetail() throws Exception {
        Mat image = new Mat(32, 32, CvType.CV_8UC3);
        try {
            for (int x = 0; x < image.cols(); x++) {
                Mat column = image.col(x);
                try {
                    column.setTo(x % 2 == 0 ? new Scalar(255, 0, 0) : new Scalar(0, 0, 255));
                } finally {
                    column.release();
                }
            }
            SyntheticScene.applyCameraPipeline(image, 42);
            assertTrue(image.get(16, 16)[0] < 200);
            assertTrue(image.get(16, 16)[2] > 40);
        } finally {
            image.release();
        }
    }
}
