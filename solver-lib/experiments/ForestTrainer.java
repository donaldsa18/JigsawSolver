package com.jigsaw.solver.image.internal.detection;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.TermCriteria;
import org.opencv.imgproc.Imgproc;
import org.opencv.ml.Ml;
import org.opencv.ml.RTrees;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;

/** Rebuilds the checkpoint exclusively from separately generated training scenes. */
public final class ForestTrainer {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int FEATURES = 6;
    private static final int SAMPLES_PER_CLASS = 3000;
    private static final int MAX_SCENES = 32;

    private final List<float[]> samples = new ArrayList<>();
    private final List<Integer> classes = new ArrayList<>();
    private final Set<String> fingerprints = new HashSet<>();
    private final List<String> truthFingerprints = new ArrayList<>();
    private final Random random = new Random(712367);

    private ForestTrainer() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || args.length > MAX_SCENES + 1) {
            throw new IllegalArgumentException("Usage: ForestTrainer model.xml truth1.json truth2.json [...]");
        }
        OpenCvImages.loadRuntime();
        ForestTrainer trainer = new ForestTrainer();
        for (int i = 1; i < args.length; i++) {
            trainer.addScene(Path.of(args[i]));
        }
        trainer.save(Path.of(args[0]));
    }

    private void addScene(Path path) throws IOException {
        JsonNode truth = JSON.readTree(path.toFile());
        Path photoPath = path.toAbsolutePath().normalize().getParent().resolve("scene.png");
        String fingerprint = RunCache.fileFingerprint(photoPath);
        if (!fingerprint.equals(truth.path("photoFingerprint").asText()) || !fingerprints.add(fingerprint)) {
            throw new IOException("Training scene fingerprint mismatch or duplicate: " + path);
        }
        truthFingerprints.add(RunCache.fileFingerprint(path));
        Mat photo = OpenCvImages.readColor(photoPath);
        Mat image = RefinedForestDetector.scaled(photo);
        Mat labels = Mat.zeros(image.size(), CvType.CV_8UC1);
        Mat allowed = Mat.zeros(image.size(), CvType.CV_8UC1);
        try {
            if (photo.cols() != truth.path("width").asInt() || photo.rows() != truth.path("height").asInt()) {
                throw new IOException("Training scene dimensions disagree: " + path);
            }
            fill(allowed, truth.path("loosePieceRegion"), photo, 255);
            fill(allowed, truth.path("board"), photo, 0);
            fill(allowed, truth.path("reference"), photo, 0);
            JsonNode pieces = truth.path("loosePieces");
            if (!pieces.isArray()) {
                throw new IOException("Missing loose-piece polygons: " + path);
            }
            for (JsonNode piece : pieces) {
                fill(labels, piece.path("polygon"), photo, 255);
            }
            byte[] labelBytes = new byte[(int) labels.total()];
            byte[] allowedBytes = new byte[labelBytes.length];
            labels.get(0, 0, labelBytes);
            allowed.get(0, 0, allowedBytes);
            byte[] features = RefinedForestDetector.features(image);
            for (int cls = 0; cls <= 1; cls++) {
                sampleClass(path, cls, labelBytes, allowedBytes, features);
            }
        } finally {
            photo.release();
            image.release();
            labels.release();
            allowed.release();
        }
    }

    private void sampleClass(Path path, int cls, byte[] labels, byte[] allowed, byte[] features)
            throws IOException {
        List<Integer> selected = new ArrayList<>();
        int seen = 0;
        for (int i = 0; i < labels.length; i++) {
            if (allowed[i] == 0 || (labels[i] == 0 ? 0 : 1) != cls) {
                continue;
            }
            seen++;
            if (selected.size() < SAMPLES_PER_CLASS) {
                selected.add(i);
            } else {
                int replacement = random.nextInt(seen);
                if (replacement < SAMPLES_PER_CLASS) {
                    selected.set(replacement, i);
                }
            }
        }
        if (selected.isEmpty()) {
            throw new IOException("Training scene lacks class " + cls + ": " + path);
        }
        for (int index : selected) {
            float[] row = new float[FEATURES];
            for (int feature = 0; feature < FEATURES; feature++) {
                row[feature] = features[index * FEATURES + feature] & 255;
            }
            samples.add(row);
            classes.add(cls);
        }
    }

    private void save(Path modelPath) throws IOException {
        Mat data = new Mat(samples.size(), FEATURES, CvType.CV_32F);
        Mat response = new Mat(samples.size(), 1, CvType.CV_32S);
        RTrees trees = RTrees.create();
        try {
            for (int i = 0; i < samples.size(); i++) {
                data.put(i, 0, samples.get(i));
                response.put(i, 0, classes.get(i));
            }
            Core.setRNGSeed(712367);
            trees.setMaxDepth(12);
            trees.setMinSampleCount(10);
            trees.setTermCriteria(new TermCriteria(TermCriteria.MAX_ITER, 40, 0));
            if (!trees.train(data, Ml.ROW_SAMPLE, response)) {
                throw new IOException("RTrees training failed.");
            }
            trees.save(modelPath.toString());
            var manifest = JSON.createObjectNode();
            manifest.put("format", 1);
            manifest.put("modelFingerprint", RunCache.fileFingerprint(modelPath));
            var scenes = manifest.putArray("trainingFingerprints");
            fingerprints.stream().sorted().forEach(scenes::add);
            var truths = manifest.putArray("trainingTruthFingerprints");
            truthFingerprints.stream().sorted().forEach(truths::add);
            JSON.writerWithDefaultPrettyPrinter().writeValue(
                    modelPath.resolveSibling(modelPath.getFileName() + ".json").toFile(), manifest);
        } finally {
            data.release();
            response.release();
            trees.clear();
        }
    }

    private static void fill(Mat mask, JsonNode polygon, Mat original, int value) throws IOException {
        if (!polygon.isArray() || polygon.size() < 3) {
            throw new IOException("Invalid training polygon.");
        }
        List<Point> points = new ArrayList<>();
        for (JsonNode point : polygon) {
            int x = point.path("x").asInt(-1);
            int y = point.path("y").asInt(-1);
            if (x < 0 || x >= original.cols() || y < 0 || y >= original.rows()) {
                throw new IOException("Training polygon outside scene.");
            }
            points.add(new Point((double) x * mask.cols() / original.cols(),
                    (double) y * mask.rows() / original.rows()));
        }
        MatOfPoint contour = new MatOfPoint(points.toArray(Point[]::new));
        try {
            Imgproc.fillPoly(mask, List.of(contour), new Scalar(value));
        } finally {
            contour.release();
        }
    }
}
