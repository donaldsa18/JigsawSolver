package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point3;
import org.opencv.core.Scalar;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneSurfaceTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void surfaceIsSeededClippedAndRespondsToLightAndCamera() {
        Mat mask = Mat.zeros(32, 32, CvType.CV_8UC1);
        Mat area = mask.submat(4, 28, 4, 28);
        area.setTo(Scalar.all(255));
        area.release();
        Mat first = new Mat(32, 32, CvType.CV_8UC3, Scalar.all(100));
        Mat repeat = first.clone();
        Mat other = first.clone();
        try {
            var light = new SyntheticScene.PointLight(16, 16, 100);
            SceneSurface.paint(first, mask, light, new Point3(16, 16, 100), 0, 0, 42, "a", 1, true, true);
            SceneSurface.paint(repeat, mask, light, new Point3(16, 16, 100), 0, 0, 42, "a", 1, true, true);
            SceneSurface.paint(other, mask, light, new Point3(400, 400, 100), 0, 0, 42, "a", 1, true, true);
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(first.get(16, 16)[0] > other.get(16, 16)[0]);
            assertEquals(100, first.get(0, 0)[0]);
            assertTrue(Core.norm(first, other, Core.NORM_INF) > 0);
        } finally {
            mask.release();
            first.release();
            repeat.release();
            other.release();
        }
    }

    @Test
    void seamsDarkenGrooveAndHighlightOnlyInterior() {
        Mat image = new Mat(20, 20, CvType.CV_8UC3, Scalar.all(120));
        Mat foreground = new Mat(20, 20, CvType.CV_8UC1, Scalar.all(255));
        Mat seams = Mat.zeros(20, 20, CvType.CV_8UC1);
        Mat line = seams.col(10);
        line.setTo(Scalar.all(255));
        line.release();
        try {
            SceneSurface.seams(image, foreground, seams, 1, new SyntheticScene.PointLight(0, 10, 100));
            assertTrue(image.get(10, 10)[0] < 120);
            assertTrue(image.get(10, 9)[0] > 120 || image.get(10, 11)[0] > 120);
            assertEquals(120, image.get(0, 10)[0]);
        } finally {
            image.release();
            foreground.release();
            seams.release();
        }
    }

    @Test
    void distinctPiecesAndSeedsHaveDistinctGlossAndPrint() {
        Mat mask = new Mat(24, 24, CvType.CV_8UC1, Scalar.all(255));
        Mat first = new Mat(24, 24, CvType.CV_8UC3, Scalar.all(100));
        Mat piece = first.clone();
        Mat seed = first.clone();
        try {
            var light = new SyntheticScene.PointLight(0, 0, 100);
            var eye = new Point3(40, 40, 100);
            for (boolean gloss : new boolean[]{true, false}) {
                first.setTo(Scalar.all(100));
                piece.setTo(Scalar.all(100));
                seed.setTo(Scalar.all(100));
                SceneSurface.paint(first, mask, light, eye, 0, 0, 42, "a", 1, gloss, !gloss);
                SceneSurface.paint(piece, mask, light, eye, 0, 0, 42, "b", 1, gloss, !gloss);
                SceneSurface.paint(seed, mask, light, eye, 0, 0, 43, "a", 1, gloss, !gloss);
                assertTrue(Core.norm(first, piece, Core.NORM_INF) > 0);
                assertTrue(Core.norm(first, seed, Core.NORM_INF) > 0);
            }
        } finally {
            mask.release();
            first.release();
            piece.release();
            seed.release();
        }
    }

    @Test
    void glossyHighlightsFollowTheSoftAreaLightFootprint() {
        Mat mask = Mat.zeros(128, 128, CvType.CV_8UC1);
        Mat face = mask.submat(8, 120, 8, 120);
        face.setTo(Scalar.all(255));
        face.release();
        Mat pointLit = new Mat(128, 128, CvType.CV_8UC3, Scalar.all(100));
        Mat areaLit = pointLit.clone();
        Mat repeated = pointLit.clone();
        try {
            var point = new SyntheticScene.PointLight(64, 64, 60, 0, 1, 0);
            var area = new SyntheticScene.PointLight(64, 64, 60, 30, 1, 0);
            var eye = new Point3(64, 64, 60);
            SceneSurface.paint(pointLit, mask, point, eye, 0, 0, 42, "a", 1, true, false);
            SceneSurface.paint(areaLit, mask, area, eye, 0, 0, 42, "a", 1, true, false);
            SceneSurface.paint(repeated, mask, area, eye, 0, 0, 42, "a", 1, true, false);

            int pointPeak = maxHighlight(pointLit);
            int areaPeak = maxHighlight(areaLit);
            int pointCoverage = countHighlights(pointLit, pointPeak / 2);
            int areaCoverage = countHighlights(areaLit, areaPeak / 2);
            assertTrue(areaPeak < pointPeak,
                    () -> "a broad source should distribute specular energy: area peak " + areaPeak
                            + " should be below point peak " + pointPeak);
            assertTrue(areaCoverage > pointCoverage,
                    () -> "area-light highlight coverage " + areaCoverage
                            + " should exceed point-light coverage " + pointCoverage);
            assertEquals(0, Core.norm(areaLit, repeated, Core.NORM_INF));
            assertEquals(100, areaLit.get(0, 0)[0]);
        } finally {
            mask.release();
            pointLit.release();
            areaLit.release();
            repeated.release();
        }
    }

    private static int maxHighlight(Mat image) {
        int maximum = 0;
        for (int y = 0; y < image.rows(); y++) {
            for (int x = 0; x < image.cols(); x++) {
                maximum = Math.max(maximum, (int) image.get(y, x)[0] - 100);
            }
        }
        return maximum;
    }

    private static int countHighlights(Mat image, int threshold) {
        int count = 0;
        for (int y = 0; y < image.rows(); y++) {
            for (int x = 0; x < image.cols(); x++) {
                if (image.get(y, x)[0] - 100 >= threshold) {
                    count++;
                }
            }
        }
        return count;
    }
}
