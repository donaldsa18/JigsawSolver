package com.jigsaw.solver.image;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ManualRegionAnnotatorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void manualSelectionRequiresADesktop() {
        assumeTrue(java.awt.GraphicsEnvironment.isHeadless());
        Mat photo = new Mat(100, 120, CvType.CV_8UC3, new Scalar(10, 20, 30));
        try {
            assertThrows(java.io.IOException.class, () -> new ManualRegionAnnotator().select(photo));
        } finally {
            photo.release();
        }
    }

    @Test
    void writesReferenceBoardAndBoardExcludedImages(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(100, 120, CvType.CV_8UC3, new Scalar(10, 20, 30));
        try {
            new ManualRegionAnnotator().writeSelections(photo,
                    new ManualRegionAnnotator.Regions(
                            new Rect(10, 15, 30, 20),
                            List.of(
                                    new Point(60, 40),
                                    new Point(95, 40),
                                    new Point(95, 65),
                                    new Point(60, 65))),
                    outputDirectory);

            Mat reference = OpenCvImages.readColor(outputDirectory.resolve("reference-manual.jpg"));
            Mat board = OpenCvImages.readColor(outputDirectory.resolve("board-region.jpg"));
            Mat loosePieces = OpenCvImages.readColor(
                    outputDirectory.resolve("loose-pieces-excluding-board.jpg"));
            try {
                assertEquals(30, reference.cols());
                assertEquals(20, reference.rows());
                assertEquals(35, board.cols());
                assertEquals(25, board.rows());
                assertEquals(127, (int) loosePieces.get(50, 70)[0]);
                assertEquals(10, (int) loosePieces.get(10, 10)[0]);
                assertTrue(Files.isRegularFile(outputDirectory.resolve("manual-regions.jpg")));
            } finally {
                reference.release();
                board.release();
                loosePieces.release();
            }
        } finally {
            photo.release();
        }
    }
}
