package com.jigsaw.solver.image.internal.synthetic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.SyntheticPuzzle.Pixel;
import com.jigsaw.solver.image.SyntheticPuzzle.Placement;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneArtworkTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void retainsFineArtworkDetailInReferenceAndRotatedPiece(@TempDir Path directory) throws Exception {
        Mat source = new Mat(512, 512, CvType.CV_8UC3);
        for (int x = 0; x < source.cols(); x++) {
            Mat column = source.col(x);
            column.setTo(Scalar.all((x / 2 % 2) * 255));
            column.release();
        }
        Path artwork = directory.resolve("art.png");
        assertTrue(Imgcodecs.imwrite(artwork.toString(), source));
        Mat reference = SyntheticScene.sceneReference(artwork, 384, 384);
        Mat low = new Mat();
        Mat enlarged = new Mat();
        Mat originalPiece = new Mat(160, 160, CvType.CV_8UC4, new Scalar(128, 128, 128, 255));
        Files.createDirectory(directory.resolve("pieces"));
        assertTrue(Imgcodecs.imwrite(directory.resolve("pieces").resolve("p.png").toString(), originalPiece));
        var placement = new Placement("s", "p", 90, 0, 0,
                List.of(new Pixel(0, 0), new Pixel(63, 0), new Pixel(63, 63), new Pixel(0, 63)));
        Mat piece = null;
        try {
            Imgproc.resize(source, low, new Size(128, 128), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(low, enlarged, reference.size(), 0, 0, Imgproc.INTER_LINEAR);
            assertTrue(lineRange(reference, true, 192, 150, 210) > 100);
            assertTrue(lineRange(enlarged, true, 192, 150, 210) < 5);
            piece = SyntheticScene.scenePiece(directory, placement, reference, 3);
            assertTrue(lineRange(piece, false, 240, 210, 270) > 100);
            assertTrue(lineRange(piece, true, 240, 210, 270) < 5);
        } finally {
            source.release();
            reference.release();
            low.release();
            enlarged.release();
            originalPiece.release();
            if (piece != null) {
                piece.release();
            }
        }
    }

    @Test
    void warnsButKeepsRenderingWhenArtworkIsTooSmall(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("small.png");
        Mat source = new Mat(16, 16, CvType.CV_8UC3, Scalar.all(100));
        assertTrue(Imgcodecs.imwrite(artwork.toString(), source));
        source.release();
        Logger logger = Logger.getLogger(SyntheticScene.class.getName());
        List<String> messages = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                messages.add(record.getMessage());
            }
            @Override
            public void flush() {
            }
            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            Mat reference = SyntheticScene.sceneReference(artwork, 128, 128);
            try {
                assertEquals(128, reference.cols());
                assertEquals(128, reference.rows());
                assertTrue(messages.stream().anyMatch(message -> message.contains("smaller than the rendering plane")));
            } finally {
                reference.release();
            }
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    void generatesSceneFromExtremelyNarrowArtwork(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("narrow.png");
        Mat source = new Mat(16, 1, CvType.CV_8UC3, Scalar.all(100));
        try {
            assertTrue(Imgcodecs.imwrite(artwork.toString(), source));
        } finally {
            source.release();
        }
        Path output = directory.resolve("scene");
        SyntheticPuzzle.generate(output, new SyntheticPuzzle.Options(2, 2, 42, artwork, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 0.1));
        Path artifacts = output.resolve(SyntheticPuzzle.readGenerated(output).annotationArtifacts());
        assertTrue(Files.isRegularFile(artifacts.resolve("scene.png")));
    }

    private static double lineRange(Mat image, boolean horizontal, int fixed, int start, int end) {
        double minimum = 255;
        double maximum = 0;
        for (int position = start; position < end; position++) {
            double value = image.get(horizontal ? fixed : position, horizontal ? position : fixed)[0];
            minimum = Math.min(minimum, value);
            maximum = Math.max(maximum, value);
        }
        return maximum - minimum;
    }
}
