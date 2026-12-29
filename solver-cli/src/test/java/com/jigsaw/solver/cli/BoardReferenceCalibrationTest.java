package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardReferenceCalibrationTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void alignsReferenceAtBoardResolutionAndCorrectsItsColor() {
        Mat reference = new Mat(280, 360, CvType.CV_8UC3, new Scalar(35, 40, 50));
        Mat board = new Mat();
        Mat foreground = new Mat();
        Mat alpha = new Mat();
        Mat missingArea = null;
        try {
            for (int index = 0; index < 24; index++) {
                int x = 20 + (index % 6) * 55;
                int y = 20 + (index / 6) * 60;
                Imgproc.circle(reference, new Point(x, y), 12 + index % 7,
                        new Scalar(45 + index * 7, 220 - index * 5, 65 + index * 6), Imgproc.FILLED);
                Imgproc.line(reference, new Point(x - 15, y + 20), new Point(x + 25, y + 32),
                        new Scalar(220 - index * 5, 30 + index * 7, 180), 3);
            }
            Core.add(reference, new Scalar(9, -6, 12), board);
            Imgproc.cvtColor(board, foreground, Imgproc.COLOR_BGR2BGRA);
            Core.extractChannel(foreground, alpha, 3);
            missingArea = alpha.submat(new Rect(115, 90, 100, 100));
            missingArea.setTo(new Scalar(0));
            Core.insertChannel(alpha, foreground, 3);

            BoardReferenceCalibration.Result result =
                    BoardReferenceCalibration.correct(board, foreground, reference);
            try {
                assertTrue(result.reliable(), result.note());
                assertNotNull(result.correctedReference());
                assertTrue(result.correctedReference().cols() == board.cols());
                assertTrue(result.correctedReference().rows() == board.rows());
                assertTrue(result.colorShift().length == 3);
                assertTrue(Core.norm(board, result.correctedReference(), Core.NORM_L1)
                        < Core.norm(board, reference, Core.NORM_L1));
                assertTrue(foreground.get(130, 155)[3] == 0);
            } finally {
                if (result.correctedReference() != null) {
                    result.correctedReference().release();
                }
            }
        } finally {
            if (missingArea != null) {
                missingArea.release();
            }
            alpha.release();
            foreground.release();
            board.release();
            reference.release();
        }
    }
}
