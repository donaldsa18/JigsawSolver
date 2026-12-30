package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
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
    private final SolveRenderer renderer;

    public JigsawImageService() {
        this(message -> { });
    }

    public JigsawImageService(Consumer<String> progress) {
        this(progress, stage -> { });
    }

    public JigsawImageService(Consumer<String> progress, Consumer<ProcessingStage> stages) {
        this(progress, stages, null);
    }

    public JigsawImageService(
            Consumer<String> progress, Consumer<ProcessingStage> stages, SolveRenderer renderer) {
        this.progress = Objects.requireNonNull(progress, "progress");
        this.stages = Objects.requireNonNull(stages, "stages");
        this.renderer = renderer;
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
                Path correctedReference = run.temporaryDirectory().resolve("reference-image-board-corrected.jpg");
                DatasetAnnotationTool.ReferenceAlignment alignment = Files.isRegularFile(correctedReference)
                        ? new DatasetAnnotationTool.ReferenceAlignment(
                                RunCache.fileFingerprint(run.temporaryDirectory().resolve("board-region.jpg")),
                                RunCache.fileFingerprint(correctedReference))
                        : null;
                DatasetAnnotationTool.Annotations annotations = new DatasetAnnotationTool.Annotations(
                        processed.photo(), processed.imageWidth(), processed.imageHeight(),
                        processed.board(), processed.loosePieceRegion(), processed.referenceImage(),
                        processed.referenceCorners(), processed.estimatedPieceSize(), processed.pieceCandidates(),
                        1, run.relativeDirectory(), processed.boardTrace(), alignment);
                stages.accept(ProcessingStage.PUBLISH_ANNOTATION);
                verifyFileUnchanged(photoPath, photoFingerprint);
                if (!input.equals(annotationInput(photoPath, outputDirectory, photoFingerprint, selection))) {
                    throw new IOException("Annotation inputs changed during processing.");
                }
                ObjectNode report = run.withHistory("annotations.json", annotations, JSON);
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
        return new SolveRunStore(this, progress, stages, renderer).solve(annotationDirectory, options, force);
    }

    /** Computes matches from saved annotation artifacts without creating reports or animations. */
    public SolveData solveWithoutPublishing(Path annotationDirectory, SolveOptions options) throws IOException {
        SolveInputs inputs = loadSolveInputs(annotationDirectory, options);
        String fingerprint = solveArtifactsFingerprint(inputs);
        verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
        SolveData result = computeSolve(inputs, options, null, null).data();
        if (!fingerprint.equals(solveArtifactsFingerprint(inputs))) {
            throw new IOException("Solve inputs changed during processing.");
        }
        return result;
    }

    /** Runs each algorithm against the same saved artifacts without publishing reports or animations. */
    public List<AlgorithmRun> compareAlgorithms(Path annotationDirectory, SolveOptions options) throws IOException {
        return compareAlgorithmsInternal(annotationDirectory, options, null);
    }

    /** Compares algorithms only when the reviewed labels refer to the current annotation run. */
    public List<AlgorithmRun> compareAlgorithms(
            Path annotationDirectory, SolveOptions options, String expectedAnnotationArtifacts) throws IOException {
        return compareAlgorithmsInternal(annotationDirectory, options,
                Objects.requireNonNull(expectedAnnotationArtifacts, "expectedAnnotationArtifacts"));
    }

    private List<AlgorithmRun> compareAlgorithmsInternal(
            Path annotationDirectory, SolveOptions options, String expectedAnnotationArtifacts) throws IOException {
        SolveInputs inputs = loadSolveInputs(annotationDirectory, options);
        if (expectedAnnotationArtifacts != null
                && !expectedAnnotationArtifacts.equals(inputs.annotations().artifactDirectory())) {
            throw new IOException("Reviewed placements refer to a different annotation run: "
                    + expectedAnnotationArtifacts + " (current: " + inputs.annotations().artifactDirectory() + ")");
        }
        String fingerprint = solveArtifactsFingerprint(inputs);
        verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
        List<AlgorithmRun> results = new ArrayList<>();
        for (SolveAlgorithm algorithm : SolveAlgorithm.values()) {
            SolveOptions selected = new SolveOptions(options.referenceImage(), options.gif(), options.allowFlipped(),
                    options.minimumScore(), options.minimumMargin(), algorithm);
            long start = System.nanoTime();
            SolveData data = computeSolve(inputs, selected, null, null).data();
            long elapsed = System.nanoTime() - start;
            if (!fingerprint.equals(solveArtifactsFingerprint(inputs))) {
                throw new IOException("Solve inputs changed while comparing algorithms.");
            }
            results.add(new AlgorithmRun(algorithm, data, elapsed));
        }
        return List.copyOf(results);
    }

    SolveInputs loadSolveInputs(Path annotationDirectory, SolveOptions options) throws IOException {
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
        annotations = normalizeSyntheticPieceRotations(annotations);
        Path artifactDirectory = resolveArtifactDirectory(annotationDirectory, annotations.artifactDirectory());

        Path correctedReferencePath = artifactDirectory.resolve("reference-image-board-corrected.jpg");
        Path referencePath;
        if (options.referenceImage() != null) {
            referencePath = options.referenceImage();
        } else {
            referencePath = Files.isRegularFile(correctedReferencePath)
                    ? correctedReferencePath
                    : artifactDirectory.resolve("reference-image.jpg");
        }
        boolean referenceAlreadyAligned = referencePath.toAbsolutePath().normalize()
                .equals(correctedReferencePath.toAbsolutePath().normalize());
        return new SolveInputs(annotationDirectory, annotationsPath, annotationFingerprint, annotations,
                artifactDirectory, referencePath.toAbsolutePath().normalize(), referenceAlreadyAligned);
    }

    private static DatasetAnnotationTool.Annotations normalizeSyntheticPieceRotations(
            DatasetAnnotationTool.Annotations annotations) {
        if (!"synthetic".equals(annotations.photo())) {
            return annotations;
        }
        // Older synthetic runs stored the generated rotation even though their cutouts were already rotated.
        var candidates = annotations.pieceCandidates().stream().map(candidate -> candidate == null ? null
                : new DatasetAnnotationTool.PieceCandidateAnnotation(
                        candidate.id(), candidate.bounds(), candidate.polygon(), candidate.rectifiedBounds(),
                        candidate.rectifiedPolygon(), candidate.confidence(), candidate.contourPointCount(),
                        candidate.imageFile(), 0)).toList();
        return new DatasetAnnotationTool.Annotations(
                annotations.photo(), annotations.imageWidth(), annotations.imageHeight(), annotations.board(),
                annotations.loosePieceRegion(), annotations.referenceImage(), annotations.referenceCorners(),
                annotations.estimatedPieceSize(), candidates, annotations.formatVersion(),
                annotations.artifactDirectory(), annotations.boardTrace(), annotations.referenceAlignment());
    }

    ComputedSolve computeSolve(
            SolveInputs inputs, SolveOptions options, SolveRenderer activeRenderer, Path animationPath)
            throws IOException {
        stages.accept(ProcessingStage.LOAD_SOLVE_DATA);
        Path workspacePath = inputs.artifactDirectory().resolve("loose-pieces-rectified.jpg");
        Mat workspace = OpenCvImages.readColor(workspacePath);
        Mat reference = null;
        List<PieceCandidate> pieces = new ArrayList<>();
        Map<String, Mat> canonicalPieces = new HashMap<>();
        try {
            reference = OpenCvImages.readColor(inputs.referencePath());
            pieces.addAll(createCandidates(inputs.annotations(), workspace));
            loadCanonicalPieceImages(inputs.annotations(), inputs.artifactDirectory(), canonicalPieces);

            stages.accept(ProcessingStage.MATCH_SLOTS);
            BoardSlotComputation boardSlots =
                    boardSlotMatches(inputs.artifactDirectory(), inputs.annotations().boardTrace(),
                            inputs.referencePath(), reference, inputs.referenceAlreadyAligned(),
                            inputs.annotations().referenceAlignment(), workspace, pieces, canonicalPieces,
                            inputs.annotations().estimatedPieceSize(), options.allowFlipped(),
                            new BoardSlotMatcher.AcceptanceThresholds(options.minimumScore(), options.minimumMargin()),
                            options.algorithm(), "synthetic".equals(inputs.annotations().photo()));
            BoardSlotReport boardSlotReport = boardSlots.report();
            List<BoardSlotMatcher.BoardSlotMatch> boardSlotSuggestions =
                    bestBoardSlotSuggestions(boardSlotReport.matches());
            SolveData data = new SolveData(inputs.annotationDirectory(), workspacePath,
                    inputs.referencePath(), workspace.cols(), workspace.rows(), reference.cols(), reference.rows(),
                    pieces.stream().map(PieceCandidate::piece).toList(), boardSlotReport.slotCount(),
                    boardSlotReport.colorAvailable(), boardSlotReport.note(),
                    boardSlotReport.matches().stream().map(SlotMatch::from).toList(),
                    boardSlotSuggestions.stream().map(SlotMatch::from).toList());
            if (activeRenderer != null) {
                stages.accept(ProcessingStage.WRITE_ANIMATION);
                SolveRenderer.Geometry geometry = rendererGeometry(
                        inputs, workspace, boardSlots.traces(), !boardSlotSuggestions.isEmpty());
                activeRenderer.render(new SolveRenderer.Request(animationPath, data, options.algorithm(),
                        options.gif(), geometry, workspace,
                        inputs.annotations(), pieces, canonicalPieces, boardSlotSuggestions,
                        inputs.artifactDirectory(), progress));
                if (!Files.isRegularFile(animationPath)) {
                    throw new IOException("Solve renderer did not create its requested output: " + animationPath);
                }
            }
            return new ComputedSolve(data, boardSlotReport, boardSlotSuggestions);
        } finally {
            workspace.release();
            if (reference != null) {
                reference.release();
            }

            pieces.forEach(PieceCandidate::close);
            canonicalPieces.values().forEach(Mat::release);
        }
    }

    private static String solveArtifactsFingerprint(SolveInputs inputs) throws IOException {
        RunCache.Fingerprint fingerprint = new RunCache.Fingerprint();
        fingerprint.addFile(inputs.annotationsPath());
        fingerprint.addDirectory(inputs.artifactDirectory());
        fingerprint.addFile(inputs.referencePath());
        return fingerprint.finish();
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

    static String solveInput(
            Path annotationDirectory, Path annotationsPath, Path artifactDirectory, Path referencePath,
            SolveOptions options, SolveRenderer renderer) throws IOException {
        RunCache.Fingerprint input = RunCache.inputs("solve");
        input.add(renderer.getClass().getName());
        RunCache.addCodeLocation(input, RunCache.codeLocation(renderer.getClass()));
        input.add(annotationDirectory.toAbsolutePath().normalize().toString());
        input.addFile(annotationsPath);
        input.addDirectory(artifactDirectory);
        input.add(referencePath.toAbsolutePath().normalize().toString());
        input.addFile(referencePath);
        input.add(Boolean.toString(options.gif()));
        input.add(Boolean.toString(options.allowFlipped()));
        input.add(Double.toString(options.minimumScore()));
        input.add(Double.toString(options.minimumMargin()));
        input.add(options.algorithm().name());
        return input.finish();
    }

    static void verifyFileUnchanged(Path path, String expected) throws IOException {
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

    public record AlgorithmRun(SolveAlgorithm algorithm, SolveData data, long elapsedNanos) {
    }

    /** A solve result independent of report publication and rendering. */
    public record SolveData(
            Path annotationDirectory, Path workspaceImage, Path referenceImage,
            int workspaceWidth, int workspaceHeight, int referenceWidth, int referenceHeight,
            List<PuzzlePiece> detectedPieces, int slotCount, boolean colorAvailable, String note,
            List<SlotMatch> candidates, List<SlotMatch> suggestions) {
        public SolveData {
            detectedPieces = List.copyOf(detectedPieces);
            candidates = List.copyOf(candidates);
            suggestions = List.copyOf(suggestions);
        }
    }

    public record SlotMatch(
            String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
            double outsideSlotFraction, Double colorSimilarity, double score, int rank, double slotMargin,
            boolean globallyAssigned, Double targetX, Double targetY, boolean flipped, boolean eligible) {
        private static SlotMatch from(BoardSlotMatcher.BoardSlotMatch match) {
            return new SlotMatch(match.slotId(), match.pieceId(), match.rotationDegrees(), match.shapeOverlap(),
                    match.outsideSlotFraction(), match.colorSimilarity(), match.score(), match.rank(),
                    match.slotMargin(), match.globallyAssigned(), match.targetX(), match.targetY(),
                    match.flipped(), match.eligible());
        }
    }

    public enum SolveAlgorithm {
        BASELINE("baseline"), LAB_HISTOGRAM("lab-histogram");

        private final String cliName;

        SolveAlgorithm(String cliName) {
            this.cliName = cliName;
        }

        public String cliName() {
            return cliName;
        }

        public static SolveAlgorithm fromCliName(String name) {
            for (SolveAlgorithm algorithm : values()) {
                if (algorithm.cliName.equals(name)) {
                    return algorithm;
                }
            }
            throw new IllegalArgumentException("Unknown solve algorithm: " + name
                    + " (choose baseline or lab-histogram)");
        }
    }

    public record SolveOptions(
            Path referenceImage,
            boolean gif,
            boolean allowFlipped,
            double minimumScore,
            double minimumMargin,
            SolveAlgorithm algorithm) {
        public static final double DEFAULT_MINIMUM_SCORE =
                BoardSlotMatcher.PROVISIONAL_ACCEPTANCE_THRESHOLDS.minimumScore();
        public static final double DEFAULT_MINIMUM_MARGIN =
                BoardSlotMatcher.PROVISIONAL_ACCEPTANCE_THRESHOLDS.minimumMargin();

        public SolveOptions {
            Objects.requireNonNull(algorithm, "algorithm");
            if (!Double.isFinite(minimumScore) || minimumScore < 0 || minimumScore > 1
                    || !Double.isFinite(minimumMargin) || minimumMargin < 0 || minimumMargin > 1) {
                throw new IllegalArgumentException("Minimum score and margin must be numbers between 0 and 1.");
            }
        }

        public SolveOptions(Path referenceImage, boolean gif, boolean allowFlipped,
                double minimumScore, double minimumMargin) {
            this(referenceImage, gif, allowFlipped, minimumScore, minimumMargin, SolveAlgorithm.BASELINE);
        }

        public static SolveOptions defaults() {
            return new SolveOptions(
                    null, false, true, DEFAULT_MINIMUM_SCORE, DEFAULT_MINIMUM_MARGIN);
        }
    }

    private BoardSlotComputation boardSlotMatches(
            Path annotationDirectory,
            DatasetAnnotationTool.BoardPieceTraceReport boardTrace,
            Path referencePath,
            Mat reference,
            boolean referenceAlreadyAligned,
            DatasetAnnotationTool.ReferenceAlignment alignment,
            Mat workspace,
            List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces,
            DatasetAnnotationTool.EstimatedPieceSize workspacePieceSize,
            boolean allowFlipped,
            BoardSlotMatcher.AcceptanceThresholds acceptanceThresholds,
            SolveAlgorithm algorithm, boolean synthetic) throws IOException {
        Path boardPath = annotationDirectory.resolve("board-region.jpg");
        List<Path> missing = new ArrayList<>();
        if (!Files.isRegularFile(boardPath)) {
            missing.add(boardPath.getFileName());
        }
        if (!missing.isEmpty()) {
            String note = "Algorithm: " + algorithm.cliName()
                    + ". Board-slot matching was skipped because required annotation output is missing: "
                    + String.join(", ", missing.stream().map(Path::toString).toList())
                    + " " + acceptanceThresholds.note();
            BoardSlotReport report = new BoardSlotReport(
                    null, referencePath.toAbsolutePath().toString(), 0, false, note, List.of());
            progress.accept(note);
            return new BoardSlotComputation(report, null);
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            boolean verifiedAlignment = false;
            if (referenceAlreadyAligned && alignment != null
                    && alignment.boardFingerprint() != null && alignment.referenceFingerprint() != null) {
                verifiedAlignment = alignment.boardFingerprint().equals(RunCache.fileFingerprint(boardPath))
                        && alignment.referenceFingerprint().equals(RunCache.fileFingerprint(referencePath));
            }
            if (referenceAlreadyAligned && !verifiedAlignment) {
                progress.accept("The saved corrected-reference alignment could not be verified; "
                        + "registering the reference again.");
            }
            if (verifiedAlignment
                    && (board.cols() != reference.cols() || board.rows() != reference.rows())) {
                throw new IOException("The board-aligned reference dimensions do not match board-region.jpg: "
                        + referencePath);
            }
            BoardTraceData traces = readBoardTraces(JSON.valueToTree(boardTrace), annotationDirectory, board);
            BoardSlotMatcher.Result result = new BoardSlotMatcher(algorithm).match(
                    board, workspace, reference, traces.gaps(), pieces, canonicalPieces,
                    allowFlipped, acceptanceThresholds, verifiedAlignment);
            List<BoardSlotMatcher.BoardSlotMatch> matches = result.matches();
            String note = "Algorithm: " + algorithm.cliName() + ". " + result.note();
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
                            pieces, canonicalPieces, matches, synthetic);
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
            return new BoardSlotComputation(report, traces);
        } finally {
            board.release();
        }
    }

    private static SolveRenderer.Geometry rendererGeometry(
            SolveInputs inputs, Mat workspace, BoardTraceData traces, boolean hasSuggestions) throws IOException {
        DatasetAnnotationTool.Annotations annotations = inputs.annotations();
        List<SolveRenderer.PieceGeometry> pieces = annotations.pieceCandidates().stream().map(candidate -> {
            var bounds = candidate.rectifiedBounds();
            return new SolveRenderer.PieceGeometry(candidate.id(),
                    new SolveRenderer.Bounds(bounds.x(), bounds.y(), bounds.width(), bounds.height()),
                    renderPoints(candidate.rectifiedPolygon()),
                    candidate.polygon() == null ? List.of() : renderPoints(candidate.polygon()),
                    candidate.imageFile() == null || candidate.imageFile().isBlank()
                            ? Optional.empty()
                            : Optional.of(inputs.artifactDirectory().resolve(candidate.imageFile()).normalize()),
                    candidate.canonicalRotationDegrees());
        }).toList();
        Optional<SolveRenderer.BoardGeometry> board = Optional.empty();
        if (traces != null) {
            var traceReport = annotations.boardTrace();
            Optional<SolveRenderer.BoardToWorkspace> mapping = Optional.empty();
            if (hasSuggestions) {
                DatasetAnnotationTool.validateCorners(annotations.board(),
                        annotations.imageWidth(), annotations.imageHeight(), "board");
                DatasetAnnotationTool.validateCorners(annotations.loosePieceRegion(),
                        annotations.imageWidth(), annotations.imageHeight(), "loose-piece area");
                var value = PerspectiveCropper.boardToWorkspace(
                        DatasetAnnotationTool.toOpenCvPoints(annotations.board()),
                        DatasetAnnotationTool.toOpenCvPoints(annotations.loosePieceRegion()),
                        traceReport.boardWidth(), traceReport.boardHeight(), workspace.cols(), workspace.rows());
                mapping = Optional.of(new SolveRenderer.BoardToWorkspace(value.x(), value.y(), value.scale()));
            }
            List<SolveRenderer.SlotGeometry> slots = new ArrayList<>();
            for (int index = 0; index < traces.gaps().size(); index++) {
                var slot = traces.gaps().get(index);
                Rect bounds = slot.bounds();
                slots.add(new SolveRenderer.SlotGeometry(String.format("slot-%04d", index + 1),
                        new SolveRenderer.Bounds(bounds.x, bounds.y, bounds.width, bounds.height),
                        java.util.Arrays.stream(slot.polygon())
                                .map(point -> new SolveRenderer.Point(point.x, point.y)).toList(),
                        slot.confidence()));
            }
            board = Optional.of(new SolveRenderer.BoardGeometry(
                    inputs.artifactDirectory().resolve("board-region.jpg"),
                    traceReport.boardWidth(), traceReport.boardHeight(),
                    Optional.ofNullable(traces.pieceSize()).map(size -> new PieceSize(size.width(), size.height())),
                    mapping, slots));
        }
        return new SolveRenderer.Geometry(inputs.artifactDirectory(),
                Optional.ofNullable(annotations.estimatedPieceSize())
                        .map(size -> new PieceSize(size.width(), size.height())),
                pieces, board);
    }

    private static List<SolveRenderer.Point> renderPoints(List<DatasetAnnotationTool.PixelPoint> points) {
        return points.stream().map(point -> new SolveRenderer.Point(point.x(), point.y())).toList();
    }

    private static List<BoardSlotMatcher.BoardSlotMatch> bestBoardSlotSuggestions(
            List<BoardSlotMatcher.BoardSlotMatch> matches) {
        return matches.stream()
                .filter(BoardSlotMatcher.BoardSlotMatch::globallyAssigned)
                .sorted(java.util.Comparator.comparing(BoardSlotMatcher.BoardSlotMatch::slotId))
                .toList();
    }

    static BoardTraceData readBoardTraces(JsonNode report, Path annotationDirectory, Mat board)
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
                        || candidate.rectifiedPolygon().stream().anyMatch(java.util.Objects::isNull)
                        || (candidate.polygon() != null
                                && candidate.polygon().stream().anyMatch(java.util.Objects::isNull))) {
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

    record BoardSlotReport(
            String boardImage,
            String referenceImage,
            int slotCount,
            boolean colorAvailable,
            String note,
            List<BoardSlotMatcher.BoardSlotMatch> matches) {
    }

    private record BoardSlotComputation(BoardSlotReport report, BoardTraceData traces) {
    }

    record BoardTraceData(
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

    record SolveInputs(
            Path annotationDirectory, Path annotationsPath, String annotationFingerprint,
            DatasetAnnotationTool.Annotations annotations, Path artifactDirectory, Path referencePath,
            boolean referenceAlreadyAligned) {
    }

    record ComputedSolve(
            SolveData data, BoardSlotReport boardSlotReport, List<BoardSlotMatcher.BoardSlotMatch> suggestions) {
    }
}
