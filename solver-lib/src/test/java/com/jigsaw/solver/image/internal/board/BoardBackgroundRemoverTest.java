package com.jigsaw.solver.image.internal.board;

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

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardBackgroundRemoverTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void detectsExpandedContextOutsidePhotoAndInconsistentCornerSamples() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Point[] corners = {
                new Point(100, 100), new Point(499, 100), new Point(499, 499), new Point(100, 499)
        };
        try {
            var clean = BoardBackgroundRemover.inspectSamples(source, corners);
            assertFalse(clean.outsidePhoto());
            assertFalse(clean.inconsistentSamples());

            Imgproc.rectangle(source, new Rect(75, 75, 15, 15), new Scalar(240, 240, 240), Imgproc.FILLED);
            assertTrue(BoardBackgroundRemover.inspectSamples(source, corners).inconsistentSamples());

        } finally {
            source.release();
        }
    }

    @Test
    void ignoresASingleCornerSampleOutsideThePhoto() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Point[] corners = {
                new Point(190, 190), new Point(589, 190), new Point(589, 589), new Point(190, 589)
        };
        Point[] oneCornerOutside = {
                new Point(100, 100), new Point(499, 100), new Point(589, 589), new Point(100, 499)
        };
        try {
            var inspection = BoardBackgroundRemover.inspectSamples(source, oneCornerOutside);
            assertFalse(inspection.inconsistentSamples());
            assertFalse(inspection.outsidePhoto());
            assertTrue(inspection.samples().get(0).checked());
            assertFalse(inspection.samples().get(2).checked());

            Imgproc.rectangle(source, new Rect(50, 50, 40, 40), new Scalar(240, 240, 240), Imgproc.FILLED);
            assertTrue(BoardBackgroundRemover.inspectSamples(source, oneCornerOutside).inconsistentSamples());

            // Two sides leave the photo, so only the top-left sample remains.
            var mostlyOutside = BoardBackgroundRemover.inspectSamples(source, corners);
            assertTrue(mostlyOutside.outsidePhoto());
            assertFalse(mostlyOutside.inconsistentSamples());
        } finally {
            source.release();
        }
    }

    @Test
    void reportsIndividualSampleReasonsAndMappedOutlines() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Point[] corners = {
                new Point(100, 100), new Point(499, 100), new Point(499, 499), new Point(100, 499)
        };
        try {
            Imgproc.rectangle(source, new Rect(75, 75, 6, 15), new Scalar(0, 0, 0), Imgproc.FILLED);
            var inspection = BoardBackgroundRemover.inspectSamples(source, corners);
            assertEquals(4, inspection.samples().size());
            assertEquals(4, inspection.expandedOutline().size());
            var topLeft = inspection.samples().get(0);
            assertEquals(4, topLeft.outline().size());
            assertTrue(topLeft.outline().get(0).x() < corners[0].x);
            assertTrue(topLeft.tooVaried());
            assertFalse(inspection.samples().get(2).tooVaried());
            assertTrue(inspection.inconsistentSamples());

            Point[] nearEdge = {
                    new Point(10, 10), new Point(590, 10), new Point(590, 590), new Point(10, 590)
            };
            var edge = BoardBackgroundRemover.inspectSamples(source, nearEdge);
            assertTrue(edge.samples().get(0).outline().stream().anyMatch(point -> point.x() < 0));
            assertTrue(edge.samples().get(2).outline().stream().anyMatch(point -> point.x() > 599));
        } finally {
            source.release();
        }
    }

    @Test
    void keepsDarkArtworkWhenASampleCornerIsOutsideThePhoto() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(20, 70, 150));
        Point[] corners = {
                new Point(100, 100), new Point(499, 100), new Point(589, 589), new Point(100, 499)
        };
        Mat board = null;
        Mat rgba = null;
        try {
            Imgproc.fillConvexPoly(source, new MatOfPoint(corners), new Scalar(220, 80, 30));
            Imgproc.rectangle(source, new Rect(200, 200, 120, 120), new Scalar(12, 42, 90), Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(350, 200, 60, 60), new Scalar(20, 70, 150), Imgproc.FILLED);
            board = PerspectiveCropper.rectify(source, corners);
            Core.setRNGSeed(0);
            rgba = new BoardBackgroundRemover().remove(board, source, corners);

            assertEquals(255, alphaAt(rgba, corners, new Point(260, 260)));
            assertEquals(0, alphaAt(rgba, corners, new Point(380, 230)));
        } finally {
            source.release();
            if (board != null) {
                board.release();
            }
            if (rgba != null) {
                rgba.release();
            }
        }
    }

    private static int alphaAt(Mat rgba, Point[] corners, Point photoPoint) {
        var transform = PerspectiveCropper.photoToBoard(corners, 600, 600, rgba.cols(), rgba.rows());
        var mapped = transform.map(photoPoint.x, photoPoint.y);
        return (int) rgba.get((int) mapped.y(), (int) mapped.x())[3];
    }

    @Test
    void identifiesColorOutlierWithoutBlamingTheOtherThreeCorners() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(80, 120, 160));
        Point[] corners = {
                new Point(100, 100), new Point(499, 100), new Point(499, 499), new Point(100, 499)
        };
        try {
            Imgproc.rectangle(source, new Rect(510, 510, 30, 30), new Scalar(0, 0, 0), Imgproc.FILLED);
            var samples = BoardBackgroundRemover.inspectSamples(source, corners).samples();
            assertTrue(samples.get(2).differentColor());
            assertFalse(samples.get(0).differentColor());
            assertFalse(samples.get(1).differentColor());
            assertFalse(samples.get(3).differentColor());
        } finally {
            source.release();
        }
    }

    @Test
    void serviceExposesPreviewOutlinesAndOriginalPixelOffsets() throws Exception {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(80, 120, 160));
        try {
            var warning = JigsawImageService.inspectBoardSamples(OpenCvImages.selectionPreview(source),
                    List.of(new AnnotationPoint(10, 10), new AnnotationPoint(590, 10),
                            new AnnotationPoint(590, 590), new AnnotationPoint(10, 590)));
            assertTrue(warning.outsidePhoto());
            assertEquals(4, warning.board().size());
            assertEquals(4, warning.expandedOutline().size());
            assertEquals(4, warning.samples().size());
            assertTrue(warning.samples().get(0).offLeft() > 20);
            assertTrue(warning.samples().get(0).offTop() > 20);
            assertFalse(warning.samples().get(0).checked());
            assertFalse(warning.samples().get(0).failed());
            assertEquals(0, warning.samples().get(0).offRight());
            assertTrue(warning.samples().get(2).offRight() > 20);
            assertTrue(warning.samples().get(2).offBottom() > 20);
            var preview = OpenCvImages.selectionPreview(source);
            var scaled = JigsawImageService.inspectBoardSamples(
                    new JigsawImageService.AnnotationPreview(preview.png(), 1200, 1200),
                    List.of(new AnnotationPoint(10, 10), new AnnotationPoint(590, 10),
                            new AnnotationPoint(590, 590), new AnnotationPoint(10, 590)));
            assertEquals(warning.samples().get(0).offLeft() * 1199 / 599,
                    scaled.samples().get(0).offLeft(), 0.001);
            assertEquals(warning.samples().get(2).offRight() * 1199 / 599,
                    scaled.samples().get(2).offRight(), 0.001);
        } finally {
            source.release();
        }
    }

    @Test
    void toleratesModerateCornerLightingDifferences() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3);
        Point[] corners = {
                new Point(100, 100), new Point(499, 100), new Point(499, 499), new Point(100, 499)
        };
        try {
            for (int y = 0; y < source.rows(); y++) {
                int shade = 75 + y / 30;
                Imgproc.line(source, new Point(0, y), new Point(599, y),
                        new Scalar(shade, shade + 25, shade + 50));
            }
            assertFalse(BoardBackgroundRemover.inspectSamples(source, corners).inconsistentSamples());
        } finally {
            source.release();
        }
    }

    @Test
    void keepsSolvedPixelsAtBoardCornersAndRemovesTableColoredGaps() {
        Mat source = new Mat(1000, 1200, CvType.CV_8UC3, new Scalar(20, 70, 150));
        Mat foreground = source.submat(new Rect(200, 150, 800, 700));
        Point[] boardCorners = {
                new Point(200, 150),
                new Point(999, 150),
                new Point(999, 849),
                new Point(200, 849)
        };
        Mat board = null;
        Mat rgba = null;
        try {
            foreground.setTo(new Scalar(220, 80, 30));
            Imgproc.rectangle(source, new Rect(450, 400, 100, 80),
                    new Scalar(20, 70, 150), Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(470, 415, 60, 50),
                    new Scalar(220, 80, 30), Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(650, 400, 90, 70),
                    new Scalar(25, 73, 153), Imgproc.FILLED);
            board = PerspectiveCropper.rectify(source, boardCorners);
            rgba = new BoardBackgroundRemover().remove(
                    board, source, boardCorners,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 60));
            assertEquals(4, rgba.channels());
            assertEquals(board.cols(), rgba.cols());
            assertEquals(board.rows(), rgba.rows());
            assertEquals(255, (int) rgba.get(2, 2)[3]);
            assertEquals(255, (int) rgba.get(200, 200)[3]);
            assertEquals(0, (int) rgba.get(260, 260)[3]);
            assertEquals(255, (int) rgba.get(290, 290)[3]);
            assertEquals(0, (int) rgba.get(285, 495)[3]);
        } finally {
            foreground.release();
            source.release();
            if (board != null) {
                board.release();
            }
            if (rgba != null) {
                rgba.release();
            }
        }
    }

    @Test
    void retainsColoredFragmentsWhileDiscardingTinySpecks() {
        checkFragmentAndSpeck(new Scalar(220, 80, 30));
    }

    @Test
    void retainsWhiteFragmentsWhileDiscardingTinySpecks() {
        checkFragmentAndSpeck(new Scalar(245, 245, 245));
    }

    @Test
    void recoversBorderArtworkWhenExteriorCornerSamplesMatchArtwork() {
        Scalar table = new Scalar(180, 100, 30);
        Scalar artwork = new Scalar(30, 180, 220);
        Scalar contrastingArtwork = new Scalar(180, 20, 180);
        Mat source = new Mat(600, 600, CvType.CV_8UC3, table);
        Point[] corners = {
                new Point(100, 100), new Point(499, 100), new Point(499, 499), new Point(100, 499)
        };
        Mat board = null;
        Mat rgba = null;
        try {
            Imgproc.rectangle(source, new Rect(100, 100, 400, 400), contrastingArtwork, Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(100, 100, 400, 30), artwork, Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(100, 130, 30, 190), artwork, Imgproc.FILLED);
            for (int i = 0; i < 6; i++) {
                Imgproc.circle(source, new Point(155 + i * 50, 200 + (i % 2) * 60),
                        12, new Scalar(210, 40, 155), Imgproc.FILLED);
            }

            for (int y : new int[]{70, 504}) {
                for (int x : new int[]{70, 504}) {
                    Imgproc.rectangle(source, new Rect(x, y, 26, 26), artwork, Imgproc.FILLED);
                }
            }
            board = PerspectiveCropper.rectify(source, corners);
            Core.setRNGSeed(0);
            rgba = new BoardBackgroundRemover().remove(board, source, corners,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(40, 40));
            assertEquals(255, (int) rgba.get(20, 200)[3]);
            assertEquals(255, (int) rgba.get(200, 200)[3]);
        } finally {
            source.release();
            if (board != null) {
                board.release();
            }
            if (rgba != null) {
                rgba.release();
            }
        }
    }

    @Test
    void removesSelectedReferenceObjectWithoutMarkingItsCellEmpty() {
        Mat source = new Mat(600, 600, CvType.CV_8UC3, new Scalar(20, 70, 150));
        Point[] boardCorners = {
                new Point(100, 100), new Point(499, 100),
                new Point(499, 499), new Point(100, 499)
        };
        Point[] objectCorners = {
                new Point(230, 230), new Point(270, 230),
                new Point(270, 270), new Point(230, 270)
        };
        Imgproc.rectangle(source, new Rect(100, 100, 400, 400), new Scalar(220, 80, 30), Imgproc.FILLED);
        Imgproc.rectangle(source, new Rect(230, 230, 41, 41), new Scalar(20, 220, 30), Imgproc.FILLED);
        Mat board = null;
        Mat before = null;
        Mat rgba = null;
        Mat beforeForeground = new Mat();
        Mat foreground = new Mat();
        Mat occlusion = null;
        try {
            board = PerspectiveCropper.rectify(source, boardCorners);
            before = new BoardBackgroundRemover().remove(board, source, boardCorners,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100));
            Core.extractChannel(before, beforeForeground, 3);
            rgba = new BoardBackgroundRemover().remove(board, source, boardCorners,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(100, 100), objectCorners);
            Core.extractChannel(rgba, foreground, 3);
            occlusion = BoardOcclusionMask.project(boardCorners, objectCorners, board.cols(), board.rows());

            assertTrue(beforeForeground.get(150, 150)[0] > 0);
            assertEquals(0, (int) foreground.get(150, 150)[0]);
            assertEquals(GridOccupancy.State.OCCUPIED,
                    GridOccupancy.classify(beforeForeground, 4, 4).get(5).state());
            var cells = GridOccupancy.classify(foreground, occlusion, 4, 4);
            assertEquals(GridOccupancy.State.UNCERTAIN, cells.get(5).state());
            assertEquals(GridOccupancy.State.OCCUPIED, cells.get(6).state());
        } finally {
            source.release();
            beforeForeground.release();
            foreground.release();
            if (board != null) {
                board.release();
            }
            if (before != null) {
                before.release();
            }
            if (rgba != null) {
                rgba.release();
            }
            if (occlusion != null) {
                occlusion.release();
            }
        }
    }

    private static void checkFragmentAndSpeck(Scalar artwork) {
        Mat source = new Mat(320, 400, CvType.CV_8UC3, new Scalar(20, 70, 150));
        Point[] corners = {
                new Point(50, 40), new Point(349, 40), new Point(349, 279), new Point(50, 279)
        };
        Mat board = null;
        Mat rgba = null;
        try {
            Imgproc.rectangle(source, new Rect(90, 80, 100, 100), artwork, Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(230, 110, 25, 22), artwork, Imgproc.FILLED);
            Imgproc.rectangle(source, new Rect(280, 190, 5, 5), artwork, Imgproc.FILLED);
            board = PerspectiveCropper.rectify(source, corners);
            rgba = new BoardBackgroundRemover().remove(board, source, corners,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(80, 60));
            assertEquals(255, (int) rgba.get(60, 60)[3]);
            assertEquals(255, (int) rgba.get(80, 190)[3]);
            assertEquals(0, (int) rgba.get(152, 232)[3]);
            assertEquals(0, (int) rgba.get(190, 200)[3]);
        } finally {
            source.release();
            if (board != null) {
                board.release();
            }
            if (rgba != null) {
                rgba.release();
            }
        }
    }
}
