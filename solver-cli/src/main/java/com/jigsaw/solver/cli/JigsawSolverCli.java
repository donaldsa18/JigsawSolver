package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.core.NormalizedBounds;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
            case "solve" -> solve(args);
            case "annotate" -> annotate(args);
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
            long started = System.nanoTime();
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
            printElapsed(started);
            return 0;
        } finally {
            photo.release();
        }
    }

    private static void printElapsed(long startedNanos) {
        double seconds = (System.nanoTime() - startedNanos) / 1e9;
        long minutes = (long) seconds / 60;
        System.out.println("Finished in " + (minutes > 0 ? minutes + "m " : "")
                + String.format(Locale.ROOT, "%.1fs", seconds - minutes * 60));
    }

    private static int solve(String[] args) throws IOException {
        if (args.length < 2 || args.length > 9) {
            throw new IllegalArgumentException(
                    "solve expects an annotation folder, an optional reference-image path or 'choose', "
                            + "and optional -gif, -no-flip, -min-score, and -min-margin options");
        }
        String referenceArgument = null;
        boolean gif = false;
        boolean allowFlipped = true;
        double minimumScore = BoardSlotMatcher.PROVISIONAL_ACCEPTANCE_THRESHOLDS.minimumScore();
        double minimumMargin = BoardSlotMatcher.PROVISIONAL_ACCEPTANCE_THRESHOLDS.minimumMargin();
        boolean minimumScoreSpecified = false;
        boolean minimumMarginSpecified = false;
        for (int index = 2; index < args.length; index++) {
            if (args[index].equals("-gif")) {
                if (gif) {
                    throw new IllegalArgumentException("solve accepts -gif only once");
                }
                gif = true;
            } else if (args[index].equals("-no-flip")) {
                if (!allowFlipped) {
                    throw new IllegalArgumentException("solve accepts -no-flip only once");
                }
                allowFlipped = false;
            } else if (args[index].equals("-min-score")) {
                if (minimumScoreSpecified) {
                    throw new IllegalArgumentException("solve accepts -min-score only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-min-score requires a value between 0 and 1");
                }
                minimumScore = parseThreshold(args[index], "-min-score");
                minimumScoreSpecified = true;
            } else if (args[index].equals("-min-margin")) {
                if (minimumMarginSpecified) {
                    throw new IllegalArgumentException("solve accepts -min-margin only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-min-margin requires a value between 0 and 1");
                }
                minimumMargin = parseThreshold(args[index], "-min-margin");
                minimumMarginSpecified = true;
            } else if (args[index].startsWith("-")) {
                throw new IllegalArgumentException("Unknown solve option: " + args[index]);
            } else if (referenceArgument != null) {
                throw new IllegalArgumentException("solve accepts only one reference image");
            } else {
                referenceArgument = args[index];
            }
        }
        BoardSlotMatcher.AcceptanceThresholds acceptanceThresholds =
                new BoardSlotMatcher.AcceptanceThresholds(minimumScore, minimumMargin);

        Path annotationDirectory = Path.of(args[1]).toAbsolutePath().normalize();
        Path annotationsPath = annotationDirectory.resolve("annotations.json");
        DatasetAnnotationTool.Annotations annotations = JSON.readValue(
                annotationsPath.toFile(), DatasetAnnotationTool.Annotations.class);
        if (annotations == null || annotations.pieceCandidates() == null) {
            throw new IOException("Annotation file contains no piece candidate list: " + annotationsPath);
        }

        Path workspacePath = annotationDirectory.resolve("loose-pieces-rectified.jpg");
        Path correctedReferencePath = annotationDirectory.resolve("reference-image-board-corrected.jpg");
        Path referencePath;
        if (referenceArgument == null) {
            referencePath = Files.isRegularFile(correctedReferencePath)
                    ? correctedReferencePath
                    : annotationDirectory.resolve("reference-image.jpg");
        } else {
            referencePath = referenceArgument.equalsIgnoreCase("choose")
                    ? ReferenceImageChooser.choose()
                    : Path.of(referenceArgument);
        }
        long started = System.nanoTime();
        Mat workspace = OpenCvImages.readColor(workspacePath);
        Mat reference = null;
        List<PieceCandidate> pieces = new ArrayList<>();
        Map<String, Mat> canonicalPieces = new HashMap<>();
        try {
            reference = OpenCvImages.readColor(referencePath);
            pieces.addAll(createCandidates(annotations, workspace));
            loadCanonicalPieceImages(annotations, annotationDirectory, canonicalPieces);

            BoardSlotReport boardSlotReport =
                    writeBoardSlotMatches(annotationDirectory, referencePath, reference, workspace, pieces, canonicalPieces,
                            annotations.estimatedPieceSize(), allowFlipped, acceptanceThresholds);
            List<BoardSlotMatcher.BoardSlotMatch> boardSlotSuggestions =
                    bestBoardSlotSuggestions(boardSlotReport.matches());

            SolveReport report = new SolveReport(
                    workspacePath.toAbsolutePath().toString(),
                    referencePath.toAbsolutePath().toString(),
                    workspace.cols(),
                    workspace.rows(),
                    reference.cols(),
                    reference.rows(),
                    pieces.stream().map(PieceCandidate::piece).toList(),
                    boardSlotSuggestions,
                    false,
                    false,
                    null,
                    "Board-slot suggestions use traced gap shape, available reference color, "
                            + "and a global one-piece-per-slot assignment; they are heuristic hypotheses, not "
                            + "confirmed placements or neighbor-edge-validated placements."
                            + (allowFlipped ? " Flipped candidates use shape only; their hidden artwork is unknown."
                                    : " Flipped-piece matching is disabled.")
                            + " " + acceptanceThresholds.note());
            writeJson(annotationDirectory.resolve("matches.json"), report);
            Path animationPath = annotationDirectory.resolve(gif ? "solve-suggestions.gif" : "solve-suggestions.mp4");
            Path boardPath = annotationDirectory.resolve("board-region.jpg");
            Mat animationBoard = Files.isRegularFile(boardPath) ? OpenCvImages.readColor(boardPath) : null;
            try {
                BoardTraceData animationTraces = animationBoard == null
                        || !Files.isRegularFile(annotationDirectory.resolve("board-piece-traces.json"))
                        ? new BoardTraceData(List.of(), null)
                        : readBoardTraces(annotationDirectory.resolve("board-piece-traces.json"), animationBoard);
                if (!boardSlotSuggestions.isEmpty() && animationTraces.pieceSize() == null) {
                    System.out.println("Board piece size is unavailable; animation preserves the displayed "
                            + "workspace piece size instead.");
                }
                PerspectiveCropper.WorkspaceMapping boardMapping = null;
                if (!boardSlotSuggestions.isEmpty()) {
                    DatasetAnnotationTool.validateCorners(annotations.board(),
                            annotations.imageWidth(), annotations.imageHeight(), "board");
                    DatasetAnnotationTool.validateCorners(annotations.loosePieceRegion(),
                            annotations.imageWidth(), annotations.imageHeight(), "loose-piece area");
                    boardMapping = PerspectiveCropper.boardToWorkspace(
                            DatasetAnnotationTool.toOpenCvPoints(annotations.board()),
                            DatasetAnnotationTool.toOpenCvPoints(annotations.loosePieceRegion()),
                            animationBoard.cols(), animationBoard.rows(), workspace.cols(), workspace.rows());
                }
                SolveAnimation.write(animationPath, workspace, animationBoard, animationTraces.gaps(),
                        boardMapping,
                        animationTraces.pieceSize(), annotations.estimatedPieceSize(),
                        pieces, annotations.pieceCandidates(), canonicalPieces, boardSlotSuggestions,
                        gif ? SolveAnimation.Format.GIF : SolveAnimation.Format.MP4);
            } finally {
                if (animationBoard != null) {
                    animationBoard.release();
                }
            }
            System.out.printf("Board-slot suggestions: %d. "
                            + "Reports: %s and %s%nSuggestion animation: %s%n",
                    boardSlotSuggestions.size(),
                    annotationDirectory.resolve("matches.json").toAbsolutePath(),
                    annotationDirectory.resolve("board-slot-matches.json").toAbsolutePath(),
                    animationPath.toAbsolutePath());
            printElapsed(started);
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

    private static double parseThreshold(String value, String optionName) {
        try {
            double threshold = Double.parseDouble(value);
            if (Double.isFinite(threshold) && threshold >= 0 && threshold <= 1) {
                return threshold;
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(optionName + " must be a number between 0 and 1", exception);
        }
        throw new IllegalArgumentException(optionName + " must be a number between 0 and 1");
    }

    private static BoardSlotReport writeBoardSlotMatches(
            Path annotationDirectory,
            Path referencePath,
            Mat reference,
            Mat workspace,
            List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces,
            DatasetAnnotationTool.EstimatedPieceSize workspacePieceSize,
            boolean allowFlipped,
            BoardSlotMatcher.AcceptanceThresholds acceptanceThresholds) throws IOException {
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
                    + String.join(", ", missing.stream().map(Path::toString).toList())
                    + " " + acceptanceThresholds.note();
            BoardSlotReport report = new BoardSlotReport(
                    null, referencePath.toAbsolutePath().toString(), 0, false, note, List.of());
            writeJson(annotationDirectory.resolve("board-slot-matches.json"), report);
            System.out.println(note);
            return report;
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            BoardTraceData traces = readBoardTraces(tracePath, board);
            BoardSlotMatcher.Result result = new BoardSlotMatcher().match(
                    board, workspace, reference, traces.gaps(), pieces, canonicalPieces,
                    allowFlipped, acceptanceThresholds);
            List<BoardSlotMatcher.BoardSlotMatch> matches = result.matches();
            String note = result.note();
            if (traces.columns() == 0) {
                note += " No saved grid is available; edge-only placement matching was skipped.";
            } else if (!Files.isRegularFile(annotationDirectory.resolve("board-gap-outline.png"))) {
                note += " The completed-puzzle outline is missing; edge-only placement matching was skipped.";
            } else if (!matches.isEmpty()) {
                Mat foreground = readBoardForeground(annotationDirectory, board);
                try {
                    if (foreground == null) {
                        throw new IOException("The completed-puzzle outline disappeared while solving.");
                    }
                    BoardPlacementRefiner.Result refined = BoardPlacementRefiner.refine(
                            board.cols(), board.rows(), traces.columns(), traces.rows(),
                            traces.originalGaps(), foreground, traces.gaps(), traces.pieceSize(), workspacePieceSize,
                            pieces, canonicalPieces, matches);
                    matches = refined.matches();
                    note += " Grid-aligned placement fitting rejected " + refined.rejected()
                            + " suggestions that could not touch a completed edge without overlap.";
                } finally {
                    if (foreground != null) {
                        foreground.release();
                    }
                }
            } else if (traces.gaps().isEmpty()) {
                note += " No empty grid cells adjacent to a completed-puzzle edge were detected.";
            }
            BoardSlotReport report = new BoardSlotReport(
                    boardPath.toAbsolutePath().toString(),
                    referencePath.toAbsolutePath().toString(),
                    result.slotCount(),
                    result.colorAvailable(),
                    note,
                    matches);
            writeJson(annotationDirectory.resolve("board-slot-matches.json"), report);
            System.out.printf("Board-slot matches: %d slots, %d ranked piece/angle candidates; %s%n",
                    result.slotCount(), matches.size(), note);
            return report;
        } finally {
            board.release();
        }
    }

    private static List<BoardSlotMatcher.BoardSlotMatch> bestBoardSlotSuggestions(
            List<BoardSlotMatcher.BoardSlotMatch> matches) {
        return matches.stream()
                .filter(BoardSlotMatcher.BoardSlotMatch::globallyAssigned)
                .sorted(java.util.Comparator.comparing(BoardSlotMatcher.BoardSlotMatch::slotId))
                .toList();
    }

    private static BoardTraceData readBoardTraces(Path tracePath, Mat board)
            throws IOException {
        JsonNode report = JSON.readTree(tracePath.toFile());
        if (report == null || !report.path("boardWidth").canConvertToInt()
                || !report.path("boardHeight").canConvertToInt()
                || report.path("boardWidth").asInt() != board.cols()
                || report.path("boardHeight").asInt() != board.rows()) {
            throw new IOException("Board-piece trace dimensions do not match board-region.jpg.");
        }
        int columns = 0;
        int rows = 0;
        JsonNode progress = report.path("progress");
        if (progress.isObject()) {
            columns = requiredInt(progress, "columns");
            rows = requiredInt(progress, "rows");
            if (columns <= 0 || rows <= 0 || columns > board.cols() || rows > board.rows()) {
                throw new IOException("Board-piece trace contains invalid grid dimensions.");
            }
        }
        DatasetAnnotationTool.EstimatedPieceSize pieceSize = null;
        JsonNode sizeNode = report.get("estimatedPieceSize");
        if (sizeNode != null && !sizeNode.isNull()) {
            int width = requiredInt(sizeNode, "width");
            int height = requiredInt(sizeNode, "height");
            if (width <= 0 || height <= 0) {
                throw new IOException("Board-piece trace contains an invalid estimated piece size.");
            }
            pieceSize = new DatasetAnnotationTool.EstimatedPieceSize(width, height);
        } else if (columns > 0) {
            pieceSize = new DatasetAnnotationTool.EstimatedPieceSize(
                    Math.max(1, (int) Math.round((double) board.cols() / columns)),
                    Math.max(1, (int) Math.round((double) board.rows() / rows)));
        }
        JsonNode gapsNode = report.get("gaps");
        if (gapsNode == null || gapsNode.isNull()) {
            return new BoardTraceData(List.of(), List.of(), pieceSize, columns, rows);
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
        List<BoardPieceTracer.BoundaryTrace> originalGaps = List.copyOf(gaps);
        if (columns == 0) {
            return new BoardTraceData(List.of(), originalGaps, pieceSize, columns, rows);
        }
        Mat foreground = readBoardForeground(tracePath.toAbsolutePath().getParent(), board);
        try {
            List<BoardPieceTracer.BoundaryTrace> slots = foreground == null ? List.of()
                    : BoardGridSlots.split(board.cols(), board.rows(), columns, rows, originalGaps, foreground);
            return new BoardTraceData(slots, originalGaps, pieceSize, columns, rows);
        } finally {
            if (foreground != null) {
                foreground.release();
            }
        }
    }

    private static Mat readBoardForeground(Path annotationDirectory, Mat board) throws IOException {
        Path path = annotationDirectory.resolve("board-gap-outline.png");
        if (!Files.isRegularFile(path)) {
            return null;
        }
        Mat image = Imgcodecs.imread(path.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
        try {
            if (image.empty() || image.channels() != 4
                    || image.cols() != board.cols() || image.rows() != board.rows()) {
                throw new IOException("Completed-puzzle outline must match board-region.jpg and have alpha: "
                        + path);
            }
            Mat foreground = new Mat();
            Core.extractChannel(image, foreground, 3);
            return foreground;
        } finally {
            image.release();
        }
    }

    private static int requiredInt(JsonNode object, String field) throws IOException {
        JsonNode value = object.get(field);
        if (value == null || !value.canConvertToInt()) {
            throw new IOException("Board-piece trace is missing an integer " + field + ".");
        }
        return value.asInt();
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
                  java -jar jigsaw-solver.jar annotate <photo> [output-folder] [-silent]
                    Select image regions, detect pieces, and save polygons, cutouts, and rectified images.
                    -silent reuses saved regions from annotations.json without opening selection windows.
                  java -jar jigsaw-solver.jar solve <annotation-folder> [reference-image|choose] [-gif] [-no-flip]
                    [-min-score 0..1] [-min-margin 0..1]
                    Rank board-slot candidates and create an MP4 of unconfirmed suggestions.
                    -gif creates a GIF instead of an MP4.
                    -no-flip disables face-down piece matching.
                    -min-score and -min-margin set provisional abstention thresholds (defaults: 0.55 and 0.05).

                Workflow:
                  annotate photo.jpg puzzle-data
                  solve puzzle-data
                """);
    }

    private record SolveReport(
            String photo,
            String referenceImage,
            int photoWidth,
            int photoHeight,
            int referenceWidth,
            int referenceHeight,
            List<PuzzlePiece> detectedPieces,
            List<BoardSlotMatcher.BoardSlotMatch> boardSlotSuggestions,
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

    private record BoardTraceData(
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<BoardPieceTracer.BoundaryTrace> originalGaps,
            DatasetAnnotationTool.EstimatedPieceSize pieceSize,
            int columns,
            int rows) {
        BoardTraceData(List<BoardPieceTracer.BoundaryTrace> gaps,
                DatasetAnnotationTool.EstimatedPieceSize pieceSize) {
            this(gaps, gaps, pieceSize, 0, 0);
        }
    }

    private record RegionPoint(int x, int y) {
    }
}
