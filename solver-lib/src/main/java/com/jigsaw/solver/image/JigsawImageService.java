package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

public final class JigsawImageService {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Consumer<String> progress;
    private final Consumer<ProcessingStage> stages;

    public JigsawImageService() {
        this(message -> { });
    }

    public JigsawImageService(Consumer<String> progress) {
        this(progress, stage -> { });
    }

    public JigsawImageService(Consumer<String> progress, Consumer<ProcessingStage> stages) {
        this.progress = Objects.requireNonNull(progress, "progress");
        this.stages = Objects.requireNonNull(stages, "stages");
    }

    public enum ProcessingStage {
        ANNOTATION_INPUT,
        REGION_SELECTION,
        SAVED_REGIONS,
        ANNOTATION_CACHE,
        RECTIFY_WORKSPACE,
        DETECT_PIECES,
        CUT_PIECES,
        PREPARE_BOARD,
        REFINE_BOARD,
        TRACE_BOARD,
        WRITE_PREVIEWS,
        PUBLISH_ANNOTATION,
        SOLVE_INPUTS,
        LOAD_SOLVE_DATA,
        MATCH_SLOTS,
        WRITE_ANIMATION,
        PUBLISH_SOLVE
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector)
            throws IOException {
        return annotate(photoPath, outputDirectory, selector, false);
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force)
            throws IOException {
        Objects.requireNonNull(selector, "selector");
        return annotate(photoPath, outputDirectory, selector, false, force);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory) throws IOException {
        return annotateSaved(photoPath, outputDirectory, false);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory, boolean force) throws IOException {
        return annotate(photoPath, outputDirectory, null, true, force);
    }

    private AnnotationResult annotate(
            Path photoPath, Path outputDirectory, RegionSelector selector, boolean reuseSavedRegions, boolean force)
            throws IOException {
        Objects.requireNonNull(photoPath, "photoPath");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        stages.accept(ProcessingStage.ANNOTATION_INPUT);
        outputDirectory = outputDirectory.toAbsolutePath().normalize();
        String photoFingerprint = RunCache.fileFingerprint(photoPath);
        Mat photo = OpenCvImages.readColor(photoPath);
        try {
            DatasetAnnotationTool tool = new DatasetAnnotationTool(progress, stages);
            stages.accept(reuseSavedRegions ? ProcessingStage.SAVED_REGIONS : ProcessingStage.REGION_SELECTION);
            DatasetAnnotationTool.Annotations selection = reuseSavedRegions
                    ? tool.annotateSavedRegions(photo, photoPath, outputDirectory)
                    : tool.annotate(photo, photoPath, outputDirectory, selector);
            stages.accept(ProcessingStage.ANNOTATION_CACHE);
            progress.accept(reuseSavedRegions
                    ? "Using saved selections; checking for reusable results..."
                    : "Selections submitted; checking for reusable results...");
            verifyFileUnchanged(photoPath, photoFingerprint);
            String input = annotationInput(photoPath, outputDirectory, photoFingerprint, selection);
            if (!force) {
                var cached = RunCache.find(outputDirectory, "annotations.json", input, true);
                if (cached.isPresent()) {
                    DatasetAnnotationTool.Annotations existing =
                            JSON.treeToValue(cached.get(), DatasetAnnotationTool.Annotations.class);
                    Path preview = outputDirectory.resolve(existing.artifactDirectory()).resolve("annotations-preview.jpg");
                    if (existing.pieceCandidates() != null && Files.isRegularFile(preview)) {
                        verifyFileUnchanged(photoPath, photoFingerprint);
                        if (!input.equals(annotationInput(photoPath, outputDirectory, photoFingerprint, selection))) {
                            throw new IOException("Annotation inputs changed while checking cached results.");
                        }
                        progress.accept("Reusing cached annotation results; inputs and outputs are unchanged.");
                        return new AnnotationResult(existing.pieceCandidates().size(),
                                Optional.ofNullable(existing.estimatedPieceSize())
                                        .map(size -> new PieceSize(size.width(), size.height())), preview);
                    }
                }
            }
            progress.accept("Detecting pieces and preparing annotation images...");
            try (RunPublication run = new RunPublication(outputDirectory, "annotation")) {
                DatasetAnnotationTool.Annotations processed = tool.process(photo, selection, run.temporaryDirectory());
                DatasetAnnotationTool.Annotations annotations = new DatasetAnnotationTool.Annotations(
                        processed.photo(), processed.imageWidth(), processed.imageHeight(),
                        processed.board(), processed.loosePieceRegion(), processed.referenceImage(),
                        processed.referenceCorners(), processed.estimatedPieceSize(), processed.pieceCandidates(),
                        1, run.relativeDirectory(), processed.boardTrace());
                stages.accept(ProcessingStage.PUBLISH_ANNOTATION);
                verifyFileUnchanged(photoPath, photoFingerprint);
                if (!input.equals(annotationInput(photoPath, outputDirectory, photoFingerprint, selection))) {
                    throw new IOException("Annotation inputs changed during processing.");
                }
                ObjectNode report = withHistory(outputDirectory.resolve("annotations.json"), annotations);
                RunCache.attach(report, input, run.temporaryDirectory());
                run.publish("annotations.json", report, JSON);
                Optional<PieceSize> pieceSize = Optional.ofNullable(annotations.estimatedPieceSize())
                        .map(size -> new PieceSize(size.width(), size.height()));
                return new AnnotationResult(
                        annotations.pieceCandidates().size(), pieceSize,
                        run.completedDirectory().resolve("annotations-preview.jpg"));
            }
        } finally {
            photo.release();
        }
    }

    public SolveResult solve(Path annotationDirectory, SolveOptions options) throws IOException {
        return solve(annotationDirectory, options, false);
    }

    public SolveResult solve(Path annotationDirectory, SolveOptions options, boolean force) throws IOException {
        Objects.requireNonNull(annotationDirectory, "annotationDirectory");
        Objects.requireNonNull(options, "options");
        stages.accept(ProcessingStage.SOLVE_INPUTS);
        annotationDirectory = annotationDirectory.toAbsolutePath().normalize();
        Path annotationsPath = annotationDirectory.resolve("annotations.json");
        String annotationFingerprint = RunCache.fileFingerprint(annotationsPath);
        DatasetAnnotationTool.Annotations annotations = JSON.readValue(
                annotationsPath.toFile(), DatasetAnnotationTool.Annotations.class);
        verifyFileUnchanged(annotationsPath, annotationFingerprint);
        if (annotations == null || annotations.formatVersion() != 1
                || annotations.artifactDirectory() == null || annotations.boardTrace() == null
                || annotations.pieceCandidates() == null) {
            throw new IOException("Unsupported or incomplete annotation format: " + annotationsPath
                    + ". Create a new annotation run.");
        }
        Path artifactDirectory = resolveArtifactDirectory(annotationDirectory, annotations.artifactDirectory());

        BoardSlotMatcher.AcceptanceThresholds acceptanceThresholds =
                new BoardSlotMatcher.AcceptanceThresholds(options.minimumScore(), options.minimumMargin());
        Path workspacePath = artifactDirectory.resolve("loose-pieces-rectified.jpg");
        Path correctedReferencePath = artifactDirectory.resolve("reference-image-board-corrected.jpg");
        Path referencePath;
        if (options.referenceImage() != null) {
            referencePath = options.referenceImage();
        } else {
            referencePath = Files.isRegularFile(correctedReferencePath)
                    ? correctedReferencePath
                    : artifactDirectory.resolve("reference-image.jpg");
        }
        String input = solveInput(annotationDirectory, annotationsPath, artifactDirectory, referencePath, options);
        verifyFileUnchanged(annotationsPath, annotationFingerprint);
        if (!force) {
            var cached = RunCache.find(annotationDirectory, "matches.json", input, false);
            if (cached.isPresent() && cached.get().path("boardSlotSuggestions").isArray()) {
                if (!input.equals(solveInput(annotationDirectory, annotationsPath, artifactDirectory,
                        referencePath, options))) {
                    throw new IOException("Solve inputs changed while checking cached results.");
                }
                progress.accept("Reusing cached solve results; inputs and outputs are unchanged.");
                return new SolveResult(cached.get().path("boardSlotSuggestions").size(),
                        annotationDirectory.resolve("matches.json"),
                        annotationDirectory.resolve(cached.get().path("animation").asText()).normalize());
            }
        }

        stages.accept(ProcessingStage.LOAD_SOLVE_DATA);
        Mat workspace = OpenCvImages.readColor(workspacePath);
        Mat reference = null;
        List<PieceCandidate> pieces = new ArrayList<>();
        Map<String, Mat> canonicalPieces = new HashMap<>();
        try (RunPublication run = new RunPublication(annotationDirectory, "solve")) {
            reference = OpenCvImages.readColor(referencePath);
            pieces.addAll(createCandidates(annotations, workspace));
            loadCanonicalPieceImages(annotations, artifactDirectory, canonicalPieces);

            stages.accept(ProcessingStage.MATCH_SLOTS);
            BoardSlotReport boardSlotReport =
                    boardSlotMatches(artifactDirectory, annotations.boardTrace(), referencePath, reference,
                            workspace, pieces, canonicalPieces, annotations.estimatedPieceSize(), options.allowFlipped(),
                            acceptanceThresholds);
            List<BoardSlotMatcher.BoardSlotMatch> boardSlotSuggestions =
                    bestBoardSlotSuggestions(boardSlotReport.matches());

            String animationFile = options.gif() ? "solve-suggestions.gif" : "solve-suggestions.mp4";
            SolveReport report = new SolveReport(
                    1,
                    workspacePath.toAbsolutePath().toString(),
                    referencePath.toAbsolutePath().toString(),
                    workspace.cols(),
                    workspace.rows(),
                    reference.cols(),
                    reference.rows(),
                    pieces.stream().map(PieceCandidate::piece).toList(),
                    boardSlotSuggestions,
                    boardSlotReport,
                    annotations.artifactDirectory(),
                    run.relativeDirectory() + "/" + animationFile,
                    false,
                    false,
                    null,
                    "Board-slot suggestions use traced gap shape, available reference color, "
                            + "and a global one-piece-per-slot assignment; they are heuristic hypotheses, not "
                            + "confirmed placements or neighbor-edge-validated placements."
                            + (options.allowFlipped()
                                    ? " Flipped candidates use shape only; their hidden artwork is unknown."
                                    : " Flipped-piece matching is disabled.")
                            + " " + acceptanceThresholds.note());
            stages.accept(ProcessingStage.WRITE_ANIMATION);
            Path animationPath = run.temporaryDirectory().resolve(animationFile);
            Path boardPath = artifactDirectory.resolve("board-region.jpg");
            Mat animationBoard = Files.isRegularFile(boardPath) ? OpenCvImages.readColor(boardPath) : null;
            try {
                BoardTraceData animationTraces = animationBoard == null
                        ? new BoardTraceData(List.of(), null)
                        : readBoardTraces(JSON.valueToTree(annotations.boardTrace()), artifactDirectory, animationBoard);
                if (!boardSlotSuggestions.isEmpty() && animationTraces.pieceSize() == null) {
                    progress.accept("Board piece size is unavailable; animation preserves the displayed "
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
                        options.gif() ? SolveAnimation.Format.GIF : SolveAnimation.Format.MP4);
            } finally {
                if (animationBoard != null) {
                    animationBoard.release();
                }
            }
            stages.accept(ProcessingStage.PUBLISH_SOLVE);
            if (!input.equals(solveInput(annotationDirectory, annotationsPath, artifactDirectory, referencePath,
                    options))) {
                throw new IOException("Solve inputs changed during processing.");
            }
            ObjectNode document = withHistory(annotationDirectory.resolve("matches.json"), report);
            RunCache.attach(document, input, run.temporaryDirectory());
            run.publish("matches.json", document, JSON);
            return new SolveResult(
                    boardSlotSuggestions.size(),
                    annotationDirectory.resolve("matches.json").toAbsolutePath(),
                    run.completedDirectory().resolve(animationFile));
        } finally {
            workspace.release();
            if (reference != null) {
                reference.release();
            }

            pieces.forEach(PieceCandidate::close);
            canonicalPieces.values().forEach(Mat::release);
        }
    }

    private static String annotationInput(
            Path photoPath, Path outputDirectory, String photoFingerprint,
            DatasetAnnotationTool.Annotations selection) throws IOException {
        RunCache.Fingerprint input = RunCache.inputs("annotation");
        input.add(photoPath.toAbsolutePath().normalize().toString());
        input.add(outputDirectory.toAbsolutePath().normalize().toString());
        input.add(photoFingerprint);
        input.addJson(selection);
        return input.finish();
    }

    private static String solveInput(
            Path annotationDirectory, Path annotationsPath, Path artifactDirectory, Path referencePath,
            SolveOptions options) throws IOException {
        RunCache.Fingerprint input = RunCache.inputs("solve");
        input.add(annotationDirectory.toAbsolutePath().normalize().toString());
        input.addFile(annotationsPath);
        input.addDirectory(artifactDirectory);
        input.add(referencePath.toAbsolutePath().normalize().toString());
        input.addFile(referencePath);
        input.add(Boolean.toString(options.gif()));
        input.add(Boolean.toString(options.allowFlipped()));
        input.add(Double.toString(options.minimumScore()));
        input.add(Double.toString(options.minimumMargin()));
        return input.finish();
    }

    private static void verifyFileUnchanged(Path path, String expected) throws IOException {
        if (!expected.equals(RunCache.fileFingerprint(path))) {
            throw new IOException("Input file changed during processing: " + path);
        }
    }

    public record PieceSize(int width, int height) {
    }

    /** A point in the original photo's pixel coordinates. */
    public record AnnotationPoint(int x, int y) {
    }

    /** Corners are top-left, top-right, bottom-right, bottom-left in original-photo coordinates. */
    public record AnnotationRegions(
            List<AnnotationPoint> board,
            List<AnnotationPoint> loosePieceRegion,
            List<AnnotationPoint> referenceCorners) {
    }

    /** A scaled PNG preview and the dimensions of the original photo. */
    public record AnnotationPreview(byte[] png, int sourceWidth, int sourceHeight) {
    }

    @FunctionalInterface
    public interface RegionSelector {
        /** Select regions synchronously; the saved reference corners may be absent. */
        AnnotationRegions select(AnnotationPreview preview, Optional<AnnotationRegions> previous) throws IOException;
    }

    public record AnnotationResult(int pieceCandidateCount, Optional<PieceSize> estimatedPieceSize, Path previewPath) {
    }

    public record SolveResult(int suggestionCount, Path matchReport, Path animation) {
    }

    public record SolveOptions(
            Path referenceImage,
            boolean gif,
            boolean allowFlipped,
            double minimumScore,
            double minimumMargin) {
        public static final double DEFAULT_MINIMUM_SCORE =
                BoardSlotMatcher.PROVISIONAL_ACCEPTANCE_THRESHOLDS.minimumScore();
        public static final double DEFAULT_MINIMUM_MARGIN =
                BoardSlotMatcher.PROVISIONAL_ACCEPTANCE_THRESHOLDS.minimumMargin();

        public SolveOptions {
            if (!Double.isFinite(minimumScore) || minimumScore < 0 || minimumScore > 1
                    || !Double.isFinite(minimumMargin) || minimumMargin < 0 || minimumMargin > 1) {
                throw new IllegalArgumentException("Minimum score and margin must be numbers between 0 and 1.");
            }
        }

        public static SolveOptions defaults() {
            return new SolveOptions(
                    null, false, true, DEFAULT_MINIMUM_SCORE, DEFAULT_MINIMUM_MARGIN);
        }
    }

    private BoardSlotReport boardSlotMatches(
            Path annotationDirectory,
            DatasetAnnotationTool.BoardPieceTraceReport boardTrace,
            Path referencePath,
            Mat reference,
            Mat workspace,
            List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces,
            DatasetAnnotationTool.EstimatedPieceSize workspacePieceSize,
            boolean allowFlipped,
            BoardSlotMatcher.AcceptanceThresholds acceptanceThresholds) throws IOException {
        Path boardPath = annotationDirectory.resolve("board-region.jpg");
        List<Path> missing = new ArrayList<>();
        if (!Files.isRegularFile(boardPath)) {
            missing.add(boardPath.getFileName());
        }
        if (!missing.isEmpty()) {
            String note = "Board-slot matching was skipped because required annotation output is missing: "
                    + String.join(", ", missing.stream().map(Path::toString).toList())
                    + " " + acceptanceThresholds.note();
            BoardSlotReport report = new BoardSlotReport(
                    null, referencePath.toAbsolutePath().toString(), 0, false, note, List.of());
            progress.accept(note);
            return report;
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            BoardTraceData traces = readBoardTraces(JSON.valueToTree(boardTrace), annotationDirectory, board);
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
            progress.accept(String.format(
                    "Board-slot matches: %d slots, %d ranked piece/angle candidates; %s",
                    result.slotCount(), matches.size(), note));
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

    private static BoardTraceData readBoardTraces(JsonNode report, Path annotationDirectory, Mat board)
            throws IOException {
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
        Mat foreground = readBoardForeground(annotationDirectory, board);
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

    static Path resolveArtifactDirectory(Path root, String relative) throws IOException {
        Path base = root.toAbsolutePath().normalize();
        Path path = base.resolve(relative).normalize();
        if (!path.startsWith(base.resolve("runs")) || !Files.isDirectory(path)
                || !path.toRealPath().startsWith(base.resolve("runs").toRealPath())) {
            throw new IOException("Invalid annotation artifact directory: " + relative);
        }
        return path;
    }

    private static ObjectNode withHistory(Path path, Object report) throws IOException {
        ObjectNode current = JSON.valueToTree(report);
        ArrayNode history = JSON.createArrayNode();
        if (Files.exists(path)) {
            JsonNode existing = JSON.readTree(path.toFile());
            if (!(existing instanceof ObjectNode previous) || previous.path("formatVersion").asInt() != 1) {
                throw new IOException("Unsupported existing result format: " + path
                        + ". Use a new output folder.");
            }
            JsonNode previousRuns = previous.remove("previousRuns");
            if (previousRuns != null) {
                if (!previousRuns.isArray()) {
                    throw new IOException("Invalid previous runs in " + path);
                }
                history.addAll((ArrayNode) previousRuns);
            }
            history.add(previous);
        }
        current.set("previousRuns", history);
        return current;
    }

    private record SolveReport(
            int formatVersion,
            String photo,
            String referenceImage,
            int photoWidth,
            int photoHeight,
            int referenceWidth,
            int referenceHeight,
            List<PuzzlePiece> detectedPieces,
            List<BoardSlotMatcher.BoardSlotMatch> boardSlotSuggestions,
            BoardSlotReport boardSlotReport,
            String annotationArtifacts,
            String animation,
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
