package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationTool;
import com.jigsaw.solver.image.internal.annotation.PuzzleArtwork;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.OptionalMetricSerializer;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.run.RunPublication;
import com.jigsaw.solver.image.internal.run.SolveRunStore;
import com.jigsaw.solver.image.internal.solve.AcceptanceThresholds;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import com.jigsaw.solver.image.internal.solve.ComputedSolve;
import com.jigsaw.solver.image.internal.solve.SolveInputs;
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
            AnnotationData.Annotations selection = reuseSavedRegions
                    ? tool.annotateSavedRegions(photo, photoPath, outputDirectory)
                    : tool.annotate(photo, photoPath, outputDirectory, selector);
            stages.accept(ProcessingStage.ANNOTATION_CACHE);
            progress.accept(reuseSavedRegions
                    ? "Using saved selections; checking for reusable results..."
                    : "Selections submitted; checking for reusable results...");
            RunCache.verifyFileUnchanged(photoPath, photoFingerprint);
            String input = annotationInput(photoPath, outputDirectory, photoFingerprint, selection);
            if (!force) {
                var cached = RunCache.find(outputDirectory, "annotations.json", input, true);
                if (cached.isPresent()) {
                    AnnotationData.Annotations existing =
                            JSON.treeToValue(cached.get(), AnnotationData.Annotations.class);
                    Path preview = outputDirectory.resolve(existing.artifactDirectory()).resolve("annotations-preview.jpg");
                    if (existing.referenceAvailable() != null
                            && existing.pieceCandidates() != null && Files.isRegularFile(preview)) {
                        RunCache.verifyFileUnchanged(photoPath, photoFingerprint);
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
                AnnotationData.Annotations processed = tool.process(photo, selection, run.temporaryDirectory());
                Path correctedReference = run.temporaryDirectory().resolve("reference-image-board-corrected.jpg");
                AnnotationData.ReferenceAlignment alignment = Files.isRegularFile(correctedReference)
                        ? new AnnotationData.ReferenceAlignment(
                                RunCache.fileFingerprint(run.temporaryDirectory().resolve("board-region.jpg")),
                                RunCache.fileFingerprint(correctedReference))
                        : null;
                AnnotationData.Annotations annotations = new AnnotationData.Annotations(
                        processed.photo(), processed.imageWidth(), processed.imageHeight(),
                        processed.board(), processed.loosePieceRegion(), processed.referenceImage(),
                        processed.referenceCorners(), processed.estimatedPieceSize(), processed.pieceCandidates(),
                        1, run.relativeDirectory(), processed.boardTrace(), alignment, null,
                        processed.referenceImage() != null || processed.referenceCorners() != null);
                stages.accept(ProcessingStage.PUBLISH_ANNOTATION);
                RunCache.verifyFileUnchanged(photoPath, photoFingerprint);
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
        return new SolveRunStore(this::loadSolveInputs, this::computeSolve, progress, stages, renderer).solve(annotationDirectory, options, force);
    }

    /** Computes matches from saved annotation artifacts without creating reports or animations. */
    public SolveData solveWithoutPublishing(Path annotationDirectory, SolveOptions options) throws IOException {
        SolveInputs inputs = loadSolveInputs(annotationDirectory, options);
        String fingerprint = solveArtifactsFingerprint(inputs);
        RunCache.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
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
        RunCache.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
        List<AlgorithmRun> results = new ArrayList<>();
        for (SolveAlgorithm algorithm : List.of(SolveAlgorithm.BASELINE, SolveAlgorithm.LAB_HISTOGRAM)) {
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

    /**
     * Measures solver computation on the same saved inputs, without publication or animation.
     * Each algorithm receives one untimed warmup. I/O failures are returned per algorithm.
     */
    public List<AlgorithmMeasurement> measureAlgorithms(Path annotationDirectory, SolveOptions options,
            String expectedAnnotationArtifacts, List<SolveAlgorithm> algorithms, int repetitions) throws IOException {
        Objects.requireNonNull(expectedAnnotationArtifacts, "expectedAnnotationArtifacts");
        Objects.requireNonNull(algorithms, "algorithms");
        if (repetitions < 1 || repetitions > 10 || algorithms.isEmpty()
                || algorithms.stream().anyMatch(Objects::isNull)
                || algorithms.stream().distinct().count() != algorithms.size()) {
            throw new IllegalArgumentException("Measurements require unique algorithms and 1 to 10 repetitions.");
        }
        SolveInputs inputs = loadSolveInputs(annotationDirectory, options);
        if (!expectedAnnotationArtifacts.equals(inputs.annotations().artifactDirectory())) {
            throw new IOException("Evaluation ground truth refers to a different annotation run.");
        }
        String fingerprint = solveArtifactsFingerprint(inputs);
        RunCache.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
        List<AlgorithmMeasurement> results = new ArrayList<>();
        for (SolveAlgorithm algorithm : algorithms) {
            SolveOptions selected = new SolveOptions(options.referenceImage(), options.gif(), options.allowFlipped(),
                    options.minimumScore(), options.minimumMargin(), algorithm);
            List<Long> samples = new ArrayList<>();
            SolveData first = null;
            boolean stable = true;
            String error = null;
            try {
                computeSolve(inputs, selected, null, null);
                for (int repeat = 0; repeat < repetitions; repeat++) {
                    long start = System.nanoTime();
                    SolveData data = computeSolve(inputs, selected, null, null).data();
                    samples.add(System.nanoTime() - start);
                    if (first == null) {
                        first = data;
                    } else if (!first.suggestions().equals(data.suggestions())) {
                        stable = false;
                    }
                }
            } catch (IOException exception) {
                error = exception.toString();
            }
            RunCache.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
            if (!fingerprint.equals(solveArtifactsFingerprint(inputs))) {
                throw new IOException("Solve inputs changed while measuring algorithms.");
            }
            results.add(new AlgorithmMeasurement(algorithm, first, samples, stable, error));
        }
        return List.copyOf(results);
    }

    private SolveInputs loadSolveInputs(Path annotationDirectory, SolveOptions options) throws IOException {
        Objects.requireNonNull(annotationDirectory, "annotationDirectory");
        Objects.requireNonNull(options, "options");
        stages.accept(ProcessingStage.SOLVE_INPUTS);
        annotationDirectory = annotationDirectory.toAbsolutePath().normalize();
        Path annotationsPath = annotationDirectory.resolve("annotations.json");
        String annotationFingerprint = RunCache.fileFingerprint(annotationsPath);
        AnnotationData.Annotations annotations = DatasetAnnotationTool.readAnnotations(annotationsPath);
        RunCache.verifyFileUnchanged(annotationsPath, annotationFingerprint);
        if (annotations == null || annotations.formatVersion() != 1
                || annotations.artifactDirectory() == null || annotations.boardTrace() == null
                || annotations.pieceCandidates() == null) {
            throw new IOException("Unsupported or incomplete annotation format: " + annotationsPath
                    + ". Create a new annotation run.");
        }
        if ("synthetic".equals(annotations.photo()) && annotations.cutStyle() == SyntheticPuzzle.CutStyle.RANDOM) {
            throw new IOException("Generated annotations must record the resolved cut style: " + annotationsPath);
        }
        annotations = normalizeSyntheticPieceRotations(annotations);
        Path artifactDirectory = RunPublication.resolveArtifactDirectory(annotationDirectory, annotations.artifactDirectory());
        PuzzleArtwork.Availability artwork = PuzzleArtwork.resolve(
                annotationDirectory, artifactDirectory, annotations.photo(), annotations.artworkAvailable());

        Path correctedReferencePath = artifactDirectory.resolve("reference-image-board-corrected.jpg");
        Path savedReferencePath = artifactDirectory.resolve("reference-image.jpg");
        if (Boolean.FALSE.equals(annotations.referenceAvailable())
                && (annotations.referenceImage() != null || annotations.referenceCorners() != null)) {
            throw new IOException("Annotations mark the reference unavailable but contain reference regions: "
                    + annotationsPath);
        }
        boolean referenceAvailable = annotations.referenceAvailable() != null
                ? annotations.referenceAvailable()
                : annotations.referenceImage() != null || annotations.referenceCorners() != null
                        || Files.isRegularFile(correctedReferencePath) || Files.isRegularFile(savedReferencePath);
        Path referencePath;
        if (options.referenceImage() != null) {
            referencePath = options.referenceImage();
        } else if (referenceAvailable) {
            referencePath = Files.isRegularFile(correctedReferencePath)
                    ? correctedReferencePath
                    : savedReferencePath;
        } else {
            referencePath = null;
        }
        referencePath = referencePath == null ? null : referencePath.toAbsolutePath().normalize();
        boolean referenceAlreadyAligned = referencePath != null
                && referencePath.equals(correctedReferencePath.toAbsolutePath().normalize());
        return new SolveInputs(annotationDirectory, annotationsPath, annotationFingerprint, annotations,
                artifactDirectory, referencePath, referenceAlreadyAligned, artwork);
    }

    private static AnnotationData.Annotations normalizeSyntheticPieceRotations(
            AnnotationData.Annotations annotations) {
        if (!"synthetic".equals(annotations.photo())) {
            return annotations;
        }
        // Older synthetic runs stored the generated rotation even though their cutouts were already rotated.
        var candidates = annotations.pieceCandidates().stream().map(candidate -> candidate == null ? null
                : new AnnotationData.PieceCandidateAnnotation(
                        candidate.id(), candidate.bounds(), candidate.polygon(), candidate.rectifiedBounds(),
                        candidate.rectifiedPolygon(), candidate.confidence(), candidate.contourPointCount(),
                        candidate.imageFile(), 0)).toList();
        return new AnnotationData.Annotations(
                annotations.photo(), annotations.imageWidth(), annotations.imageHeight(), annotations.board(),
                annotations.loosePieceRegion(), annotations.referenceImage(), annotations.referenceCorners(),
                annotations.estimatedPieceSize(), candidates, annotations.formatVersion(),
                annotations.artifactDirectory(), annotations.boardTrace(), annotations.referenceAlignment(),
                annotations.artworkAvailable(), annotations.referenceAvailable(), annotations.cutStyle());
    }

    private ComputedSolve computeSolve(
            SolveInputs inputs, SolveOptions options, SolveRenderer activeRenderer, Path animationPath)
            throws IOException {
        stages.accept(ProcessingStage.LOAD_SOLVE_DATA);
        Path workspacePath = inputs.artifactDirectory().resolve("loose-pieces-rectified.jpg");
        Mat workspace = OpenCvImages.readColor(workspacePath);
        Mat reference = null;
        List<PieceCandidate> pieces = new ArrayList<>();
        Map<String, Mat> canonicalPieces = new HashMap<>();
        try {
            if (inputs.referencePath() != null) {
                reference = OpenCvImages.readColor(inputs.referencePath());
            }
            pieces.addAll(createCandidates(inputs.annotations(), workspace));
            loadCanonicalPieceImages(inputs.annotations(), inputs.artifactDirectory(), canonicalPieces);

            stages.accept(ProcessingStage.MATCH_SLOTS);
            BoardMatchingStage.Result boardSlots =
                    BoardMatchingStage.process(new BoardMatchingStage.Input(
                            inputs.artifactDirectory(), inputs.annotations().boardTrace(),
                            inputs.referencePath(), reference, inputs.referenceAlreadyAligned(),
                            inputs.annotations().referenceAlignment(), workspace, pieces, canonicalPieces,
                            inputs.annotations().estimatedPieceSize(), options.allowFlipped(),
                            new AcceptanceThresholds(options.minimumScore(), options.minimumMargin()),
                            options.algorithm(), "synthetic".equals(inputs.annotations().photo()),
                            inputs.artwork().available()), progress,
                            "synthetic".equals(inputs.annotations().photo())
                                    && (inputs.annotations().cutStyle() == SyntheticPuzzle.CutStyle.CLASSIC
                                            || inputs.annotations().cutStyle() == SyntheticPuzzle.CutStyle.JITTERED_GRID));
            BoardSlotReport boardSlotReport = boardSlots.report();
            List<BoardSlotMatch> boardSlotSuggestions =
                    boardSlots.suggestions();
            SolveData data = new SolveData(inputs.annotationDirectory(), workspacePath,
                    inputs.referencePath(), workspace.cols(), workspace.rows(),
                    reference == null ? 0 : reference.cols(), reference == null ? 0 : reference.rows(),
                    pieces.stream().map(PieceCandidate::piece).toList(), boardSlotReport.slotCount(),
                    boardSlotReport.colorAvailable(), boardSlotReport.note(),
                    boardSlotReport.matches().stream().map(SlotMatch::from).toList(),
                    boardSlotSuggestions.stream().map(SlotMatch::from).toList(), boardSlotReport.assembly());
            if (activeRenderer != null) {
                stages.accept(ProcessingStage.WRITE_ANIMATION);
                SolveRenderer.Geometry geometry = rendererGeometry(
                        inputs, workspace, boardSlots.traces(), !boardSlotSuggestions.isEmpty());
                activeRenderer.render(new SolveRenderer.Request(animationPath, data, options.algorithm(),
                        options.gif(), geometry, progress));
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
        fingerprint.add(Boolean.toString(inputs.referencePath() != null));
        if (inputs.referencePath() != null) {
            fingerprint.addFile(inputs.referencePath());
        }
        inputs.artwork().addTo(fingerprint);
        return fingerprint.finish();
    }

    private static String annotationInput(
            Path photoPath, Path outputDirectory, String photoFingerprint,
            AnnotationData.Annotations selection) throws IOException {
        RunCache.Fingerprint input = RunCache.inputs("annotation");
        input.add(photoPath.toAbsolutePath().normalize().toString());
        input.add(outputDirectory.toAbsolutePath().normalize().toString());
        input.add(photoFingerprint);
        input.addJson(selection);
        return input.finish();
    }

    public record PieceSize(int width, int height) {
    }

    /** A point in the original photo's pixel coordinates. */
    public record AnnotationPoint(int x, int y) {
    }

    /** Corners are top-left, top-right, bottom-right, bottom-left; reference corners may be null. */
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

    /** A failed measurement contains its error and any samples collected before the failure. */
    public record AlgorithmMeasurement(SolveAlgorithm algorithm, SolveData data, List<Long> elapsedNanos,
            boolean stable, String error) {
        public AlgorithmMeasurement {
            elapsedNanos = List.copyOf(elapsedNanos);
        }
    }

    /** A solve result independent of publication; referenceImage is null and its dimensions are zero if absent. */
    public record SolveData(
            Path annotationDirectory, Path workspaceImage, Path referenceImage,
            int workspaceWidth, int workspaceHeight, int referenceWidth, int referenceHeight,
            List<PuzzlePiece> detectedPieces, int slotCount, boolean colorAvailable, String note,
            List<SlotMatch> candidates, List<SlotMatch> suggestions,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            com.jigsaw.solver.core.AssemblySummary assembly) {
        public SolveData(Path annotationDirectory, Path workspaceImage, Path referenceImage,
                int workspaceWidth, int workspaceHeight, int referenceWidth, int referenceHeight,
                List<PuzzlePiece> detectedPieces, int slotCount, boolean colorAvailable, String note,
                List<SlotMatch> candidates, List<SlotMatch> suggestions) {
            this(annotationDirectory, workspaceImage, referenceImage, workspaceWidth, workspaceHeight,
                    referenceWidth, referenceHeight, detectedPieces, slotCount, colorAvailable, note,
                    candidates, suggestions, null);
        }

        public SolveData {
            detectedPieces = List.copyOf(detectedPieces);
            candidates = List.copyOf(candidates);
            suggestions = List.copyOf(suggestions);
        }
    }

    /** Unmeasured score, shape, outside-slot and margin metrics are NaN (serialized as null). */
    public record SlotMatch(
            String slotId, String pieceId, double rotationDegrees,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class)
            double shapeOverlap,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class)
            double outsideSlotFraction,
            Double colorSimilarity,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class)
            double score,
            int rank,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class)
            double slotMargin,
            boolean globallyAssigned, Double targetX, Double targetY, boolean flipped, boolean eligible) {
        private static SlotMatch from(BoardSlotMatch match) {
            return new SlotMatch(match.slotId(), match.pieceId(), match.rotationDegrees(), match.shapeOverlap(),
                    match.outsideSlotFraction(), match.colorSimilarity(), match.score(), match.rank(),
                    match.slotMargin(), match.globallyAssigned(), match.targetX(), match.targetY(),
                    match.flipped(), match.eligible());
        }
    }

    public enum SolveAlgorithm {
        BASELINE("baseline"), LAB_HISTOGRAM("lab-histogram"), ZOLVER("zolver"), PUZZLESOLVER("puzzlesolver"),
        BEST_BUDDY("best-buddy"), LOOP_CONSTRAINTS("loop-constraints"), GENETIC("genetic");

        private final String cliName;

        SolveAlgorithm(String cliName) {
            this.cliName = cliName;
        }

        public String cliName() {
            return cliName;
        }

        public boolean isContourAssembly() {
            return this == PUZZLESOLVER || this == BEST_BUDDY || this == LOOP_CONSTRAINTS || this == GENETIC;
        }

        public boolean isAssembly() {
            return this == ZOLVER || isContourAssembly();
        }

        public static SolveAlgorithm fromCliName(String name) {
            for (SolveAlgorithm algorithm : values()) {
                if (algorithm.cliName.equals(name)) {
                    return algorithm;
                }
            }
            throw new IllegalArgumentException("Unknown solve algorithm: " + name
                    + " (choose baseline, lab-histogram, zolver, puzzlesolver, best-buddy, loop-constraints, or genetic)");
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
                AcceptanceThresholds.PROVISIONAL_DEFAULTS.minimumScore();
        public static final double DEFAULT_MINIMUM_MARGIN =
                AcceptanceThresholds.PROVISIONAL_DEFAULTS.minimumMargin();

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

    private static SolveRenderer.Geometry rendererGeometry(
            SolveInputs inputs, Mat workspace, BoardTraceStage.Result traces, boolean hasSuggestions) throws IOException {
        AnnotationData.Annotations annotations = inputs.annotations();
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
                pieces, board, "synthetic".equals(annotations.photo()));
    }

    private static List<SolveRenderer.Point> renderPoints(List<AnnotationData.PixelPoint> points) {
        return points.stream().map(point -> new SolveRenderer.Point(point.x(), point.y())).toList();
    }

    private static List<PieceCandidate> createCandidates(
            AnnotationData.Annotations annotations, Mat workspace) throws IOException {
        List<PieceCandidate> result = new ArrayList<>();
        Set<String> candidateIds = new HashSet<>();
        try {
            for (AnnotationData.PieceCandidateAnnotation candidate : annotations.pieceCandidates()) {
                if (candidate == null || candidate.id() == null || candidate.rectifiedBounds() == null
                        || candidate.rectifiedPolygon() == null || candidate.rectifiedPolygon().size() < 3
                        || candidate.contourPointCount() < 3 || !candidateIds.add(candidate.id())
                        || candidate.rectifiedPolygon().stream().anyMatch(java.util.Objects::isNull)
                        || (candidate.polygon() != null
                                && candidate.polygon().stream().anyMatch(java.util.Objects::isNull))) {
                    throw new IOException("Annotation contains an incomplete piece candidate.");
                }
                AnnotationData.PixelBounds pixelBounds = candidate.rectifiedBounds();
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
            AnnotationData.Annotations annotations,
            Path annotationDirectory,
            Map<String, Mat> result) throws IOException {
        for (AnnotationData.PieceCandidateAnnotation candidate : annotations.pieceCandidates()) {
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

}
