package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;

import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneRoomPrintTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void roomHasSeededFloorPlanksAndWallWithBaseboard() {
        Mat room = new Mat(180, 240, CvType.CV_8UC3);
        Mat repeat = new Mat(180, 240, CvType.CV_8UC3);
        Mat transform = Mat.eye(3, 3, CvType.CV_64F);
        try {
            SceneRoom.render(room, transform, 1, 42, 60, 52);
            SceneRoom.render(repeat, transform, 1, 42, 60, 52);
            assertEquals(0, Core.norm(room, repeat, Core.NORM_INF));
            assertTrue(room.get(100, 36)[1] < room.get(100, 40)[1] - 10);
            assertTrue(room.get(55, 80)[1] > room.get(40, 80)[1]);
            assertTrue(Math.abs(room.get(40, 80)[1] - room.get(100, 80)[1]) > 5);
        } finally {
            room.release();
            repeat.release();
            transform.release();
        }
    }

    @Test
    void fullBleedKeepsTheReferencePixelsUnobstructed() {
        Mat artwork = new Mat(80, 100, CvType.CV_8UC3, new Scalar(50, 90, 130));
        Mat lid = new Mat(140, 180, CvType.CV_8UC3);
        Rect image = new Rect(30, 30, 100, 80);
        try {
            SceneBoxPrint.lid(lid, artwork, image, 300, SceneBrand.of(Manufacturer.RAVENSBURGER));
            assertEquals(50, lid.get(70, 80)[0]);
            assertEquals(90, lid.get(70, 80)[1]);
            assertTrue(lid.get(8, 8)[1] < 150, "outer lid must not remain white");
            Mat actual = lid.submat(image);
            try {
                assertEquals(0, Core.norm(actual, artwork, Core.NORM_INF));
            } finally {
                actual.release();
            }
        } finally {
            artwork.release();
            lid.release();
        }
    }

    @Test
    void sidePrintReadsInTheSameDirectionForEitherCornerOrder() {
        Mat forward = Mat.zeros(80, 240, CvType.CV_8UC3);
        Mat reverse = Mat.zeros(80, 240, CvType.CV_8UC3);
        Point a = new Point(20, 20);
        Point b = new Point(220, 20);
        Point c = new Point(220, 60);
        Point d = new Point(20, 60);
        Mat artwork = new Mat(40, 60, CvType.CV_8UC3, new Scalar(50, 90, 130));
        SceneBrand brand = SceneBrand.of(Manufacturer.RAVENSBURGER);
        try {
            SceneBoxPrint.side(forward, new Point[]{a, b, c, d}, new Size(200, 40), artwork, 300, 1, brand);
            SceneBoxPrint.side(reverse, new Point[]{b, a, d, c}, new Size(200, 40), artwork, 300, 1, brand);
            assertEquals(0, Core.norm(forward, reverse, Core.NORM_INF));
        } finally {
            artwork.release();
            forward.release();
            reverse.release();
        }
    }
}
