package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneReferenceSheetTest {
    private static final SceneBrand BRAND = SceneBrand.of(Manufacturer.RAVENSBURGER);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void referenceArtworkIsExactAndThePaperStaysInsideItsBounds() {
        Mat photo = Mat.zeros(160, 220, CvType.CV_8UC3);
        Mat artwork = new Mat(40, 60, CvType.CV_8UC3, new Scalar(35, 90, 145));
        Mat expected = new Mat(70, 100, CvType.CV_8UC3, new Scalar(35, 90, 145));
        Mat transform = Mat.eye(3, 3, CvType.CV_64F);
        Rect sheet = new Rect(30, 30, 150, 100);
        Rect image = new Rect(55, 45, 100, 70);
        try {
            SceneReferenceSheet.draw(photo, artwork, image, sheet, photo.size(), transform,
                    new SyntheticScene.PointLight(100, 50, 1_000_000), 42, 500, BRAND);
            Mat printed = photo.submat(image);
            try {
                assertTrue(Core.norm(printed, expected, Core.NORM_INF) < 100);
            } finally {
                printed.release();
            }
            double[] paper = photo.get(40, 40);
            assertTrue(paper[0] > 180 && paper[1] > 180 && paper[2] > 180);
            assertEquals(0, photo.get(0, 0)[0]);
        } finally {
            photo.release();
            artwork.release();
            expected.release();
            transform.release();
        }
    }

    @Test
    void sheetRenderingIsRepeatableForTheSameSeed() {
        Mat first = Mat.zeros(160, 220, CvType.CV_8UC3);
        Mat second = Mat.zeros(160, 220, CvType.CV_8UC3);
        Mat artwork = new Mat(40, 60, CvType.CV_8UC3, new Scalar(35, 90, 145));
        Mat transform = Mat.eye(3, 3, CvType.CV_64F);
        try {
            Rect sheet = new Rect(30, 30, 150, 100);
            Rect image = new Rect(55, 45, 100, 70);
            SyntheticScene.PointLight light = new SyntheticScene.PointLight(100, 50, 1_000_000);
            SceneReferenceSheet.draw(first, artwork, image, sheet, first.size(), transform, light, 42, 500, BRAND);
            SceneReferenceSheet.draw(second, artwork, image, sheet, second.size(), transform, light, 42, 500, BRAND);
            assertEquals(0, Core.norm(first, second, Core.NORM_INF));
        } finally {
            first.release();
            second.release();
            artwork.release();
            transform.release();
        }
    }

    @Test
    void printedImageFollowsTheSavedTableProjection() {
        Mat flat = Mat.zeros(160, 220, CvType.CV_8UC3);
        Mat projected = Mat.zeros(160, 220, CvType.CV_8UC3);
        Mat expected = new Mat();
        Mat artwork = new Mat(40, 60, CvType.CV_8UC3, new Scalar(35, 90, 145));
        Mat identity = Mat.eye(3, 3, CvType.CV_64F);
        Mat perspective = Mat.eye(3, 3, CvType.CV_64F);
        perspective.put(0, 0, 0.9, 0.04, 8, 0.02, 0.85, 7, 0.0004, 0.0002, 1);
        try {
            Rect sheet = new Rect(30, 30, 150, 100);
            Rect image = new Rect(55, 45, 100, 70);
            SyntheticScene.PointLight light = new SyntheticScene.PointLight(100, 50, 1_000_000);
            SceneReferenceSheet.draw(flat, artwork, image, sheet, flat.size(), identity, light, 42, 500, BRAND);
            SceneReferenceSheet.draw(projected, artwork, image, sheet, projected.size(), perspective, light, 42, 500,
                    BRAND);
            Imgproc.warpPerspective(flat, expected, perspective, flat.size(), Imgproc.INTER_LINEAR);
            Mat actualInterior = projected.submat(new Rect(70, 60, 60, 40));
            Mat expectedInterior = expected.submat(new Rect(70, 60, 60, 40));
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
            artwork.release();
            identity.release();
            perspective.release();
        }
    }

}
