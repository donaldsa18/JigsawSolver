package com.jigsaw.solver.image.internal.annotation;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.annotation.BoardShadowAnnotationAdapter.OutputSpace;
import com.jigsaw.solver.image.internal.annotation.BoardShadowAnnotationAdapter.Status;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardShadowAnnotationAdapterTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void mapsDetectionsToBothSpacesAndPreservesBorrowedImages() {
        Mat photo = boardPhoto(320, 260, 60);
        Mat original = photo.clone();
        Point[] corners = boardCorners(60);
        try (var workspace = PerspectiveCropper.rectifyRegion(photo, corners, imageCorners(photo));
                var photoResult = new BoardShadowAnnotationAdapter().detect(photo, corners, workspace,
                        new PieceSizeEstimate(60, 60), OutputSpace.PHOTO);
                var workspaceResult = new BoardShadowAnnotationAdapter().detect(photo, corners, workspace,
                        new PieceSizeEstimate(60, 60), OutputSpace.WORKSPACE)) {
            assertEquals(Status.READY, photoResult.status());
            assertEquals(1, photoResult.contours().size());
            assertEquals(1, workspaceResult.contours().size());
            Point[] photoPoints = photoResult.contours().get(0).toArray();
            Point[] workspacePoints = workspaceResult.contours().get(0).toArray();
            assertEquals(photoPoints.length, workspacePoints.length);
            for (int i = 0; i < photoPoints.length; i++) {
                var mapped = workspace.photoToWorkspace().map(photoPoints[i].x, photoPoints[i].y);
                assertEquals(mapped.x(), workspacePoints[i].x, 1.1);
                assertEquals(mapped.y(), workspacePoints[i].y, 1.1);
            }
            Rect bounds = Imgproc.boundingRect(photoResult.contours().get(0));
            assertTrue(bounds.x >= 115 && bounds.x <= 125);
            assertTrue(bounds.y >= 85 && bounds.y <= 95);
            assertEquals(0, Core.norm(photo, original, Core.NORM_INF));
            assertFalse(workspace.image().empty());

            MatOfPoint owned = workspaceResult.contours().get(0);
            workspaceResult.close();
            assertTrue(owned.empty());
            assertThrows(IllegalStateException.class, workspaceResult::contours);
            assertFalse(workspace.image().empty());
            assertFalse(photo.empty());

            List<MatOfPoint> transferred = photoResult.takeContours();
            try {
                photoResult.close();
                assertFalse(transferred.get(0).empty());
            } finally {
                transferred.forEach(MatOfPoint::release);
            }
        } finally {
            original.release();
            photo.release();
        }
    }

    @Test
    void mapsPerspectiveBoardOutlineBackToPhoto() {
        Mat board = new Mat(180, 200, CvType.CV_8UC3, Scalar.all(150));
        Mat photo = new Mat();
        Point[] corners = {
                new Point(55, 40), new Point(255, 45),
                new Point(250, 225), new Point(60, 220)
        };
        MatOfPoint2f source = new MatOfPoint2f(
                new Point(0, 0), new Point(199, 0), new Point(199, 179), new Point(0, 179));
        MatOfPoint2f destination = new MatOfPoint2f(corners);
        Mat transform = Imgproc.getPerspectiveTransform(source, destination);
        try {
            Imgproc.rectangle(board, new Rect(67, 57, 60, 60), Scalar.all(45), Imgproc.FILLED);
            Imgproc.rectangle(board, new Rect(60, 50, 60, 60), Scalar.all(220), Imgproc.FILLED);
            Imgproc.warpPerspective(board, photo, transform, new Size(320, 260));
            try (var workspace = PerspectiveCropper.rectifyRegion(photo, corners, imageCorners(photo));
                    var result = new BoardShadowAnnotationAdapter().detect(photo, corners, workspace,
                            new PieceSizeEstimate(60, 60), OutputSpace.PHOTO)) {
                assertEquals(1, result.contours().size());
                Rect bounds = Imgproc.boundingRect(result.contours().get(0));
                var photoToBoard = PerspectiveCropper.photoToBoard(corners, photo.cols(), photo.rows(),
                        PerspectiveCropper.rectifiedWidth(corners), PerspectiveCropper.rectifiedHeight(corners));
                var center = photoToBoard.map(bounds.x + bounds.width / 2.0, bounds.y + bounds.height / 2.0);
                assertEquals(90, center.x(), 8);
                assertEquals(80, center.y(), 8);
            }
        } finally {
            transform.release();
            destination.release();
            source.release();
            photo.release();
            board.release();
        }
    }

    @Test
    void distinguishesMissingSizeFromEmptyDetectionAndRejectsMismatchedCorners() {
        Mat photo = new Mat(260, 320, CvType.CV_8UC3, Scalar.all(150));
        Point[] corners = boardCorners(60);
        try (var workspace = PerspectiveCropper.rectifyRegion(photo, corners, imageCorners(photo))) {
            BoardShadowAnnotationAdapter adapter = new BoardShadowAnnotationAdapter();
            try (var missing = adapter.detect(photo, corners, workspace, null, OutputSpace.PHOTO);
                    var empty = adapter.detect(photo, corners, workspace, new PieceSizeEstimate(60, 60),
                            OutputSpace.PHOTO)) {
                assertEquals(Status.SIZE_UNAVAILABLE, missing.status());
                assertTrue(missing.contours().isEmpty());
                assertEquals(Status.READY, empty.status());
                assertTrue(empty.contours().isEmpty());
            }
            Point[] wrong = boardCorners(65);
            assertThrows(IllegalArgumentException.class,
                    () -> adapter.detect(photo, wrong, workspace, null, OutputSpace.PHOTO));
            assertThrows(IllegalArgumentException.class,
                    () -> adapter.detect(photo, corners, workspace, new PieceSizeEstimate(0, 60), OutputSpace.PHOTO));
            assertFalse(photo.empty());
            assertFalse(workspace.image().empty());
        } finally {
            photo.release();
        }
    }

    @Test
    void convertsWorkspacePieceSizeWhenWorkspaceIsDownscaled() {
        Mat photo = boardPhoto(7000, 260, 3300);
        Point[] corners = boardCorners(3300);
        try (var workspace = PerspectiveCropper.rectifyRegion(photo, corners, imageCorners(photo))) {
            assertTrue(workspace.scale() < 0.5);
            int workspaceSize = (int) Math.round(60 * workspace.scale());
            try (var result = new BoardShadowAnnotationAdapter().detect(photo, corners, workspace,
                    new PieceSizeEstimate(workspaceSize, workspaceSize), OutputSpace.PHOTO)) {
                assertEquals(Status.READY, result.status());
                assertEquals(1, result.contours().size());
                Rect bounds = Imgproc.boundingRect(result.contours().get(0));
                assertTrue(bounds.x >= 3355 && bounds.x <= 3365);
            }
        } finally {
            photo.release();
        }
    }

    private static Mat boardPhoto(int width, int height, int left) {
        Mat photo = new Mat(height, width, CvType.CV_8UC3, Scalar.all(150));
        Imgproc.rectangle(photo, new Rect(left + 67, 97, 60, 60), Scalar.all(45), Imgproc.FILLED);
        Imgproc.rectangle(photo, new Rect(left + 60, 90, 60, 60), Scalar.all(220), Imgproc.FILLED);
        return photo;
    }

    private static Point[] boardCorners(int left) {
        return new Point[]{
                new Point(left, 40), new Point(left + 200, 40),
                new Point(left + 200, 220), new Point(left, 220)
        };
    }

    private static Point[] imageCorners(Mat photo) {
        return new Point[]{
                new Point(0, 0), new Point(photo.cols() - 1, 0),
                new Point(photo.cols() - 1, photo.rows() - 1), new Point(0, photo.rows() - 1)
        };
    }
}
