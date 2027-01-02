package com.jigsaw.solver.image.internal.opencv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ServiceLoader;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.OpenCvRuntime;

public final class OpenCvImages {
    private static boolean loaded;

    private OpenCvImages() {
    }

    public static synchronized void loadRuntime() {
        if (!loaded) {
            try {
                Core.getBuildInformation();
            } catch (UnsatisfiedLinkError error) {
                OpenCvRuntime runtime = ServiceLoader.load(OpenCvRuntime.class).findFirst()
                        .orElseThrow(() -> new IllegalStateException(
                                "OpenCV is not loaded. Initialize the platform runtime or provide an OpenCvRuntime.",
                                error));
                runtime.load();
                Core.getBuildInformation();
            }
            loaded = true;
        }
    }

    public static Mat readColor(Path path) throws IOException {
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

    public static Mat createPreview(Mat source) {
        double scale = Math.min(1, 1400.0 / Math.max(source.cols(), source.rows()));
        Mat preview = new Mat();
        try {
            Imgproc.resize(source, preview, new Size(source.cols() * scale, source.rows() * scale));
            return preview;
        } catch (RuntimeException | Error exception) {
            preview.release();
            throw exception;
        }
    }

    public static JigsawImageService.AnnotationPreview selectionPreview(Mat source) throws IOException {
        Mat preview = createPreview(source);
        try {
            MatOfByte encoded = new MatOfByte();
            try {
                if (!Imgcodecs.imencode(".png", preview, encoded)) {
                    throw new IOException("OpenCV could not encode the annotation preview.");
                }
                return new JigsawImageService.AnnotationPreview(encoded.toArray(), source.cols(), source.rows());
            } finally {
                encoded.release();
            }
        } finally {
            preview.release();
        }
    }

    public static void writeImage(Path path, Mat image) throws IOException {
        Path absolutePath = path.toAbsolutePath();
        Path parent = absolutePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (!Imgcodecs.imwrite(absolutePath.toString(), image)) {
            throw new IOException("OpenCV could not write the image: " + path);
        }
    }
}
