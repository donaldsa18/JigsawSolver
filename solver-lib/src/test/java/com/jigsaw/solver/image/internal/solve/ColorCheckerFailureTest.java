package com.jigsaw.solver.image.internal.solve;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvException;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.reference.ReferenceRegistration;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ColorCheckerFailureTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rejectsNonFiniteCoverageHomographies() {
        Mat board = Mat.zeros(10, 10, CvType.CV_8UC3);
        try {
            for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY}) {
                var registration = new ReferenceRegistration.Registration(board, true, "",
                        Map.of("referenceToBoardHomography",
                                List.of(1.0, 0.0, 0.0, 0.0, invalid, 0.0, 0.0, 0.0, 1.0)));
                assertNull(ColorChecker.referenceValidity(board, board, registration));
            }
        } finally {
            board.release();
        }
    }

    @Test
    void nativeMeasurementFailuresAreNotReportedAsUnavailable() {
        Mat board = new Mat(200, 200, CvType.CV_8UC3, new Scalar(50, 80, 120));
        Mat foreground = Mat.zeros(200, 200, CvType.CV_8UC1);
        Mat image = new Mat(80, 80, CvType.CV_8UC4, new Scalar(20, 40, 220, 255));
        Mat invalidValidity = new Mat(10, 10, CvType.CV_8UC1, new Scalar(255));
        try {
            var puzzle = PreparedPuzzle.prepare(board, foreground, new PreparedPuzzle.Grid(2, 2, 4, 0),
                    List.of(new PreparedPuzzle.Piece("p", image, 1)), SolveAlgorithm.BEST_BUDDY, true);
            var match = new BoardSlotMatch("slot-0001", "p", 0, Double.NaN, Double.NaN, null,
                    Double.NaN, 1, Double.NaN, true, 100.0, 100.0, false);
            assertThrows(CvException.class, () -> ColorChecker.measure(puzzle, List.of(match), board, invalidValidity));
        } finally {
            board.release();
            foreground.release();
            image.release();
            invalidValidity.release();
        }
    }
}
