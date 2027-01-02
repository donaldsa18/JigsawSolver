package com.jigsaw.solver.image.internal.board;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GridOccupancyTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void keepsOccludedCellUnknownWithoutHidingItsVisibleNeighbor() {
        Mat foreground = new Mat(40, 80, CvType.CV_8UC1, new Scalar(255));
        Mat occlusion = Mat.zeros(foreground.size(), CvType.CV_8UC1);
        try {
            occlusion.submat(new Rect(10, 10, 20, 20)).setTo(new Scalar(255));

            var cells = GridOccupancy.classify(foreground, occlusion, 2, 1);

            assertEquals(GridOccupancy.State.UNCERTAIN, cells.get(0).state());
            assertEquals(GridOccupancy.State.OCCUPIED, cells.get(1).state());
        } finally {
            foreground.release();
            occlusion.release();
        }
    }
}
