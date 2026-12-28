package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BoardBackgroundRemoverTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void makesTableBackgroundTransparentAndKeepsBoardForeground() {
        Mat board = new Mat(1000, 1800, CvType.CV_8UC3, new Scalar(20, 70, 150));
        Mat foreground = board.submat(new Rect(100, 80, 1600, 840));
        Mat rgba = null;
        try {
            foreground.setTo(new Scalar(220, 80, 30));
            rgba = new BoardBackgroundRemover().remove(board);
            assertEquals(4, rgba.channels());
            assertEquals(board.cols(), rgba.cols());
            assertEquals(board.rows(), rgba.rows());
            assertEquals(0, (int) rgba.get(2, 2)[3]);
            assertEquals(255, (int) rgba.get(500, 900)[3]);
        } finally {
            foreground.release();
            board.release();
            if (rgba != null) {
                rgba.release();
            }
        }
    }
}
