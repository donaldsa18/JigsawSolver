package com.jigsaw.solver.image.internal.reference;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReferenceArtworkExtractorTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void extractsAndWritesRectifiedArtworkCandidates(@TempDir Path outputDirectory) throws Exception {
        Mat photo = new Mat(600, 800, CvType.CV_8UC3, new Scalar(20, 25, 30));
        try {
            Imgproc.rectangle(photo, new Point(180, 150), new Point(530, 430),
                    new Scalar(240, 240, 240), Imgproc.FILLED);

            List<ReferenceArtworkExtractor.Candidate> candidates = new ReferenceArtworkExtractor().extract(photo,
                    outputDirectory);

            assertFalse(candidates.isEmpty());
            assertTrue(Files.isRegularFile(outputDirectory.resolve(candidates.get(0).image())));
            assertTrue(Files.isRegularFile(outputDirectory.resolve("reference-candidates.jpg")));
        } finally {
            photo.release();
        }
    }

    @Test
    void returnsNoCandidatesForAnImageWithoutQuadrilateralEdges(@TempDir Path outputDirectory) throws Exception {
        Mat photo = Mat.zeros(480, 640, CvType.CV_8UC3);
        try {
            assertTrue(new ReferenceArtworkExtractor().extract(photo, outputDirectory).isEmpty());
            assertTrue(Files.isRegularFile(outputDirectory.resolve("reference-candidates.jpg")));
        } finally {
            photo.release();
        }
    }
}
