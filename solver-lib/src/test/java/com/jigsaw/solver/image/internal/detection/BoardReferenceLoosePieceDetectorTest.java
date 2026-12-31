package com.jigsaw.solver.image.internal.detection;

import java.util.List;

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

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardReferenceLoosePieceDetectorTest {
    private static final PieceSizeEstimate SIZE = new PieceSizeEstimate(60, 60);

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void detectsTexturedLoosePieceButNotPlacedSeamsOrFlatGap() {
        Mat reference = reference(360, 240);
        Mat board = reference.clone();
        try {
            for (int x = 60; x < board.cols(); x += 60) {
                Imgproc.line(board, new Point(x, 0), new Point(x, 239), new Scalar(25, 30, 35), 1);
            }
            Imgproc.rectangle(board, new Rect(25, 90, 60, 60), new Scalar(50, 50, 50), Imgproc.FILLED);
            drawLoosePiece(board, 160, 92);
            List<MatOfPoint> contours = BoardReferenceLoosePieceDetector.detect(board, reference, SIZE);
            try {
                assertEquals(1, contours.size());
                Rect bounds = Imgproc.boundingRect(contours.get(0));
                assertTrue(bounds.contains(new Point(190, 122)), bounds.toString());
                assertTrue(bounds.width >= 45 && bounds.width <= 70, bounds.toString());
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        } finally {
            board.release();
            reference.release();
        }
    }

    @Test
    void ignoresGlobalColorOffsetAndSmallSeams() {
        Mat reference = reference(360, 240);
        Mat board = new Mat();
        try {
            Core.add(reference, new Scalar(8, 8, 8), board);
            Imgproc.line(board, new Point(120, 0), new Point(120, 239), new Scalar(0, 0, 0), 1);
            List<MatOfPoint> contours = BoardReferenceLoosePieceDetector.detect(board, reference, SIZE);
            try {
                assertTrue(contours.isEmpty());
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        } finally {
            board.release();
            reference.release();
        }
    }

    @Test
    void findsSeparatePiecesAndRejectsClippedBoardEdge() {
        Mat reference = reference(360, 240);
        Mat board = reference.clone();
        try {
            drawLoosePiece(board, 0, 20);
            drawLoosePiece(board, 100, 90);
            drawLoosePiece(board, 240, 100);
            List<MatOfPoint> contours = BoardReferenceLoosePieceDetector.detect(board, reference, SIZE);
            try {
                assertEquals(2, contours.size());
                assertTrue(contours.stream().anyMatch(c -> Imgproc.boundingRect(c).contains(new Point(130, 120))));
                assertTrue(contours.stream().anyMatch(c -> Imgproc.boundingRect(c).contains(new Point(270, 130))));
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        } finally {
            board.release();
            reference.release();
        }
    }

    @Test
    void returnsOriginalCoordinatesAfterBoundedResize() {
        Mat reference = reference(1700, 400);
        Mat board = reference.clone();
        try {
            drawLoosePiece(board, 1250, 180);
            List<MatOfPoint> contours = BoardReferenceLoosePieceDetector.detect(board, reference, SIZE);
            try {
                assertEquals(1, contours.size());
                assertTrue(Imgproc.boundingRect(contours.get(0)).contains(new Point(1280, 210)));
            } finally {
                contours.forEach(MatOfPoint::release);
            }
        } finally {
            board.release();
            reference.release();
        }
    }

    @Test
    void rejectsInvalidInputsAndTooSmallWorkingPieces() {
        Mat board = reference(100, 100);
        Mat wrongSize = reference(101, 100);
        Mat gray = new Mat(100, 100, CvType.CV_8UC1);
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> BoardReferenceLoosePieceDetector.detect(board, wrongSize, SIZE));
            assertThrows(IllegalArgumentException.class,
                    () -> BoardReferenceLoosePieceDetector.detect(board, gray, SIZE));
            assertThrows(IllegalArgumentException.class,
                    () -> BoardReferenceLoosePieceDetector.detect(board, board, new PieceSizeEstimate(5, 5)));
            assertThrows(IllegalArgumentException.class,
                    () -> BoardReferenceLoosePieceDetector.detect(null, board, SIZE));
        } finally {
            board.release();
            wrongSize.release();
            gray.release();
        }
    }

    private static Mat reference(int width, int height) {
        Mat image = new Mat(height, width, CvType.CV_8UC3, new Scalar(120, 140, 160));
        for (int y = 0; y < height; y += 16) {
            Imgproc.line(image, new Point(0, y), new Point(width - 1, y), new Scalar(130, 150, 170), 3);
        }
        return image;
    }

    private static void drawLoosePiece(Mat board, int x, int y) {
        Imgproc.rectangle(board, new Rect(x, y, 60, 60), new Scalar(190, 60, 50), Imgproc.FILLED);
        for (int offset = 8; offset < 55; offset += 10) {
            Imgproc.line(board, new Point(x + 4, y + offset), new Point(x + 55, y + offset),
                    new Scalar(240, 110, 80), 3);
        }
    }
}
