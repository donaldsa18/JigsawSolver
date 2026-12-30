package com.jigsaw.solver.image;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

final class OpenCvImages {
    private static boolean loaded;

    private OpenCvImages() {
    }

    static synchronized void loadRuntime() {
        if (!loaded) {
            OpenCV.loadLocally();
            loaded = true;
        }
    }

    static Mat readColor(Path path) throws IOException {
        loadRuntime();
        if (!Files.isRegularFile(path)) {
            throw new IOException("Image file does not exist: " + path);
        }

        Mat image = Imgcodecs.imread(path.toAbsolutePath().toString(), Imgcodecs.IMREAD_COLOR);
        if (image.empty()) {
            image.release();
            throw new IOException("OpenCV could not read the image: " + path);
        }
        return image;
    }

    static Mat createPreview(Mat source) {
        double scale = Math.min(1, 1400.0 / Math.max(source.cols(), source.rows()));
        Mat preview = new Mat();
        Imgproc.resize(source, preview, new Size(source.cols() * scale, source.rows() * scale));
        return preview;
    }

    static JigsawImageService.AnnotationPreview selectionPreview(Mat source) throws IOException {
        Mat preview = createPreview(source);
        MatOfByte encoded = new MatOfByte();
        try {
            if (!Imgcodecs.imencode(".png", preview, encoded)) {
                throw new IOException("OpenCV could not encode the annotation preview.");
            }
            return new JigsawImageService.AnnotationPreview(encoded.toArray(), source.cols(), source.rows());
        } finally {
            encoded.release();
            preview.release();
        }
    }

    static void writeImage(Path path, Mat image) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        if (!Imgcodecs.imwrite(path.toAbsolutePath().toString(), image)) {
            throw new IOException("OpenCV could not write the image: " + path);
        }
    }
}
