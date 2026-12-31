package com.jigsaw.solver.image.internal.detection;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PieceDetectorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void excludesCandidatesInsideTheAnnotatedBoardRegion() {
        Mat photo = Mat.zeros(800, 1000, org.opencv.core.CvType.CV_8UC3);
        try {
            Imgproc.circle(photo, new org.opencv.core.Point(150, 150), 35, new Scalar(255, 255, 255),
                    Imgproc.FILLED);
            Imgproc.circle(photo, new org.opencv.core.Point(210, 150), 35, new Scalar(255, 255, 255),
                    Imgproc.FILLED);
            Imgproc.circle(photo, new org.opencv.core.Point(700, 150), 35, new Scalar(255, 255, 255),
                    Imgproc.FILLED);

            List<PieceCandidate> candidates = new PieceDetector().detect(photo, new Rect(100, 100, 100, 100));
            try {
                assertEquals(1, candidates.size());
                assertTrue(candidates.get(0).piece().bounds().x() > 0.5);
            } finally {
                candidates.forEach(PieceCandidate::close);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void excludesCandidatesInsideAndOverlappingTheAnnotatedBoardOutline() {
        Mat photo = Mat.zeros(800, 1000, org.opencv.core.CvType.CV_8UC3);
        try {
            Imgproc.circle(photo, new Point(200, 300), 35, new Scalar(255, 255, 255), Imgproc.FILLED);
            Imgproc.circle(photo, new Point(275, 300), 35, new Scalar(255, 255, 255), Imgproc.FILLED);
            Imgproc.circle(photo, new Point(500, 300), 35, new Scalar(255, 255, 255), Imgproc.FILLED);
            Point[] board = {
                    new Point(500, 100),
                    new Point(700, 300),
                    new Point(500, 500),
                    new Point(300, 300)
            };

            List<PieceCandidate> candidates = new PieceDetector().detect(photo, board);
            try {
                assertEquals(1, candidates.size());
                assertTrue(candidates.get(0).piece().bounds().x() < 0.3);
            } finally {
                candidates.forEach(PieceCandidate::close);
            }
        } finally {
            photo.release();
        }
    }

    @Test
    void detectsOnlyCandidatesInsideTheLoosePieceRegionAndOutsideTheBoard() {
        Mat photo = Mat.zeros(800, 1000, org.opencv.core.CvType.CV_8UC3);
        try {
            Imgproc.circle(photo, new Point(200, 200), 35, new Scalar(255, 255, 255), Imgproc.FILLED);
            Imgproc.circle(photo, new Point(800, 200), 35, new Scalar(255, 255, 255), Imgproc.FILLED);
            Imgproc.circle(photo, new Point(500, 500), 35, new Scalar(255, 255, 255), Imgproc.FILLED);
            Point[] board = {
                    new Point(450, 450),
                    new Point(550, 450),
                    new Point(550, 550),
                    new Point(450, 550)
            };
            Point[] looseRegion = {
                    new Point(100, 100),
                    new Point(400, 100),
                    new Point(400, 300),
                    new Point(100, 300)
            };

            List<PieceCandidate> candidates = new PieceDetector().detect(photo, board, looseRegion);
            try {
                assertEquals(1, candidates.size());
                assertTrue(candidates.get(0).piece().bounds().x() > 0.1);
                assertTrue(candidates.get(0).piece().bounds().x() < 0.3);
            } finally {
                candidates.forEach(PieceCandidate::close);
            }
        } finally {
            photo.release();
        }
    }
}
