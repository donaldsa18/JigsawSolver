package com.jigsaw.solver.image.internal.annotation;

import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardReferenceLoosePieceAdapterTest {
    private static final Point[] BOARD = corners(40, 40, 459, 359);
    private static final Point[] REFERENCE = corners(540, 40, 959, 359);
    private static final Point[] REGION = corners(1, 1, 998, 398);
    private static final PieceSizeEstimate SIZE = new PieceSizeEstimate(60, 60);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void registersShiftedArtworkAndReturnsOwnedPhotoSpaceContours() {
        Mat photo = texturedPhoto();
        Mat original = photo.clone();
        try (var workspace = PerspectiveCropper.rectifyRegion(photo, BOARD, REGION)) {
            BoardReferenceLoosePieceAdapter.Result result = BoardReferenceLoosePieceAdapter.detect(
                    photo, BOARD, REFERENCE, workspace, SIZE);
            List<MatOfPoint> contours = result.contours();
            try {
                assertTrue(result.available(), result.note());
                assertTrue(result.note().contains("image-feature"), result.note());
                assertTrue(contours.stream()
                        .anyMatch(contour -> Imgproc.boundingRect(contour).contains(new Point(260, 200))));
                assertEquals(0, Core.norm(original, photo, Core.NORM_INF));
            } finally {
                result.close();
            }
            assertFalse(contours.isEmpty());
            assertTrue(contours.stream().allMatch(Mat::empty), "Closing the result releases its contours");
        } finally {
            original.release();
            photo.release();
        }
    }

    @Test
    void distinguishesUnavailableInputsAndRejectedRegistrationFromNoDetections() {
        Mat photo = new Mat(400, 1000, CvType.CV_8UC3, new Scalar(50, 80, 120));
        Mat reference = photo.submat(new Rect(540, 40, 420, 320));
        try {
            reference.setTo(new Scalar(180, 90, 30));
            try (var workspace = PerspectiveCropper.rectifyRegion(photo, BOARD, REGION);
                    var missingReference = BoardReferenceLoosePieceAdapter.detect(photo, BOARD, null, workspace, SIZE);
                    var missingSize = BoardReferenceLoosePieceAdapter.detect(photo, BOARD, REFERENCE, workspace, null);
                    var rejected = BoardReferenceLoosePieceAdapter.detect(photo, BOARD, REFERENCE, workspace, SIZE)) {
                assertFalse(missingReference.available());
                assertTrue(missingReference.note().contains("Reference"));
                assertFalse(missingSize.available());
                assertTrue(missingSize.note().contains("size"));
                assertFalse(rejected.available());
                assertTrue(rejected.note().contains("register"), rejected.note());
                assertTrue(rejected.contours().isEmpty());
            }
        } finally {
            reference.release();
            photo.release();
        }
    }

    @Test
    void reportsSuccessfulEmptyDetectionWhenRegisteredImagesMatch() {
        Mat photo = new Mat(400, 1000, CvType.CV_8UC3, new Scalar(50, 80, 120));
        try (var workspace = PerspectiveCropper.rectifyRegion(photo, BOARD, REGION);
                var result = BoardReferenceLoosePieceAdapter.detect(photo, BOARD, REFERENCE, workspace, SIZE)) {
            assertTrue(result.available(), result.note());
            assertTrue(result.note().contains("identical"));
            assertTrue(result.contours().isEmpty());
        } finally {
            photo.release();
        }
    }

    @Test
    void rejectsInvalidSelectionsAndMismatchedWorkspace() {
        Mat photo = new Mat(400, 1000, CvType.CV_8UC3, new Scalar(10, 20, 30));
        Point[] otherBoard = corners(45, 40, 464, 359);
        Point[] crossed = {BOARD[0], BOARD[2], BOARD[1], BOARD[3]};
        try (var workspace = PerspectiveCropper.rectifyRegion(photo, BOARD, REGION)) {
            assertThrows(IllegalArgumentException.class, () -> BoardReferenceLoosePieceAdapter.detect(
                    photo, otherBoard, REFERENCE, workspace, SIZE));
            assertThrows(IllegalArgumentException.class, () -> BoardReferenceLoosePieceAdapter.detect(
                    photo, crossed, REFERENCE, workspace, SIZE));
            assertThrows(IllegalArgumentException.class, () -> BoardReferenceLoosePieceAdapter.detect(
                    photo, BOARD, REFERENCE, workspace, new PieceSizeEstimate(-1, 60)));
            try (var tiny = BoardReferenceLoosePieceAdapter.detect(
                    photo, BOARD, REFERENCE, workspace, new PieceSizeEstimate(5, 5))) {
                assertFalse(tiny.available());
                assertTrue(tiny.note().contains("size"));
            }
        } finally {
            photo.release();
        }
    }

    private static Mat texturedPhoto() {
        Mat photo = new Mat(400, 1000, CvType.CV_8UC3, new Scalar(25, 30, 35));
        Mat artwork = new Mat(320, 420, CvType.CV_8UC3, new Scalar(120, 140, 160));
        Mat board = new Mat();
        Mat translation = Mat.zeros(2, 3, CvType.CV_64FC1);
        Mat photoBoard = photo.submat(new Rect(40, 40, 420, 320));
        Mat photoReference = photo.submat(new Rect(540, 40, 420, 320));
        try {
            Random random = new Random(87);
            for (int i = 0; i < 500; i++) {
                Imgproc.circle(artwork, new Point(random.nextInt(420), random.nextInt(320)),
                        2 + random.nextInt(5),
                        new Scalar(50 + random.nextInt(120), 80 + random.nextInt(120),
                                100 + random.nextInt(120)),
                        Imgproc.FILLED);
            }
            artwork.copyTo(photoReference);
            translation.put(0, 0, 1, 0, 9);
            translation.put(1, 0, 0, 1, 7);
            Imgproc.warpAffine(artwork, board, translation, artwork.size());
            Imgproc.rectangle(board, new Rect(190, 130, 60, 60), new Scalar(230, 20, 20), Imgproc.FILLED);
            for (int y = 138; y < 185; y += 10) {
                Imgproc.line(board, new Point(194, y), new Point(245, y), new Scalar(250, 65, 50), 3);
            }
            board.copyTo(photoBoard);
            return photo;
        } finally {
            photoBoard.release();
            photoReference.release();
            translation.release();
            board.release();
            artwork.release();
        }
    }

    private static Point[] corners(int x1, int y1, int x2, int y2) {
        return new Point[]{new Point(x1, y1), new Point(x2, y1), new Point(x2, y2), new Point(x1, y2)};
    }
}
