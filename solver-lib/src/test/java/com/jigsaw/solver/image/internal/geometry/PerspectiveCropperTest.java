package com.jigsaw.solver.image.internal.geometry;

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
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    @Test
    void mapsBoardPixelsIntoRectifiedWorkspace() {
        Mat photo = new Mat(240, 260, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Point[] board = {new Point(60, 55), new Point(190, 65),
                new Point(205, 180), new Point(45, 170)};
        Point[] loose = {new Point(15, 20), new Point(225, 15),
                new Point(240, 220), new Point(10, 210)};
        Mat boardImage = PerspectiveCropper.rectify(photo, board);
        try (PerspectiveCropper.RectifiedRegion region = PerspectiveCropper.rectifyRegion(photo, board, loose)) {
            var mapping = PerspectiveCropper.boardToWorkspace(board, loose, boardImage.cols(), boardImage.rows(),
                    region.image().cols(), region.image().rows());
            Point[] boardPixels = {new Point(0, 0), new Point(boardImage.cols() - 1, 0),
                    new Point(boardImage.cols() - 1, boardImage.rows() - 1),
                    new Point(0, boardImage.rows() - 1)};
            for (int index = 0; index < boardPixels.length; index++) {
                assertEquals(region.excludedPolygon()[index].x,
                        mapping.x() + boardPixels[index].x * mapping.scale(), 0.01);
                assertEquals(region.excludedPolygon()[index].y,
                        mapping.y() + boardPixels[index].y * mapping.scale(), 0.01);
            }
            assertThrows(IllegalArgumentException.class, () -> PerspectiveCropper.boardToWorkspace(
                    board, loose, boardImage.cols(), boardImage.rows(), region.image().cols() + 1,
                    region.image().rows()));
        } finally {
            boardImage.release();
            photo.release();
        }
    }

    @Test
    void mapsBoardPixelsIntoDownscaledWorkspace() {
        Point[] board = {new Point(1000, 1000), new Point(5000, 1000),
                new Point(5000, 3000), new Point(1000, 3000)};
        Point[] loose = {new Point(0, 0), new Point(6000, 0),
                new Point(6000, 4000), new Point(0, 4000)};
        double scale = 3200.0 / 6003;
        var mapping = PerspectiveCropper.boardToWorkspace(
                board, loose, 4000, 2000, (int) Math.ceil(6003 * scale), (int) Math.ceil(4003 * scale));
        assertEquals(scale, mapping.scale(), 1e-9);
        assertEquals(1002 * scale, mapping.x(), 1e-9);
        assertEquals(1002 * scale, mapping.y(), 1e-9);
    }
}
