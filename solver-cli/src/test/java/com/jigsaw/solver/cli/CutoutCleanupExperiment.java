package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.internal.detection.TrimapPieceBoundaryRefiner;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

public final class CutoutCleanupExperiment {
    private static final int PADDING = 8;
    private static final double MAXIMUM_REMOVED_FRACTION = 0.015;

    private CutoutCleanupExperiment() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2) {
            throw new IllegalArgumentException(
                    "Usage: CutoutCleanupExperiment <annotation-folder> <new-output-folder>");
        }
        run(Path.of(args[0]), Path.of(args[1]));
    }

    static void run(Path input, Path output) throws IOException {
        if (Files.exists(output)) {
            throw new IOException("Comparison output already exists: " + output);
        }
        if (output.toAbsolutePath().normalize().startsWith(input.toAbsolutePath().normalize())) {
            throw new IOException("Comparison output must be outside the source dataset: " + output);
        }
        ObjectMapper mapper = new ObjectMapper();
        JsonNode annotations = mapper.readTree(input.resolve("annotations.json").toFile());
        JsonNode transform = required(required(annotations, "coordinateMetadata"), "photoToWorkspace");
        JsonNode candidates = required(annotations, "pieceCandidates");
        if (!candidates.isArray()) {
            throw new IOException("pieceCandidates must be an array");
        }
        Path photoPath = Path.of(required(annotations, "photo").asText());
        if (!photoPath.isAbsolute()) {
            photoPath = input.resolve(photoPath);
        }
        Path artifacts = input.resolve(required(annotations, "artifactDirectory").asText())
                .toAbsolutePath().normalize();
        OpenCV.loadLocally();
        Mat photo = Imgcodecs.imread(photoPath.toString(), Imgcodecs.IMREAD_COLOR);
        Mat photoToWorkspace = new Mat();
        try {
            if (photo.empty()) {
                throw new IOException("Cannot read source photograph: " + photoPath);
            }
            validateDimensions(transform, photo.cols(), photo.rows());
            readMatrix(transform, photoToWorkspace);
            Files.createDirectories(output.resolve("before"));
            Files.createDirectories(output.resolve("after"));
            List<PieceResult> results = new ArrayList<>();
            Set<String> ids = new HashSet<>();
            for (JsonNode candidate : candidates) {
                String id = required(candidate, "id").asText();
                if (!id.matches("[A-Za-z0-9][A-Za-z0-9._-]*") || !ids.add(id)) {
                    throw new IOException("Invalid or duplicate piece ID: " + id);
                }
                Path image = artifacts.resolve(required(candidate, "imageFile").asText()).normalize();
                if (!image.startsWith(artifacts)) {
                    throw new IOException("Cutout is outside its annotation run: " + image);
                }
                results.add(processPiece(photo, photoToWorkspace, candidate, image, output, id));
            }
            mapper.writerWithDefaultPrettyPrinter().writeValue(output.resolve("cleanup-report.json").toFile(),
                    new Report("experimental",
                            "Independent cutouts only; annotate and solve are unchanged. Review before adoption.",
                            2, 1, MAXIMUM_REMOVED_FRACTION, results));
            System.out.println("Experimental cutouts: " + output + "; changed "
                    + results.stream().filter(PieceResult::changed).count() + "/" + results.size());
        } finally {
            photoToWorkspace.release();
            photo.release();
        }
    }

    private static PieceResult processPiece(Mat photo, Mat photoToWorkspace, JsonNode candidate,
            Path image, Path output, String id) throws IOException {
        List<Mat> owned = new ArrayList<>();
        List<Mat> channels = new ArrayList<>();
        try {
            Mat original = track(owned, Imgcodecs.imread(image.toString(), Imgcodecs.IMREAD_UNCHANGED));
            if (original.empty() || original.type() != CvType.CV_8UC4) {
                throw new IOException("Expected a transparent 8-bit cutout: " + image);
            }
            JsonNode transform = required(candidate, "canonicalToWorkspace");
            validateDimensions(transform, original.cols(), original.rows());
            Mat canonicalToWorkspace = track(owned, new Mat());
            readMatrix(transform, canonicalToWorkspace);
            Mat workspaceToCanonical = track(owned, new Mat());
            if (Core.invert(canonicalToWorkspace, workspaceToCanonical) == 0) {
                throw new IOException("Cannot invert canonical transform: " + id);
            }
            Mat empty = track(owned, new Mat());
            Mat photoToCanonical = track(owned, new Mat());
            Core.gemm(workspaceToCanonical, photoToWorkspace, 1, empty, 0, photoToCanonical);
            Mat padding = track(owned, Mat.eye(3, 3, CvType.CV_64F));
            padding.put(0, 2, PADDING);
            padding.put(1, 2, PADDING);
            Mat photoToPatch = track(owned, new Mat());
            Core.gemm(padding, photoToCanonical, 1, empty, 0, photoToPatch);
            Mat bgr = track(owned, new Mat());
            Imgproc.warpPerspective(photo, bgr, photoToPatch,
                    new Size(original.cols() + 2 * PADDING, original.rows() + 2 * PADDING),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar.all(0));
            Core.split(original, channels);
            Mat colors = track(owned, new Mat());
            Core.merge(channels.subList(0, 3), colors);
            Mat support = track(owned, new Mat());
            Core.compare(channels.get(3), Scalar.all(0), support, Core.CMP_GT);
            Rect center = new Rect(PADDING, PADDING, original.cols(), original.rows());
            Mat contextCenter = track(owned, bgr.submat(center));
            colors.copyTo(contextCenter, support);
            Mat paddedAlpha = track(owned, new Mat());
            Core.copyMakeBorder(channels.get(3), paddedAlpha, PADDING, PADDING, PADDING, PADDING,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            double mass = Core.sumElems(paddedAlpha).val[0];
            if (mass <= 0) {
                throw new IOException("Cutout has no foreground alpha: " + id);
            }
            // The experiment owns its JVM; reset each trial rather than relying on previous native calls.
            Core.setRNGSeed(0);
            long started = System.nanoTime();
            Mat refined = track(owned, TrimapPieceBoundaryRefiner.refine(
                    bgr, paddedAlpha, 2, 1, MAXIMUM_REMOVED_FRACTION));
            double milliseconds = (System.nanoTime() - started) / 1_000_000.0;
            double removedFraction = (mass - Core.sumElems(refined).val[0]) / mass;
            boolean changed = Core.norm(paddedAlpha, refined, Core.NORM_INF) > 0;
            Mat refinedCenter = track(owned, refined.submat(center));
            channels.get(3).release();
            channels.set(3, refinedCenter.clone());
            Mat corrected = track(owned, new Mat());
            Core.merge(channels, corrected);
            Files.copy(image, output.resolve("before").resolve(id + ".png"));
            OpenCvImages.writeImage(output.resolve("after").resolve(id + ".png"), corrected);
            return new PieceResult(id, changed, removedFraction, milliseconds,
                    changed
                            ? "Accepted within mass and component guards"
                            : "Unchanged: ambiguous evidence, guard rejection, or no removable pixels");
        } finally {
            channels.forEach(Mat::release);
            owned.forEach(Mat::release);
        }
    }

    private static JsonNode required(JsonNode parent, String name) throws IOException {
        JsonNode node = parent.get(name);
        if (node == null || node.isNull()) {
            throw new IOException("Missing required annotation field: " + name);
        }
        return node;
    }

    private static void validateDimensions(JsonNode transform, int width, int height) throws IOException {
        if (required(transform, "sourceWidth").asInt() != width
                || required(transform, "sourceHeight").asInt() != height) {
            throw new IOException("Coordinate transform dimensions do not match the source image");
        }
    }

    private static void readMatrix(JsonNode transform, Mat matrix) throws IOException {
        JsonNode values = required(transform, "matrix");
        if (!values.isArray() || values.size() != 9) {
            throw new IOException("Coordinate transform must contain nine matrix values");
        }
        double[] elements = new double[9];
        for (int index = 0; index < elements.length; index++) {
            if (!values.get(index).isNumber() || !Double.isFinite(values.get(index).doubleValue())) {
                throw new IOException("Coordinate transform contains an invalid number");
            }
            elements[index] = values.get(index).doubleValue();
        }
        matrix.create(3, 3, CvType.CV_64F);
        matrix.put(0, 0, elements);
    }

    private static Mat track(List<Mat> owned, Mat mat) {
        owned.add(mat);
        return mat;
    }

    public record PieceResult(String id, boolean changed, double removedAlphaFraction, double milliseconds,
            String decision) {
    }

    public record Report(String status, String notice, int bandRadius, int iterations, double maximumRemovedFraction,
            List<PieceResult> pieces) {
        public Report {
            pieces = List.copyOf(pieces);
        }
    }
}
