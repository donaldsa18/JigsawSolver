package com.jigsaw.solver.cli;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PieceMatch;
import com.jigsaw.solver.core.PuzzlePiece;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PieceMatcherTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void matchesAFeatureRichPieceToItsReferencePosition() {
        Mat reference = new Mat(300, 400, CvType.CV_8UC3);
        Mat photo = Mat.zeros(500, 500, CvType.CV_8UC3);
        Rect referenceBounds = new Rect(150, 100, 120, 100);
        Rect photoBounds = new Rect(250, 300, referenceBounds.width, referenceBounds.height);
        MatOfPoint contour = new MatOfPoint(
                new Point(photoBounds.x, photoBounds.y),
                new Point(photoBounds.x + photoBounds.width - 1, photoBounds.y),
                new Point(photoBounds.x + photoBounds.width - 1, photoBounds.y + photoBounds.height - 1),
                new Point(photoBounds.x, photoBounds.y + photoBounds.height - 1));
        PieceCandidate candidate = new PieceCandidate(
                new PuzzlePiece("test-piece",
                        new NormalizedBounds(0.5, 0.6, 0.24, 0.2), 4, 0.8),
                contour,
                photoBounds);
        try {
            Core.randu(reference, 0, 255);
            Mat referenceRegion = reference.submat(referenceBounds);
            Mat photoRegion = photo.submat(photoBounds);
            try {
                referenceRegion.copyTo(photoRegion);
            } finally {
                referenceRegion.release();
                photoRegion.release();
            }

            List<PieceMatch> matches = new PieceMatcher().match(photo, reference, List.of(candidate));

            assertEquals(1, matches.size());
            PieceMatch match = matches.get(0);
            assertEquals(0.525, match.targetX(), 0.04);
            assertEquals(0.5, match.targetY(), 0.04);
            assertTrue(match.confidence() >= 0.65);
            assertTrue(match.inlierCount() >= 8);
        } finally {
            candidate.close();
            reference.release();
            photo.release();
        }
    }
}
