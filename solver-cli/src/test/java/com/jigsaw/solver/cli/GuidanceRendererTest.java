package com.jigsaw.solver.cli;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PieceMatch;
import com.jigsaw.solver.core.PuzzlePiece;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuidanceRendererTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void rendersMatchedPiecesAndTheNoMatchMessage() {
        Mat photo = Mat.zeros(100, 150, CvType.CV_8UC3);
        Mat reference = Mat.zeros(80, 120, CvType.CV_8UC3);
        PieceCandidate candidate = candidate("piece-1", 0.9);
        Mat matched = null;
        Mat unmatched = null;
        try {
            List<PieceMatch> matches = List.of(
                    new PieceMatch(candidate.piece(), 0.2, 0.3, 0.9, 12),
                    new PieceMatch(candidate.piece(), 0.5, 0.5, 0.65, 9),
                    new PieceMatch(candidate.piece(), 0.8, 0.7, 0.4, 8));
            GuidanceRenderer renderer = new GuidanceRenderer();

            matched = renderer.render(photo, reference, List.of(candidate), matches);
            unmatched = renderer.render(photo, reference, List.of(), List.of());

            assertEquals(100, matched.rows());
            assertEquals(300, matched.cols());
            assertEquals(3, matched.channels());
            assertTrue(nonBlackPixels(matched) > nonBlackPixels(unmatched));
            assertTrue(nonBlackPixels(unmatched) > 0);
        } finally {
            candidate.close();
            photo.release();
            reference.release();
            if (matched != null) {
                matched.release();
            }
            if (unmatched != null) {
                unmatched.release();
            }
        }
    }

    private static PieceCandidate candidate(String id, double confidence) {
        Rect bounds = new Rect(30, 30, 20, 20);
        return new PieceCandidate(
                new PuzzlePiece(id, new NormalizedBounds(0.2, 0.3, 0.2, 0.2), 4, confidence),
                new MatOfPoint(
                        new Point(30, 30), new Point(49, 30),
                        new Point(49, 49), new Point(30, 49)),
                bounds);
    }

    private static int nonBlackPixels(Mat image) {
        Mat grayscale = new Mat();
        try {
            org.opencv.imgproc.Imgproc.cvtColor(image, grayscale, org.opencv.imgproc.Imgproc.COLOR_BGR2GRAY);
            return org.opencv.core.Core.countNonZero(grayscale);
        } finally {
            grayscale.release();
        }
    }
}
