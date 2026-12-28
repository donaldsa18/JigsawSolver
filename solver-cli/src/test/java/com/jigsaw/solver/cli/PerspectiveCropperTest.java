package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PerspectiveCropperTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void appliesBoardHomographyToTheEntireLoosePieceRegion() {
        Mat photo = new Mat(200, 200, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Point[] board = {
                new Point(50, 50),
                new Point(150, 50),
                new Point(150, 150),
                new Point(50, 150)
        };
        Point[] looseRegion = {
                new Point(20, 20),
                new Point(180, 20),
                new Point(180, 180),
                new Point(20, 180)
        };
        try (PerspectiveCropper.RectifiedRegion rectified =
                     PerspectiveCropper.rectifyRegion(photo, board, looseRegion)) {
            assertEquals(163, rectified.image().cols());
            assertEquals(163, rectified.image().rows());
            assertEquals(32, rectified.excludedPolygon()[0].x, 0.01);
            assertEquals(32, rectified.excludedPolygon()[0].y, 0.01);

            MatOfPoint2f rectifiedBoardCorner = new MatOfPoint2f(new Point(32, 32));
            MatOfPoint2f sourceBoardCorner = new MatOfPoint2f();
            try {
                Core.perspectiveTransform(
                        rectifiedBoardCorner, sourceBoardCorner, rectified.inverseTransform());
                Point sourcePoint = sourceBoardCorner.toArray()[0];
                assertEquals(50, sourcePoint.x, 0.01);
                assertEquals(50, sourcePoint.y, 0.01);
            } finally {
                rectifiedBoardCorner.release();
                sourceBoardCorner.release();
            }
        } finally {
            photo.release();
        }
    }
}
