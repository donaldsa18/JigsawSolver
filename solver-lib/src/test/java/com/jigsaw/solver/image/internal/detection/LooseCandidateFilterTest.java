package com.jigsaw.solver.image.internal.detection;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.model.AnnotationData;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class LooseCandidateFilterTest {
    private static final Point[] CORNERS = {
            new Point(0, 0), new Point(299, 0), new Point(299, 199), new Point(0, 199)
    };

    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void keepsOnlyCandidatesThatDoNotMatchTheArtworkUnderThem() {
        Mat artwork = artwork();
        // The reference is a few pixels out of alignment, as a real corrected reference can be.
        Mat reference = new Mat();
        Mat shift = Mat.eye(2, 3, CvType.CV_64F);
        Mat board = artwork.clone();
        try {
            shift.put(0, 2, 7);
            shift.put(1, 2, -5);
            Imgproc.warpAffine(artwork, reference, shift, artwork.size(), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
            Mat region = board.submat(new Rect(200, 80, 50, 50));
            try {
                region.setTo(new Scalar(230, 200, 40));
            } finally {
                region.release();
            }

            var placed = candidate("placed", 60, 80);
            var loose = candidate("loose", 200, 80);
            var atTheEdge = candidate("edge", 260, 0);

            assertEquals(List.of(loose), LooseCandidateFilter.notMatchingArtwork(
                    board, reference, List.of(placed, loose, atTheEdge), CORNERS));
        } finally {
            board.release();
            shift.release();
            reference.release();
            artwork.release();
        }
    }

    @Test
    void trustsTheCutoutWhenThereIsNoReliableReference() {
        Mat board = artwork();
        try {
            assertEquals(List.of(), LooseCandidateFilter.notMatchingArtwork(
                    board, null, List.of(candidate("loose", 200, 80)), CORNERS));
        } finally {
            board.release();
        }
    }

    private static Mat artwork() {
        Mat artwork = new Mat(200, 300, CvType.CV_8UC3);
        Core.setRNGSeed(7);
        Core.randu(artwork, 0, 255);
        Imgproc.GaussianBlur(artwork, artwork, new Size(), 6);
        Core.normalize(artwork, artwork, 0, 255, Core.NORM_MINMAX);
        return artwork;
    }

    private static AnnotationData.PieceCandidateAnnotation candidate(String id, int x, int y) {
        List<AnnotationData.PixelPoint> polygon = List.of(
                new AnnotationData.PixelPoint(x, y),
                new AnnotationData.PixelPoint(x + 40, y),
                new AnnotationData.PixelPoint(x + 40, y + 40),
                new AnnotationData.PixelPoint(x, y + 40));
        return new AnnotationData.PieceCandidateAnnotation(
                id, new AnnotationData.PixelBounds(x, y, 41, 41), polygon,
                new AnnotationData.PixelBounds(0, 0, 41, 41), polygon, 0.6, 4, id + ".png", 0);
    }
}
