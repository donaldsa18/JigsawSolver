package com.jigsaw.solver.image.internal.annotation;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardShadowPieceDetectorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void findsShadowedLoosePieceButNotPlacedSeam() {
        Mat board = new Mat(240, 300, CvType.CV_8UC3, Scalar.all(150));
        try {
            // A placed seam has dark pixels on both sides; a raised piece casts an exterior shadow.
            Imgproc.rectangle(board, new Rect(30, 65, 60, 60), Scalar.all(55), 2);
            Imgproc.rectangle(board, new Rect(157, 72, 60, 60), Scalar.all(45), Imgproc.FILLED);
            Imgproc.rectangle(board, new Rect(150, 65, 60, 60), Scalar.all(220), Imgproc.FILLED);
            List<BoardShadowPieceDetector.Candidate> found = new BoardShadowPieceDetector()
                    .detect(board, null, 60, 60);
            assertEquals(1, found.size());
            assertTrue(found.get(0).polygon().stream().anyMatch(point -> point.x() >= 145 && point.x() <= 155));
            assertTrue(found.get(0).shadowContrast() >= 8);
        } finally {
            board.release();
        }
    }

    @Test
    void detectsTwoTabShapedPiecesWithoutDuplicateContours() {
        Mat board = new Mat(240, 300, CvType.CV_8UC3, Scalar.all(150));
        try {
            for (int x : new int[]{45, 175}) {
                Imgproc.rectangle(board, new Rect(x + 6, 86, 60, 60), Scalar.all(45), Imgproc.FILLED);
                Imgproc.circle(board, new Point(x + 36, 86), 12, Scalar.all(45), Imgproc.FILLED);
                Imgproc.rectangle(board, new Rect(x, 80, 60, 60), Scalar.all(220), Imgproc.FILLED);
                Imgproc.circle(board, new Point(x + 30, 80), 12, Scalar.all(220), Imgproc.FILLED);
            }
            List<BoardShadowPieceDetector.Candidate> found = new BoardShadowPieceDetector()
                    .detect(board, null, 60, 60);
            assertEquals(2, found.size());
            assertTrue(found.stream().anyMatch(candidate -> candidate.polygon().stream()
                    .anyMatch(point -> point.x() < 110)));
            assertTrue(found.stream().anyMatch(candidate -> candidate.polygon().stream()
                    .anyMatch(point -> point.x() > 165)));
        } finally {
            board.release();
        }
    }

    @Test
    void alignedReferenceSuppressesMatchingArtworkButRetainsDifferentPiece() {
        Mat board = new Mat(180, 240, CvType.CV_8UC3, Scalar.all(150));
        Mat reference = null;
        try {
            Imgproc.rectangle(board, new Rect(87, 67, 60, 60), Scalar.all(45), Imgproc.FILLED);
            Imgproc.rectangle(board, new Rect(80, 60, 60, 60), Scalar.all(220), Imgproc.FILLED);
            reference = board.clone();
            BoardShadowPieceDetector detector = new BoardShadowPieceDetector();
            assertFalse(detector.detect(board, null, 60, 60).isEmpty());
            assertTrue(detector.detect(board, reference, 60, 60).isEmpty());
            Imgproc.rectangle(reference, new Rect(80, 60, 60, 60), Scalar.all(100), Imgproc.FILLED);
            assertEquals(1, detector.detect(board, reference, 60, 60).size());
        } finally {
            if (reference != null) {
                reference.release();
            }
            board.release();
        }
    }

    @Test
    void excludesPartialBoardEdgeAndRejectsInvalidInputs() {
        Mat board = new Mat(140, 180, CvType.CV_8UC3, Scalar.all(150));
        Mat wrongReference = new Mat(10, 10, CvType.CV_8UC3);
        try {
            Imgproc.rectangle(board, new Rect(0, 40, 60, 60), Scalar.all(220), Imgproc.FILLED);
            BoardShadowPieceDetector detector = new BoardShadowPieceDetector();
            assertTrue(detector.detect(board, null, 60, 60).isEmpty());
            assertThrows(IllegalArgumentException.class, () -> detector.detect(board, wrongReference, 60, 60));
            assertThrows(IllegalArgumentException.class, () -> detector.detect(board, null, Double.NaN, 60));
            assertThrows(IllegalArgumentException.class, () -> detector.detect(board, null, 0, 60));
        } finally {
            wrongReference.release();
            board.release();
        }
    }
}
