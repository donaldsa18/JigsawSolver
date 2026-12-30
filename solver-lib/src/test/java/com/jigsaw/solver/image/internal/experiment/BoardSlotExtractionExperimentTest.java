package com.jigsaw.solver.image.internal.experiment;

import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardSlotExtractionExperimentTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void gridCellsSplitAConnectedFourCellOpening() {
        Mat foreground = new Mat(120, 120, CvType.CV_8UC1, new Scalar(255));
        try {
            Imgproc.rectangle(foreground, new Rect(20, 20, 80, 80), new Scalar(0), Imgproc.FILLED);

            BoardSlotExtractionExperiment.GridResult result =
                    BoardSlotExtractionExperiment.splitWithGridCells(foreground, 40, 40);

            assertEquals(4, result.markerCount());
            assertEquals(4, result.slots().size());
        } finally {
            foreground.release();
        }
    }

    @Test
    void directTemplateFitFindsAnExactPieceSilhouetteInTheVoidMask() {
        Mat voidMask = Mat.zeros(80, 80, CvType.CV_8UC1);
        Mat template = Mat.zeros(18, 16, CvType.CV_8UC1);
        try {
            Imgproc.rectangle(template, new Rect(2, 2, 12, 14), new Scalar(1), Imgproc.FILLED);
            Imgproc.circle(template, new org.opencv.core.Point(8, 2), 3, new Scalar(0), Imgproc.FILLED);
            Mat destination = voidMask.submat(new Rect(31, 27, template.cols(), template.rows()));
            try {
                template.copyTo(destination);
            } finally {
                destination.release();
            }

            BoardSlotExtractionExperiment.TemplateFit fit =
                    BoardSlotExtractionExperiment.bestTemplateFit(voidMask, template);

            assertEquals(31, fit.x());
            assertEquals(27, fit.y());
            assertEquals(1, fit.iou(), 1e-6);
            assertTrue(fit.inside() > 0.99);
        } finally {
            voidMask.release();
            template.release();
        }
    }

    @Test
    void hybridUsesStrongPieceFitOnlyForSinglePieceSizedGaps() {
        Point[] gridPolygon = {
                new Point(20, 20), new Point(40, 20), new Point(40, 40), new Point(20, 40)
        };
        BoardPieceTracer.BoundaryTrace gridSlot = new BoardPieceTracer.BoundaryTrace(
                gridPolygon, new Rect(20, 20, 20, 20), 0.8);
        BoardSlotExtractionExperiment.Placement singleGapFit = new BoardSlotExtractionExperiment.Placement(
                "single", 1, new Rect(20, 20, 20, 20), 0, 0.9, 0.95, 0.9,
                new Point[] {new Point(0, 0), new Point(20, 0), new Point(20, 20), new Point(0, 20)});
        BoardSlotExtractionExperiment.Placement multiGapFit = new BoardSlotExtractionExperiment.Placement(
                "multi", 2, new Rect(20, 20, 20, 20), 0, 0.95, 0.98, 2.0,
                new Point[] {new Point(0, 0), new Point(20, 0), new Point(20, 20), new Point(0, 20)});

        BoardSlotExtractionExperiment.HybridResult result =
                BoardSlotExtractionExperiment.combineGridAndDirectFits(
                        java.util.List.of(gridSlot), java.util.List.of(singleGapFit, multiGapFit));

        assertEquals(1, result.refinedPlacements().size());
        assertEquals(1, result.replacedGridSlots());
        assertEquals(0, result.addedSlots());
        assertTrue(result.slots().get(0).directFit());
        assertEquals("single", result.refinedPlacements().get(0).pieceId());
    }

    @Test
    void hybridAddsStrongSingleGapFitWhenGridHasNoCandidate() {
        BoardSlotExtractionExperiment.Placement singleGapFit = new BoardSlotExtractionExperiment.Placement(
                "single", 1, new Rect(50, 40, 20, 20), 0, 0.9, 0.95, 0.9,
                new Point[] {new Point(0, 0), new Point(20, 0), new Point(20, 20), new Point(0, 20)});

        BoardSlotExtractionExperiment.HybridResult result =
                BoardSlotExtractionExperiment.combineGridAndDirectFits(
                        java.util.List.of(), java.util.List.of(singleGapFit));

        assertEquals(1, result.slots().size());
        assertEquals(1, result.refinedPlacements().size());
        assertEquals(0, result.replacedGridSlots());
        assertEquals(1, result.addedSlots());
        assertTrue(result.slots().get(0).directFit());
    }

    @Test
    void algorithmSelectorAcceptsNamedMethodsAndRejectsUnknownNames() {
        assertEquals(
                BoardSlotExtractionExperiment.SlotAlgorithm.HYBRID,
                BoardSlotExtractionExperiment.SlotAlgorithm.parse("hybrid"));
        assertThrows(IllegalArgumentException.class,
                () -> BoardSlotExtractionExperiment.SlotAlgorithm.parse("unknown"));
    }

}
