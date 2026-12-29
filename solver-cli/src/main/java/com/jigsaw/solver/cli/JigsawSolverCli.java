package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.core.PieceMatch;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.core.NormalizedBounds;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    static int run(String[] args) throws IOException {
        if (args.length == 0) {
            printUsage();
            return 2;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("help")
                || args[0].equalsIgnoreCase("--help") || args[0].equalsIgnoreCase("-h"))) {
            printUsage();
            return 0;
        }
        return switch (args[0]) {
            case "help", "--help", "-h" -> {
                printUsage();
                yield 0;
            }
            case "extract-reference" -> extractReference(args);
            case "analyze" -> analyze(args);
            case "solve" -> solve(args);
            case "annotate" -> annotate(args);
            case "label-pieces" -> labelPieces(args);
            case "evaluate-labels" -> evaluateLabels(args);
            default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
        };
    }

    private static int annotate(String[] args) throws IOException {
        if (args.length < 2 || args.length > 4) {
            throw new IllegalArgumentException(
                    "annotate expects a puzzle photo, an optional output folder, and optional -silent");
        }
        Path photoPath = Path.of(args[1]);
        Path outputDirectory = Path.of("jigsaw-output");
        boolean outputDirectorySpecified = false;
        boolean silent = false;
        for (int index = 2; index < args.length; index++) {
            if (args[index].equals("-silent")) {
                if (silent) {
                    throw new IllegalArgumentException("annotate accepts -silent only once");
                }
                silent = true;
            } else if (args[index].startsWith("-")) {
                throw new IllegalArgumentException("Unknown annotate option: " + args[index]);
            } else if (outputDirectorySpecified) {
                throw new IllegalArgumentException("annotate accepts only one output folder");
            } else {
                outputDirectory = Path.of(args[index]);
                outputDirectorySpecified = true;
            }
        }
        Mat photo = OpenCvImages.readColor(photoPath);
        try {
            DatasetAnnotationTool tool = new DatasetAnnotationTool();
            DatasetAnnotationTool.Annotations selection = silent
                    ? tool.annotateSavedRegions(photo, photoPath, outputDirectory)
                    : tool.annotate(photo, photoPath, outputDirectory);
            System.out.println(silent
                    ? "Using saved selections; detecting pieces and preparing annotation images..."
                    : "Selections submitted; detecting pieces and preparing annotation images...");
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

    private static int solve(String[] args) throws IOException {
        if (args.length < 2 || args.length > 3) {
            throw new IllegalArgumentException(
                    "solve expects an annotation folder and an optional reference-image path or 'choose'");
        }
        Path annotationDirectory = Path.of(args[1]).toAbsolutePath().normalize();
        Path annotationsPath = annotationDirectory.resolve("annotations.json");
        DatasetAnnotationTool.Annotations annotations = JSON.readValue(
                annotationsPath.toFile(), DatasetAnnotationTool.Annotations.class);
        if (annotations == null || annotations.pieceCandidates() == null) {
            throw new IOException("Annotation file contains no piece candidate list: " + annotationsPath);
        }

        Path workspacePath = annotationDirectory.resolve("loose-pieces-rectified.jpg");
        Path referencePath = args.length == 2
                ? annotationDirectory.resolve("reference-image.jpg")
                : args[2].equalsIgnoreCase("choose")
                        ? ReferenceImageChooser.choose()
                        : Path.of(args[2]);
        Mat workspace = OpenCvImages.readColor(workspacePath);
        Mat reference = null;
        List<PieceCandidate> pieces = new ArrayList<>();
        Map<String, Mat> canonicalPieces = new HashMap<>();
        try {
            reference = OpenCvImages.readColor(referencePath);
            pieces.addAll(createCandidates(annotations, workspace));
            loadCanonicalPieceImages(annotations, annotationDirectory, canonicalPieces);

            List<PieceMatch> matches = new PieceMatcher().match(
                    workspace, reference, pieces, canonicalPieces);
            Mat preview = new GuidanceRenderer().render(workspace, reference, pieces, matches);
            try {
                OpenCvImages.writeImage(annotationDirectory.resolve("guidance-preview.jpg"), preview);
            } finally {
                preview.release();
            }

            SolveReport report = new SolveReport(
                    workspacePath.toAbsolutePath().toString(),
                    referencePath.toAbsolutePath().toString(),
                    workspace.cols(),
                    workspace.rows(),
                    reference.cols(),
                    reference.rows(),
                    pieces.stream().map(PieceCandidate::piece).toList(),
                    matches,
                    pieces.size() - matches.size(),
                    false,
                    false,
                    null,
                    "Suggestions reuse saved annotations and canonical piece cutouts. "
                            + "Only matches supported by consistent image features are reported.");
            writeJson(annotationDirectory.resolve("matches.json"), report);
            writeBoardSlotMatches(annotationDirectory, referencePath, reference, pieces, canonicalPieces);
            System.out.printf("Matched %d of %d annotated pieces. Review %s%n",
                    matches.size(),
                    pieces.size(),
                    annotationDirectory.resolve("guidance-preview.jpg").toAbsolutePath());
            return 0;
        } finally {
            workspace.release();
            if (reference != null) {
                reference.release();
            }
            pieces.forEach(PieceCandidate::close);
            canonicalPieces.values().forEach(Mat::release);
        }
    }

    private static void writeBoardSlotMatches(
            Path annotationDirectory,
            Path referencePath,
            Mat reference,
            List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces) throws IOException {
        Path boardPath = annotationDirectory.resolve("board-region.jpg");
        Path tracePath = annotationDirectory.resolve("board-piece-traces.json");
        List<Path> missing = new ArrayList<>();
        if (!Files.isRegularFile(boardPath)) {
            missing.add(boardPath.getFileName());
        }
        if (!Files.isRegularFile(tracePath)) {
            missing.add(tracePath.getFileName());
        }
        if (!missing.isEmpty()) {
            String note = "Board-slot matching was skipped because required annotation output is missing: "
                    + String.join(", ", missing.stream().map(Path::toString).toList());
            writeJson(annotationDirectory.resolve("board-slot-matches.json"),
                    new BoardSlotReport(null, referencePath.toAbsolutePath().toString(),
                            0, false, note, List.of()));
            System.out.println(note);
            return;
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            List<BoardPieceTracer.BoundaryTrace> gaps = readBoardGaps(tracePath, board);
            BoardSlotMatcher.Result result = new BoardSlotMatcher().match(
                    board, reference, gaps, pieces, canonicalPieces);
            writeJson(annotationDirectory.resolve("board-slot-matches.json"),
                    new BoardSlotReport(
                            boardPath.toAbsolutePath().toString(),
                            referencePath.toAbsolutePath().toString(),
                            result.slotCount(),
                            result.colorAvailable(),
                            result.note(),
                            result.matches()));
            Mat preview = renderBoardSlotPreview(board, gaps, result.matches());
            try {
                OpenCvImages.writeImage(annotationDirectory.resolve("board-slot-matches.jpg"), preview);
            } finally {
                preview.release();
            }
            System.out.printf("Board-slot experiment: %d slots, %d ranked piece/angle candidates; %s%n",
                    result.slotCount(), result.matches().size(), result.note());
        } finally {
            board.release();
        }
    }

    private static List<BoardPieceTracer.BoundaryTrace> readBoardGaps(Path tracePath, Mat board)
            throws IOException {
        JsonNode report = JSON.readTree(tracePath.toFile());
        if (report == null || !report.path("boardWidth").canConvertToInt()
                || !report.path("boardHeight").canConvertToInt()
                || report.path("boardWidth").asInt() != board.cols()
                || report.path("boardHeight").asInt() != board.rows()) {
            throw new IOException("Board-piece trace dimensions do not match board-region.jpg.");
        }
        JsonNode gapsNode = report.get("gaps");
        if (gapsNode == null || gapsNode.isNull()) {
            return List.of();
        }
        if (!gapsNode.isArray()) {
            throw new IOException("Board-piece trace gaps must be an array.");
        }
        List<BoardPieceTracer.BoundaryTrace> gaps = new ArrayList<>();
        for (JsonNode gap : gapsNode) {
            JsonNode boundsNode = gap.path("bounds");
            JsonNode polygonNode = gap.path("polygon");
            if (!boundsNode.isObject() || !polygonNode.isArray() || polygonNode.size() < 4) {
                throw new IOException("Board-piece trace contains an incomplete candidate gap.");
            }
            int x = requiredInt(boundsNode, "x");
            int y = requiredInt(boundsNode, "y");
            int width = requiredInt(boundsNode, "width");
            int height = requiredInt(boundsNode, "height");
            if (x < 0 || y < 0 || width <= 0 || height <= 0
                    || (long) x + width > board.cols() || (long) y + height > board.rows()) {
                throw new IOException("Board-piece trace contains a gap outside the board image.");
            }
            Point[] polygon = new Point[polygonNode.size()];
            for (int index = 0; index < polygon.length; index++) {
                JsonNode point = polygonNode.get(index);
                if (!point.path("x").isNumber() || !point.path("y").isNumber()) {
                    throw new IOException("Board-piece trace contains an invalid gap polygon point.");
                }
                polygon[index] = new Point(point.path("x").asDouble(), point.path("y").asDouble());
                if (!Double.isFinite(polygon[index].x) || !Double.isFinite(polygon[index].y)
                        || polygon[index].x < 0 || polygon[index].x >= board.cols()
                        || polygon[index].y < 0 || polygon[index].y >= board.rows()) {
                    throw new IOException("Board-piece trace contains an out-of-bounds gap polygon point.");
                }
            }
            double confidence = gap.path("confidence").asDouble(Double.NaN);
            if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
                throw new IOException("Board-piece trace contains an invalid gap confidence.");
            }
            gaps.add(new BoardPieceTracer.BoundaryTrace(polygon, new Rect(x, y, width, height), confidence));
        }
        return List.copyOf(gaps);
    }

    private static int requiredInt(JsonNode object, String field) throws IOException {
        JsonNode value = object.get(field);
        if (value == null || !value.canConvertToInt()) {
            throw new IOException("Board-piece trace is missing an integer " + field + ".");
        }
        return value.asInt();
    }

    private static Mat renderBoardSlotPreview(
            Mat board,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<BoardSlotMatcher.BoardSlotMatch> matches) {
        Mat preview = board.clone();
        Map<String, BoardSlotMatcher.BoardSlotMatch> bestBySlot = new HashMap<>();
        for (BoardSlotMatcher.BoardSlotMatch match : matches) {
            bestBySlot.putIfAbsent(match.slotId(), match);
        }
        for (int index = 0; index < gaps.size(); index++) {
            BoardPieceTracer.BoundaryTrace gap = gaps.get(index);
            MatOfPoint polygon = new MatOfPoint(gap.polygon());
            String slotId = String.format("slot-%04d", index + 1);
            try {
                Imgproc.polylines(preview, List.of(polygon), true, new Scalar(0, 0, 255), 3, Imgproc.LINE_AA);
                BoardSlotMatcher.BoardSlotMatch best = bestBySlot.get(slotId);
                if (best != null) {
                    Point labelPosition = new Point(
                            gap.bounds().x,
                            Math.max(18, gap.bounds().y - 5));
                    Imgproc.putText(
                            preview,
                            best.pieceId() + " " + Math.round(best.rotationDegrees()) + " deg",
                            labelPosition,
                            Imgproc.FONT_HERSHEY_SIMPLEX,
                            0.65,
                            new Scalar(0, 0, 255),
                            2,
                            Imgproc.LINE_AA);
                }
            } finally {
                polygon.release();
            }
        }
        return preview;
    }

    private static List<PieceCandidate> createCandidates(
            DatasetAnnotationTool.Annotations annotations, Mat workspace) throws IOException {
        List<PieceCandidate> result = new ArrayList<>();
        Set<String> candidateIds = new HashSet<>();
        try {
            for (DatasetAnnotationTool.PieceCandidateAnnotation candidate : annotations.pieceCandidates()) {
                if (candidate == null || candidate.id() == null || candidate.rectifiedBounds() == null
                        || candidate.rectifiedPolygon() == null || candidate.rectifiedPolygon().size() < 3
                        || candidate.contourPointCount() < 3 || !candidateIds.add(candidate.id())
                        || candidate.rectifiedPolygon().stream().anyMatch(java.util.Objects::isNull)) {
                    throw new IOException("Annotation contains an incomplete piece candidate.");
                }
                DatasetAnnotationTool.PixelBounds pixelBounds = candidate.rectifiedBounds();
                if (pixelBounds.x() < 0 || pixelBounds.y() < 0
                        || pixelBounds.width() <= 0 || pixelBounds.height() <= 0
                        || (long) pixelBounds.x() + pixelBounds.width() > workspace.cols()
                        || (long) pixelBounds.y() + pixelBounds.height() > workspace.rows()) {
                    throw new IOException("Annotated piece bounds are outside the rectified workspace: "
                            + candidate.id());
                }
                Point[] points = candidate.rectifiedPolygon().stream()
                        .map(point -> new Point(point.x(), point.y()))
                        .toArray(Point[]::new);
                if (java.util.Arrays.stream(points).anyMatch(point -> point.x < 0 || point.x >= workspace.cols()
                        || point.y < 0 || point.y >= workspace.rows())) {
                    throw new IOException("Annotated piece polygon is outside the rectified workspace: "
                            + candidate.id());
                }
                MatOfPoint contour = new MatOfPoint(points);
                try {
                    Rect bounds = new Rect(
                            pixelBounds.x(), pixelBounds.y(), pixelBounds.width(), pixelBounds.height());
                    PuzzlePiece piece = new PuzzlePiece(
                            candidate.id(),
                            new NormalizedBounds(
                                    (double) bounds.x / workspace.cols(),
                                    (double) bounds.y / workspace.rows(),
                                    (double) bounds.width / workspace.cols(),
                                    (double) bounds.height / workspace.rows()),
                            candidate.contourPointCount(),
                            candidate.confidence());
                    result.add(new PieceCandidate(piece, contour, bounds));
                } catch (IllegalArgumentException exception) {
                    contour.release();
                    throw new IOException("Invalid annotated piece candidate: " + candidate.id(), exception);
                }
            }
            return result;
        } catch (IOException | RuntimeException | Error exception) {
            result.forEach(PieceCandidate::close);
            throw exception;
        }
    }

    private static void loadCanonicalPieceImages(
            DatasetAnnotationTool.Annotations annotations,
            Path annotationDirectory,
            Map<String, Mat> result) throws IOException {
        for (DatasetAnnotationTool.PieceCandidateAnnotation candidate : annotations.pieceCandidates()) {
            if (candidate.imageFile() == null || candidate.imageFile().isBlank()) {
                continue;
            }
            Path imagePath = annotationDirectory.resolve(candidate.imageFile()).normalize();
            if (!imagePath.startsWith(annotationDirectory)) {
                throw new IOException("Piece image path escapes the annotation folder: " + candidate.imageFile());
            }
            Mat image = Imgcodecs.imread(imagePath.toString(), Imgcodecs.IMREAD_UNCHANGED);
            if (image.empty() || image.channels() != 4) {
                image.release();
                throw new IOException("Could not read canonical four-channel piece image: " + imagePath);
            }
            result.put(candidate.id(), image);
        }
    }

    private static void writeJson(Path path, Object report) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        JSON.writeValue(path.toFile(), report);
    }

    private static void printUsage() {
        System.err.println("""
                Usage:
                  java -jar jigsaw-solver.jar help
                  java -jar jigsaw-solver.jar extract-reference <photo> [output-folder]
                    Find and save perspective-corrected reference-image candidates for review.
                  java -jar jigsaw-solver.jar analyze <photo> [reference-image|choose|auto|manual] [output-folder]
                    Detect pieces in one photo and rank image-feature placement suggestions.
                  java -jar jigsaw-solver.jar annotate <photo> [output-folder] [-silent]
                    Select image regions, detect pieces, and save polygons, cutouts, and rectified images.
                    -silent reuses saved regions from annotations.json without opening selection windows.
                  java -jar jigsaw-solver.jar solve <annotation-folder> [reference-image|choose]
                    Match saved cutouts and write an experimental board-slot ranking when traces exist.
                  java -jar jigsaw-solver.jar label-pieces <annotation-folder> [ground-truth.json]
                    Interactively confirm, reject, or add piece outlines for detector evaluation.
                  java -jar jigsaw-solver.jar evaluate-labels <annotation-folder> [ground-truth.json] [metrics.json]
                    Calculate object-level precision, recall, and F1 from reviewed labels.

                Workflow:
                  annotate photo.jpg puzzle-data
                  solve puzzle-data

                Board-slot ranking tests free-angle shape fit, spill outside the traced gap, and aligned artwork color.
                Per-slot runner-up margins order the hypotheses but are not calibrated probabilities.
                It is experimental and is not a complete jigsaw edge/shape assembly solver.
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

    private record BoardSlotReport(
            String boardImage,
            String referenceImage,
            int slotCount,
            boolean colorAvailable,
            String note,
            List<BoardSlotMatcher.BoardSlotMatch> matches) {
    }

    private record RegionPoint(int x, int y) {
    }
}
