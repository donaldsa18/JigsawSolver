package com.jigsaw.solver.image.internal.geometry;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateMetadata;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PerspectiveCropperTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void transformsAllConcaveRegionVerticesAndRejectsContoursCrossingANotch() {
        Mat photo = new Mat(200, 200, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Point[] board = {new Point(50, 50), new Point(150, 50),
                new Point(150, 150), new Point(50, 150)};
        Point[] loose = {new Point(20, 20), new Point(180, 20), new Point(180, 80),
                new Point(100, 80), new Point(100, 180), new Point(20, 180)};
        MatOfPoint inside = new MatOfPoint(new Point(30, 30), new Point(60, 30),
                new Point(60, 60), new Point(30, 60));
        MatOfPoint outside = new MatOfPoint(new Point(80, 60), new Point(120, 60),
                new Point(120, 120), new Point(80, 120));
        Point[] uShape = {new Point(0, 0), new Point(180, 0), new Point(180, 180), new Point(140, 180),
                new Point(140, 60), new Point(60, 60), new Point(60, 180), new Point(0, 180)};
        MatOfPoint bridging = new MatOfPoint(new Point(40, 120), new Point(160, 120),
                new Point(160, 150), new Point(40, 150));
        try (PerspectiveCropper.RectifiedRegion region = PerspectiveCropper.rectifyRegion(photo, board, loose)) {
            assertEquals(loose.length, region.includedPolygon().length);
            assertTrue(PolygonContainment.contains(loose, inside));
            assertFalse(PolygonContainment.contains(loose, outside));
            assertFalse(PolygonContainment.contains(uShape, bridging));
            for (int i = 0; i < loose.length; i++) {
                var mapped = region.photoToWorkspace().map(loose[i].x, loose[i].y);
                assertEquals(mapped.x(), region.includedPolygon()[i].x, 0.01);
                assertEquals(mapped.y(), region.includedPolygon()[i].y, 0.01);
            }
        } finally {
            inside.release();
            outside.release();
            bridging.release();
            photo.release();
        }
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
        try (PerspectiveCropper.RectifiedRegion rectified = PerspectiveCropper.rectifyRegion(photo, board,
                looseRegion)) {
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
    void includesBoardWhenLooseRegionIsSeparate() {
        Mat photo = new Mat(240, 500, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Point[] board = {new Point(300, 30), new Point(480, 30),
                new Point(480, 210), new Point(300, 210)};
        Point[] loose = {new Point(20, 40), new Point(220, 40),
                new Point(220, 200), new Point(20, 200)};
        try (PerspectiveCropper.RectifiedRegion region = PerspectiveCropper.rectifyRegion(photo, board, loose)) {
            for (Point point : region.excludedPolygon()) {
                assertTrue(point.x >= 0 && point.x < region.image().cols(), "board x " + point.x);
                assertTrue(point.y >= 0 && point.y < region.image().rows(), "board y " + point.y);
            }
            for (Point point : region.includedPolygon()) {
                assertTrue(point.x >= 0 && point.x < region.image().cols(), "loose x " + point.x);
                assertTrue(point.y >= 0 && point.y < region.image().rows(), "loose y " + point.y);
            }
            var mapping = PerspectiveCropper.boardToWorkspace(board, loose,
                    PerspectiveCropper.rectifiedWidth(board), PerspectiveCropper.rectifiedHeight(board),
                    region.image().cols(), region.image().rows());
            assertEquals(region.excludedPolygon()[0].x, mapping.x(), 0.01);
            assertEquals(region.excludedPolygon()[0].y, mapping.y(), 0.01);
            var legacy = PerspectiveCropper.legacyBoardToWorkspaceTransform(board, loose, 180, 180, 204, 165);
            assertEquals(281, legacy.map(0, 0).x(), 0.01);
            assertEquals(-7, legacy.map(0, 0).y(), 0.01);
        } finally {
            photo.release();
        }
    }

    @Test
    void distinguishesLegacyAndCurrentDownscaledWorkspaceGeometry() {
        Point[] board = {new Point(4000, 4000), new Point(8000, 4000),
                new Point(8000, 8000), new Point(4000, 8000)};
        Point[] loose = {new Point(0, 0), new Point(4000, 0),
                new Point(4000, 4000), new Point(0, 4000)};
        var current = PerspectiveCropper.boardToWorkspace(board, loose, 4000, 4000, 3200, 3200);
        var legacy = PerspectiveCropper.legacyBoardToWorkspaceTransform(board, loose, 4000, 4000, 3200, 3200);
        assertTrue(legacy.scaleAt(0, 0) > current.scale() * 1.9);
        assertTrue(legacy.map(0, 0).x() > current.x() * 1.9);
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

    @Test
    void persistsProjectivePhotoAndBoardMappingsWithValidatedSimilarityScale() {
        Mat photo = new Mat(240, 260, CvType.CV_8UC3, new Scalar(20, 30, 40));
        Point[] board = {new Point(60, 55), new Point(190, 65),
                new Point(205, 180), new Point(45, 170)};
        Point[] loose = {new Point(15, 20), new Point(225, 15),
                new Point(240, 220), new Point(10, 210)};
        try (PerspectiveCropper.RectifiedRegion region = PerspectiveCropper.rectifyRegion(photo, board, loose)) {
            int boardWidth = PerspectiveCropper.rectifiedWidth(board);
            int boardHeight = PerspectiveCropper.rectifiedHeight(board);
            CoordinateMetadata coordinates = PerspectiveCropper.coordinateMetadata(
                    photo.cols(), photo.rows(), board, boardWidth, boardHeight, region);
            var projectedBoardOrigin = coordinates.photoToBoard().map(board[0].x, board[0].y);
            var workspaceBoardOrigin = coordinates.photoToWorkspace().map(board[0].x, board[0].y);
            var boardWorkspaceOrigin = coordinates.boardToWorkspace().map(0, 0);
            assertEquals(0, projectedBoardOrigin.x(), 0.01);
            assertEquals(0, projectedBoardOrigin.y(), 0.01);
            assertEquals(region.excludedPolygon()[0].x, workspaceBoardOrigin.x(), 0.01);
            assertEquals(region.excludedPolygon()[0].y, workspaceBoardOrigin.y(), 0.01);
            assertEquals(workspaceBoardOrigin.x(), boardWorkspaceOrigin.x(), 0.01);
            assertEquals(workspaceBoardOrigin.y(), boardWorkspaceOrigin.y(), 0.01);
            var restoredBoardOrigin = coordinates.boardToWorkspace().inverse()
                    .map(workspaceBoardOrigin.x(), workspaceBoardOrigin.y());
            assertEquals(0, restoredBoardOrigin.x(), 0.01);
            assertEquals(0, restoredBoardOrigin.y(), 0.01);
            assertEquals(1, coordinates.workspaceToBoardScale() * coordinates.boardToWorkspaceScale(), 1e-9);
        } finally {
            photo.release();
        }
    }

    @Test
    void projectiveTransformsRoundTripRotatedCutoutCoordinatesAtNonIdentityScale() {
        CoordinateTransform canonicalToWorkspace = new CoordinateTransform(
                "canonical-cutout", "rectified-workspace", "pixel", 40, 20, 100, 100,
                java.util.List.of(0.0, -0.5, 50.0, 0.5, 0.0, 10.0, 0.0, 0.0, 1.0));
        var workspacePoint = canonicalToWorkspace.map(13, 7);
        assertEquals(46.5, workspacePoint.x(), 1e-9);
        assertEquals(16.5, workspacePoint.y(), 1e-9);
        assertEquals(0.5, canonicalToWorkspace.scaleAt(13, 7), 1e-9);
        var restored = canonicalToWorkspace.inverse().map(workspacePoint.x(), workspacePoint.y());
        assertEquals(13, restored.x(), 1e-9);
        assertEquals(7, restored.y(), 1e-9);
        var coordinates = new CoordinateMetadata(
                CoordinateTransform.affine("photo", "rectified-workspace",
                        100, 100, 100, 100, 1, 0, 0, 0, 1, 0),
                CoordinateTransform.affine("photo", "rectified-board",
                        100, 100, 40, 20, 0.4, 0, 0, 0, 0.2, 0),
                canonicalToWorkspace.withSpaces("rectified-board", "rectified-workspace"),
                0.5);
        assertEquals(0.5, coordinates.boardToWorkspaceScale(), 1e-9);
        assertEquals(2, coordinates.workspaceToBoardScale(), 1e-9);
    }

    @Test
    void rejectsReducingNonUniformBoardMappingToOnePixelScale() {
        var photoToWorkspace = CoordinateTransform.affine(
                "photo", "rectified-workspace", 100, 100, 50, 75, 0.5, 0, 0, 0, 0.75, 0);
        var photoToBoard = CoordinateTransform.affine(
                "photo", "rectified-board", 100, 100, 100, 100, 1, 0, 0, 0, 1, 0);
        var boardToWorkspace = CoordinateTransform.affine(
                "rectified-board", "rectified-workspace", 100, 100, 50, 75, 0.5, 0, 0, 0, 0.75, 0);
        assertThrows(IllegalArgumentException.class,
                () -> new CoordinateMetadata(photoToWorkspace, photoToBoard, boardToWorkspace, 0.5));
    }
}
