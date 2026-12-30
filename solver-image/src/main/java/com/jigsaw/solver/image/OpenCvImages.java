package com.jigsaw.solver.image;

import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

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

    static void writeImage(Path path, Mat image) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        if (!Imgcodecs.imwrite(path.toAbsolutePath().toString(), image)) {
            throw new IOException("OpenCV could not write the image: " + path);
        }
    }
}
