package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.core.PieceMatch;
import com.jigsaw.solver.core.PuzzlePiece;
import org.opencv.core.Mat;
import org.opencv.core.Point;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class JigsawSolverCli {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private JigsawSolverCli() {
    }

    public static void main(String[] args) {
        int exitCode;
        try {
            exitCode = run(args);
        } catch (IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            printUsage();
            exitCode = 2;
        } catch (IOException exception) {
            System.err.println(exception.getMessage());
            exitCode = 1;
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    private static int run(String[] args) throws IOException {
        if (args.length == 0) {
            printUsage();
            return 2;
        }
        return switch (args[0]) {
            case "extract-reference" -> extractReference(args);
            case "analyze" -> analyze(args);
            case "annotate" -> annotate(args);
            case "label-pieces" -> labelPieces(args);
            case "evaluate-labels" -> evaluateLabels(args);
            default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
        };
    }

    private static int annotate(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("annotate expects a puzzle photo and an optional output folder");
        }
        Path photoPath = Path.of(args[1]);
        Path outputDirectory = args.length == 3 ? Path.of(args[2]) : Path.of("jigsaw-output");
        Mat photo = OpenCvImages.readColor(photoPath);
        try {
            DatasetAnnotationTool tool = new DatasetAnnotationTool();
            DatasetAnnotationTool.Annotations selection =
                    tool.annotate(photo, photoPath, outputDirectory);
            System.out.println("Selections submitted; detecting pieces and preparing annotation images...");
            System.out.flush();
            DatasetAnnotationTool.Annotations annotations = tool.process(photo, selection, outputDirectory);
            writeJson(outputDirectory.resolve("annotations.json"), annotations);
            String estimate = annotations.estimatedPieceSize() == null
                    ? "unknown" : annotations.estimatedPieceSize().width()
                    + "x" + annotations.estimatedPieceSize().height() + " rectified pixels";
            System.out.printf("Detected %d loose-piece candidates (estimated size: %s). Review %s%n",
                    annotations.pieceCandidates().size(),
                    estimate,
                    outputDirectory.resolve("annotations-preview.jpg").toAbsolutePath());
            return 0;
        } finally {
            photo.release();
        }
    }

    private static int labelPieces(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("label-pieces expects an annotation folder and optional output file");
        }
        Path annotationDirectory = Path.of(args[1]);
        Path reviewPath = args.length == 3
                ? Path.of(args[2]) : annotationDirectory.resolve("ground-truth.json");
        GroundTruthAnnotationTool.Review review =
                new GroundTruthAnnotationTool().annotate(annotationDirectory, reviewPath);
        long pending = review.outlines().stream()
                .filter(outline -> outline.status() == GroundTruthAnnotationTool.Status.PENDING)
                .count();
        System.out.printf("Saved %d reviewed outlines (%d pending) to %s%n",
                review.outlines().size(), pending, reviewPath.toAbsolutePath());
        return 0;
    }

    private static int evaluateLabels(String[] args) throws IOException {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException(
                    "evaluate-labels expects an annotation folder, optional ground-truth file, "
                            + "and optional metrics file");
        }
        Path annotationDirectory = Path.of(args[1]);
        Path reviewPath = args.length >= 3
                ? Path.of(args[2]) : annotationDirectory.resolve("ground-truth.json");
        Path metricsPath = args.length == 4
                ? Path.of(args[3]) : annotationDirectory.resolve("ground-truth-metrics.json");
        Path absoluteMetricsPath = metricsPath.toAbsolutePath().normalize();
        if (absoluteMetricsPath.equals(annotationDirectory.resolve("annotations.json").toAbsolutePath().normalize())
                || absoluteMetricsPath.equals(reviewPath.toAbsolutePath().normalize())) {
            throw new IOException("Metrics output must not overwrite an annotation input.");
        }
        DatasetAnnotationTool.Annotations annotations = JSON.readValue(
                annotationDirectory.resolve("annotations.json").toFile(),
                DatasetAnnotationTool.Annotations.class);
        GroundTruthAnnotationTool.Review review =
                JSON.readValue(reviewPath.toFile(), GroundTruthAnnotationTool.Review.class);
        Path expectedImage = annotationDirectory.resolve("loose-pieces-rectified.jpg")
                .toAbsolutePath().normalize();
        if (review == null || review.image() == null
                || !Path.of(review.image()).toAbsolutePath().normalize().equals(expectedImage)) {
            throw new IOException("Ground-truth labels do not match the selected annotation folder.");
        }
        GroundTruthEvaluator.Metrics metrics =
                new GroundTruthEvaluator().evaluate(review, annotations.pieceCandidates());
        writeJson(absoluteMetricsPath, metrics);
        System.out.printf(
                "OpenCV: precision %.3f, recall %.3f, F1 %.3f. Metrics: %s%n",
                metrics.precision(), metrics.recall(), metrics.f1(), absoluteMetricsPath);
        return 0;
    }

    private static int extractReference(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException("extract-reference expects a photo and an optional output folder");
        }
        Path photoPath = Path.of(args[1]);
        Path outputDirectory = args.length == 3 ? Path.of(args[2]) : Path.of("jigsaw-output");
        Mat photo = OpenCvImages.readColor(photoPath);
        try {
            List<ReferenceArtworkExtractor.Candidate> candidates =
                    new ReferenceArtworkExtractor().extract(photo, outputDirectory);
            ReferenceReport report = new ReferenceReport(
                    photoPath.toAbsolutePath().toString(),
                    photo.cols(),
                    photo.rows(),
                    "Candidates are ranked by quadrilateral geometry, not by artwork recognition.",
                    candidates);
            writeJson(outputDirectory.resolve("reference-candidates.json"), report);
            System.out.printf("Found %d reference candidates. Review %s%n",
                    candidates.size(), outputDirectory.resolve("reference-candidates.jpg").toAbsolutePath());
            return 0;
        } finally {
            photo.release();
        }
    }

    private static int analyze(String[] args) throws IOException {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException(
                    "analyze expects a puzzle photo, an optional reference image, 'auto' or 'manual', "
                            + "and an optional output folder");
        }
        Path photoPath = Path.of(args[1]);
        String referenceArgument = args.length >= 3 ? args[2] : "choose";
        Path outputDirectory = args.length == 4 ? Path.of(args[3]) : Path.of("jigsaw-output");
        Mat photo = OpenCvImages.readColor(photoPath);
        Mat reference = null;
        try {
            Path referencePath;
            boolean automaticReference = referenceArgument.equalsIgnoreCase("auto");
            boolean manualRegions = referenceArgument.equalsIgnoreCase("manual");
            Point[] excludedBoardCorners = null;
            if (manualRegions) {
                ManualRegionAnnotator annotator = new ManualRegionAnnotator();
                ManualRegionAnnotator.Regions regions = annotator.select(photo);
                annotator.writeSelections(photo, regions, outputDirectory);
                referencePath = outputDirectory.resolve("reference-manual.jpg");
                excludedBoardCorners = regions.boardCorners().toArray(Point[]::new);
            } else if (automaticReference) {
                Path candidateDirectory = outputDirectory.resolve("reference-candidates");
                List<ReferenceArtworkExtractor.Candidate> candidates =
                        new ReferenceArtworkExtractor().extract(photo, candidateDirectory);
                if (candidates.isEmpty()) {
                    throw new IOException("No reference-image candidates were found; provide a reference image explicitly.");
                }
                referencePath = candidateDirectory.resolve(candidates.get(0).image());
            } else if (referenceArgument.equalsIgnoreCase("choose")) {
                referencePath = ReferenceImageChooser.choose();
            } else {
                referencePath = Path.of(referenceArgument);
            }
            reference = OpenCvImages.readColor(referencePath);

            List<PieceCandidate> pieces = manualRegions
                    ? new PieceDetector().detect(photo, excludedBoardCorners)
                    : new PieceDetector().detect(photo);
            try {
                List<PieceMatch> matches = new PieceMatcher().match(photo, reference, pieces);
                Mat preview = new GuidanceRenderer().render(photo, reference, pieces, matches);
                try {
                    OpenCvImages.writeImage(outputDirectory.resolve("guidance-preview.jpg"), preview);
                } finally {
                    preview.release();
                }

                List<PuzzlePiece> detectedPieces = pieces.stream().map(PieceCandidate::piece).toList();
                SolveReport report = new SolveReport(
                        photoPath.toAbsolutePath().toString(),
                        referencePath.toAbsolutePath().toString(),
                        photo.cols(),
                        photo.rows(),
                        reference.cols(),
                        reference.rows(),
                        detectedPieces,
                        matches,
                        pieces.size() - matches.size(),
                        automaticReference,
                        manualRegions,
                        excludedBoardCorners == null ? null : java.util.Arrays.stream(excludedBoardCorners)
                                .map(point -> new RegionPoint((int) Math.round(point.x), (int) Math.round(point.y)))
                                .toList(),
                        "Only matches with at least eight geometrically consistent image features are suggested. "
                                + "The photo-side loose pieces must show their printed faces.");
                writeJson(outputDirectory.resolve("matches.json"), report);
                System.out.printf("Detected %d piece candidates and %d image matches. Review %s%n",
                        pieces.size(), matches.size(), outputDirectory.resolve("guidance-preview.jpg").toAbsolutePath());
                return 0;
            } finally {
                pieces.forEach(PieceCandidate::close);
            }
        } finally {
            photo.release();
            if (reference != null) {
                reference.release();
            }
        }
    }

    private static void writeJson(Path path, Object report) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        JSON.writeValue(path.toFile(), report);
    }

    private static void printUsage() {
        System.err.println("""
                Usage:
                  java -jar jigsaw-solver.jar extract-reference <photo> [output-folder]
                  java -jar jigsaw-solver.jar analyze <photo> [reference-image|choose|auto|manual] [output-folder]
                  java -jar jigsaw-solver.jar annotate <photo> [output-folder]
                  java -jar jigsaw-solver.jar label-pieces <annotation-folder> [ground-truth.json]
                  java -jar jigsaw-solver.jar evaluate-labels <annotation-folder> [ground-truth.json] [metrics.json]
                """);
    }

    private record ReferenceReport(
            String sourceImage,
            int imageWidth,
            int imageHeight,
            String note,
            List<ReferenceArtworkExtractor.Candidate> candidates) {
    }

    private record SolveReport(
            String photo,
            String referenceImage,
            int photoWidth,
            int photoHeight,
            int referenceWidth,
            int referenceHeight,
            List<PuzzlePiece> detectedPieces,
            List<PieceMatch> suggestions,
            int piecesWithoutVisualMatch,
            boolean automaticReference,
            boolean manualRegions,
            List<RegionPoint> excludedBoardRegion,
            String note) {
    }

    private record RegionPoint(int x, int y) {
    }
}
