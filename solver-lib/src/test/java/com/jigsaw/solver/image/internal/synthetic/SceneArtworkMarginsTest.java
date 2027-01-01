package com.jigsaw.solver.image.internal.synthetic;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;

import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneArtworkMarginsTest {
    @BeforeAll
    static void loadRuntime() {
        OpenCV.loadLocally();
    }

    @Test
    void preparedArtworkKeepsItsRecordedCropAndNeverUpscales(@TempDir Path directory) throws Exception {
        Mat source = new Mat(128, 128, CvType.CV_8UC3, Scalar.all(0));
        Mat content = source.submat(new Rect(0, 4, 128, 120));
        Mat scene = null;
        try {
            content.setTo(Scalar.all(100));
            Path artwork = directory.resolve("prepared.png");
            assertTrue(Imgcodecs.imwrite(artwork.toString(), source));
            scene = SyntheticScene.sceneReference(artwork, 128, 128, true);
            assertEquals(0, scene.get(0, 0)[0]);
            assertEquals(100, scene.get(8, 8)[0]);
            assertThrows(IOException.class, () -> SyntheticScene.sceneReference(artwork, 129, 129, true));
        } finally {
            source.release();
            content.release();
            if (scene != null) {
                scene.release();
            }
        }
    }

    @Test
    void removesNarrowUniformBlackScanBarsWithoutChangingSource() {
        Mat source = new Mat(100, 160, CvType.CV_8UC3, Scalar.all(0));
        Mat content = source.submat(new Rect(0, 3, 160, 94));
        Mat cropped = null;
        try {
            content.setTo(new Scalar(80, 100, 120));
            cropped = SceneArtworkMargins.crop(source);
            assertEquals(94, cropped.rows());
            assertEquals(160, cropped.cols());
            assertEquals(100, source.rows());
            assertEquals(80, cropped.get(0, 0)[0]);
        } finally {
            source.release();
            content.release();
            if (cropped != null) {
                cropped.release();
            }
        }
    }

    @Test
    void retainsUniformDarkArtworkAndWideDarkComposition() {
        Mat source = new Mat(100, 160, CvType.CV_8UC3, Scalar.all(4));
        Mat center = source.submat(new Rect(30, 30, 100, 40));
        Mat cropped = null;
        try {
            cropped = SceneArtworkMargins.crop(source);
            assertEquals(source.size(), cropped.size());
            cropped.release();
            cropped = null;
            center.setTo(Scalar.all(100));
            cropped = SceneArtworkMargins.crop(source);
            assertEquals(source.size(), cropped.size());
        } finally {
            source.release();
            center.release();
            if (cropped != null) {
                cropped.release();
            }
        }
    }

    @Test
    void toleratesSmallJpegArtifactsAndSlantedScanEdges() {
        Mat source = new Mat(200, 160, CvType.CV_8UC3, Scalar.all(100));
        Mat border = source.submat(new Rect(0, 0, 160, 3));
        Mat transition = source.submat(new Rect(0, 3, 80, 1));
        Mat cropped = null;
        try {
            border.setTo(Scalar.all(8));
            source.put(0, 0, new byte[]{50, 50, 50});
            transition.setTo(Scalar.all(8));
            cropped = SceneArtworkMargins.crop(source);
            assertEquals(196, cropped.rows());
            assertEquals(100, cropped.get(0, 0)[0]);
        } finally {
            source.release();
            border.release();
            transition.release();
            if (cropped != null) {
                cropped.release();
            }
        }
    }

    @Test
    void sceneAndCleanPieceArtworkUseTheSameTrimmedImage(@TempDir Path directory) throws Exception {
        Mat source = new Mat(256, 256, CvType.CV_8UC3, Scalar.all(0));
        Mat content = source.submat(new Rect(0, 8, 256, 240));
        Mat scene = null;
        Mat clean = null;
        try {
            content.setTo(new Scalar(80, 100, 120));
            Path artwork = directory.resolve("art.png");
            assertTrue(Imgcodecs.imwrite(artwork.toString(), source));
            Path output = directory.resolve("puzzle");
            SyntheticPuzzle.generate(output,
                    new SyntheticPuzzle.Options(2, 2, 42, artwork, 50, true,
                            SyntheticPuzzle.CutStyle.CLASSIC, 0.1));
            var artifacts = SyntheticPuzzle.readGenerated(output).annotationArtifacts();
            clean = Imgcodecs.imread(output.resolve(artifacts).resolve("reference.png").toString());
            scene = SyntheticScene.sceneReference(artwork, 256, 256);
            assertEquals(80, clean.get(0, 0)[0]);
            assertEquals(clean.get(0, 0)[0], scene.get(0, 0)[0]);
            assertEquals(clean.get(clean.rows() - 1, 0)[0], scene.get(scene.rows() - 1, 0)[0]);
            assertEquals(0, source.get(0, 0)[0]);
        } finally {
            source.release();
            content.release();
            if (scene != null) {
                scene.release();
            }
            if (clean != null) {
                clean.release();
            }
        }
    }
}
