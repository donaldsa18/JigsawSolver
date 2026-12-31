package com.jigsaw.solver.image.internal.synthetic;

import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneTableMicrodetailTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void seededDetailIsSubtleDirectionalAndIndependentOfTextureSelection(@TempDir Path directory) throws Exception {
        Path texture = flatTexture(directory);
        long seed = 42;
        long otherSeed = seed + 1;
        while (!SceneTextureCache.select(seed).equals(SceneTextureCache.select(otherSeed))) {
            otherSeed++;
        }
        Mat first = new Mat(240, 320, CvType.CV_8UC3);
        Mat repeat = new Mat(240, 320, CvType.CV_8UC3);
        Mat other = new Mat(240, 320, CvType.CV_8UC3);
        try {
            Rect table = new Rect(0, 0, 320, 240);
            SyntheticScene.drawTable(first, table, 4, seed, ignored -> texture);
            SyntheticScene.drawTable(repeat, table, 4, seed, ignored -> texture);
            SyntheticScene.drawTable(other, table, 4, otherSeed, ignored -> texture);
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(Core.norm(first, other, Core.NORM_INF) > 0);
            double across = 0;
            double along = 0;
            for (int y = 1; y < first.rows(); y++) {
                for (int x = 1; x < first.cols(); x++) {
                    double value = first.get(y, x)[0];
                    assertTrue(Math.abs(value - 128) <= 24);
                    along += Math.abs(value - first.get(y, x - 1)[0]);
                    across += Math.abs(value - first.get(y - 1, x)[0]);
                }
            }
            assertTrue(across > along, "grain and highlights should vary primarily across their direction");
        } finally {
            first.release();
            repeat.release();
            other.release();
        }
    }

    @Test
    void detailTracksPhysicalCoordinatesAcrossResolutions(@TempDir Path directory) throws Exception {
        Path texture = flatTexture(directory);
        Mat low = new Mat(120, 160, CvType.CV_8UC3);
        Mat high = new Mat(240, 320, CvType.CV_8UC3);
        try {
            SyntheticScene.drawTable(low, new Rect(0, 0, 160, 120), 2, 42, ignored -> texture);
            SyntheticScene.drawTable(high, new Rect(0, 0, 320, 240), 4, 42, ignored -> texture);
            int changed = 0;
            for (int y = 0; y < low.rows(); y += 3) {
                for (int x = 0; x < low.cols(); x += 3) {
                    double value = low.get(y, x)[0];
                    assertEquals(value, high.get(y * 2, x * 2)[0]);
                    if (value != 128) {
                        changed++;
                    }
                }
            }
            assertTrue(changed > 100, "microdetail must be visible at both physical scales");
        } finally {
            low.release();
            high.release();
        }
    }

    private static Path flatTexture(Path directory) {
        Path path = directory.resolve("flat.png");
        Mat flat = new Mat(2, 2, CvType.CV_8UC3, new Scalar(128, 128, 128));
        try {
            assertTrue(Imgcodecs.imwrite(path.toString(), flat));
        } finally {
            flat.release();
        }
        return path;
    }
}
