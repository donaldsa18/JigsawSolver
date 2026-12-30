package com.jigsaw.solver.image.internal.synthetic;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.SyntheticPuzzle.SceneVariant;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** Creates evaluator-side scene fixtures while keeping truth and image fingerprints aligned. */
public final class SceneVariantGenerator {
    private static final ObjectMapper JSON = new ObjectMapper();

    private SceneVariantGenerator() {
    }

    public static Path write(Path groundTruth, Path output, SceneVariant variant) throws IOException {
        Path sourceTruth = groundTruth.toAbsolutePath().normalize();
        Path sourceDirectory = sourceTruth.getParent();
        Path directory = output.toAbsolutePath().normalize();
        if (directory.equals(sourceDirectory)
                || (Files.exists(directory) && Files.isSameFile(directory, sourceDirectory))) {
            throw new IOException("Scene variant output must be separate from the source scene.");
        }
        JsonNode document = JSON.readTree(sourceTruth.toFile());
        if (!(document instanceof ObjectNode truth)
                || (truth.path("formatVersion").asInt() != 1 && truth.path("formatVersion").asInt() != 2)
                || !truth.path("photoFingerprint").isTextual()
                || truth.path("width").asInt() <= 0 || truth.path("height").asInt() <= 0) {
            throw new IOException("Invalid scene ground truth.");
        }
        Path sourceImage = sourceDirectory.resolve("scene.png");
        if (!truth.path("photoFingerprint").asText().equals(RunCache.fileFingerprint(sourceImage))) {
            throw new IOException("Scene image does not match the ground truth.");
        }
        Mat source = OpenCvImages.readColor(sourceImage);
        try {
            if (source.cols() != truth.path("width").asInt() || source.rows() != truth.path("height").asInt()) {
                throw new IOException("Scene dimensions do not match the photo.");
            }
            if (variant.scale() != 1) {
                scaleTruth(truth, variant.scale());
            }
            Files.createDirectories(directory);
            Path outputImage = directory.resolve("scene.png");
            if (variant == SceneVariant.ORIGINAL) {
                Files.copy(sourceImage, outputImage, StandardCopyOption.REPLACE_EXISTING);
            } else {
                Mat transformed = new Mat();
                try {
                    if (variant.scale() != 1) {
                        int width = Math.max(1, (int) Math.round(source.cols() * variant.scale()));
                        int height = Math.max(1, (int) Math.round(source.rows() * variant.scale()));
                        Imgproc.resize(source, transformed, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
                    } else {
                        source.convertTo(transformed, -1, variant.brightnessMultiplier(), variant.brightnessOffset());
                    }
                    OpenCvImages.writeImage(outputImage, transformed);
                } finally {
                    transformed.release();
                }
            }
            truth.put("photoFingerprint", RunCache.fileFingerprint(outputImage));
            Path outputTruth = directory.resolve("scene-ground-truth.json");
            JSON.writeValue(outputTruth.toFile(), truth);
            return outputTruth;
        } finally {
            source.release();
        }
    }

    private static void scaleTruth(ObjectNode truth, double scale) throws IOException {
        int sourceWidth = truth.path("width").asInt();
        int sourceHeight = truth.path("height").asInt();
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            throw new IOException("Invalid scene dimensions.");
        }
        int width = Math.max(1, (int) Math.round(sourceWidth * scale));
        int height = Math.max(1, (int) Math.round(sourceHeight * scale));
        double scaleX = (double) width / sourceWidth;
        double scaleY = (double) height / sourceHeight;
        for (String name : List.of("board", "reference", "loosePieceRegion")) {
            scalePoints(truth.path(name), scaleX, scaleY, width, height);
        }
        for (String group : List.of("loosePieces", "placedPieces")) {
            if (!truth.path(group).isArray()) {
                throw new IOException("Invalid scene piece outlines: " + group);
            }
            for (JsonNode outline : truth.path(group)) {
                scalePoints(outline.path("polygon"), scaleX, scaleY, width, height);
            }
        }
        scaleTransform(truth.path("planeToPhoto"), scaleX, scaleY);
        if (truth.path("formatVersion").asInt() == 2) {
            for (String name : List.of("paper", "boxBase", "table")) {
                scalePoints(truth.path(name), scaleX, scaleY, width, height);
            }
            scaleTransform(truth.path("boxTopToPhoto"), scaleX, scaleY);
        }
        truth.put("width", width);
        truth.put("height", height);
    }

    private static void scaleTransform(JsonNode transform, double scaleX, double scaleY) throws IOException {
        if (!transform.isArray() || transform.size() != 3
                || !(transform.get(0) instanceof ArrayNode rowX) || rowX.size() != 3
                || !(transform.get(1) instanceof ArrayNode rowY) || rowY.size() != 3) {
            throw new IOException("Invalid scene perspective transform.");
        }
        for (int column = 0; column < 3; column++) {
            if (!rowX.get(column).isNumber() || !rowY.get(column).isNumber()
                    || !Double.isFinite(rowX.get(column).asDouble())
                    || !Double.isFinite(rowY.get(column).asDouble())) {
                throw new IOException("Invalid scene perspective transform.");
            }
            rowX.set(column, JSON.getNodeFactory().numberNode(rowX.get(column).asDouble() * scaleX));
            rowY.set(column, JSON.getNodeFactory().numberNode(rowY.get(column).asDouble() * scaleY));
        }
    }

    private static void scalePoints(JsonNode points, double scaleX, double scaleY, int width, int height)
            throws IOException {
        if (!points.isArray() || points.size() < 3) {
            throw new IOException("Invalid scene polygon.");
        }
        for (JsonNode value : points) {
            if (!(value instanceof ObjectNode point) || !point.path("x").isIntegralNumber()
                    || !point.path("x").canConvertToInt() || !point.path("y").isIntegralNumber()
                    || !point.path("y").canConvertToInt()) {
                throw new IOException("Invalid scene polygon coordinates.");
            }
            int x = Math.max(0, Math.min(width - 1, (int) Math.round(point.path("x").asDouble() * scaleX)));
            int y = Math.max(0, Math.min(height - 1, (int) Math.round(point.path("y").asDouble() * scaleY)));
            point.put("x", x);
            point.put("y", y);
        }
    }
}
