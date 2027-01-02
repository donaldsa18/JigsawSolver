package com.jigsaw.solver.image;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.internal.annotation.DatasetAnnotationTool;
import com.jigsaw.solver.image.internal.board.BoardBackgroundRemover;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.OptionalMetricSerializer;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.run.RunPublication;
import com.jigsaw.solver.image.internal.run.SolveRunStore;
import com.jigsaw.solver.image.internal.solve.BoardMatchingStage;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import com.jigsaw.solver.image.internal.solve.BoardSlotReport;
import com.jigsaw.solver.image.internal.solve.BoardTraceStage;
import com.jigsaw.solver.image.internal.solve.ComputedSolve;
import com.jigsaw.solver.image.internal.solve.PreparedPuzzle;
import com.jigsaw.solver.image.internal.solve.ReadinessView;
import com.jigsaw.solver.image.internal.solve.SolveInputLoader;
import com.jigsaw.solver.image.internal.solve.SolveInputs;
import com.jigsaw.solver.image.internal.solve.pipeline.SolverDispatcher;

public final class JigsawImageService {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Consumer<String> progress;
    private final Consumer<ProcessingStage> stages;
    private final SolveRenderer renderer;

    public JigsawImageService() {
        this(message -> {
        });
    }

    public JigsawImageService(Consumer<String> progress) {
        this(progress, stage -> {
        });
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

    /**
     * Stage-start notifications for file-backed operations. Annotation notifications identify
     * ordered progress boundaries, not resumable checkpoints; failures are reported by the
     * operation rather than a completion event.
     */
    public enum ProcessingStage {
        ANNOTATION_INPUT, REGION_SELECTION, SAVED_REGIONS, ANNOTATION_CACHE, RECTIFY_WORKSPACE, DETECT_PIECES, CUT_PIECES, PREPARE_BOARD, REFINE_BOARD, TRACE_BOARD, WRITE_PREVIEWS, PUBLISH_ANNOTATION, SOLVE_INPUTS, LOAD_SOLVE_DATA, MATCH_SLOTS, WRITE_ANIMATION, PUBLISH_SOLVE
    }

    /** Selects the loose-piece annotation strategy, independently of the solver. */
    public enum AnnotationAlgorithm {
        GRABCUT("grabcut"), AUTO("auto"), THRESHOLD("threshold");

        private final String cliName;

        AnnotationAlgorithm(String cliName) {
            this.cliName = cliName;
        }

        public String cliName() {
            return cliName;
        }

        public static AnnotationAlgorithm fromCliName(String name) {
            for (AnnotationAlgorithm algorithm : values()) {
                if (algorithm.cliName.equals(name)) {
                    return algorithm;
                }
            }
            throw new IllegalArgumentException("Unknown annotation algorithm: " + name
                    + " (expected grabcut, auto or threshold)");
        }
    }

    /** Selects how loose pieces resting on the board are detected. */
    public enum BoardAnnotationAlgorithm {
        THRESHOLD("threshold"), SHADOW("shadow"), REFERENCE("reference"), TABLE("table"), NONE("none");

        public static final BoardAnnotationAlgorithm DEFAULT = TABLE;

        private final String cliName;

        BoardAnnotationAlgorithm(String cliName) {
            this.cliName = cliName;
        }

        public String cliName() {
            return cliName;
        }

        public static BoardAnnotationAlgorithm fromCliName(String name) {
            for (BoardAnnotationAlgorithm algorithm : values()) {
                if (algorithm.cliName.equals(name)) {
                    return algorithm;
                }
            }
            throw new IllegalArgumentException("Unknown board annotation algorithm: " + name
                    + " (expected table, threshold, shadow, reference or none)");
        }
    }

    /** Selects a separate board-outline preview; the experimental option never changes solver inputs. */
    public enum BoardOutlineAlgorithm {
        STANDARD("standard"), INTERLOCK_PHOTO("interlock-photo");

        private final String cliName;

        BoardOutlineAlgorithm(String cliName) {
            this.cliName = cliName;
        }

        public String cliName() {
            return cliName;
        }

        public static BoardOutlineAlgorithm fromCliName(String name) {
            for (BoardOutlineAlgorithm algorithm : values()) {
                if (algorithm.cliName.equals(name)) {
                    return algorithm;
                }
            }
            throw new IllegalArgumentException("Unknown board outline algorithm: " + name
                    + " (expected standard or interlock-photo)");
        }
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector)
            throws IOException {
        return annotate(photoPath, outputDirectory, selector, false);
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force)
            throws IOException {
        Objects.requireNonNull(selector, "selector");
        return annotate(photoPath, outputDirectory, selector, force, AnnotationAlgorithm.GRABCUT);
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force,
            AnnotationAlgorithm algorithm) throws IOException {
        return annotate(photoPath, outputDirectory, selector, force, algorithm, BoardAnnotationAlgorithm.DEFAULT);
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm) throws IOException {
        return annotate(photoPath, outputDirectory, selector, force, algorithm, boardAlgorithm,
                BoardOutlineAlgorithm.STANDARD);
    }

    public AnnotationResult annotate(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm) throws IOException {
        Objects.requireNonNull(selector, "selector");
        return annotate(photoPath, outputDirectory, selector, false, true, force, algorithm, boardAlgorithm,
                outlineAlgorithm);
    }

    /** Annotates with new selections without loading regions saved for an earlier photo. */
    public AnnotationResult annotateFresh(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm) throws IOException {
        return annotateFresh(photoPath, outputDirectory, selector, force, algorithm, boardAlgorithm,
                BoardOutlineAlgorithm.STANDARD);
    }

    public AnnotationResult annotateFresh(Path photoPath, Path outputDirectory, RegionSelector selector, boolean force,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm) throws IOException {
        Objects.requireNonNull(selector, "selector");
        return annotate(photoPath, outputDirectory, selector, false, false, force, algorithm, boardAlgorithm,
                outlineAlgorithm);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory) throws IOException {
        return annotateSaved(photoPath, outputDirectory, false);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory, boolean force) throws IOException {
        return annotateSaved(photoPath, outputDirectory, force, AnnotationAlgorithm.GRABCUT);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory, boolean force,
            AnnotationAlgorithm algorithm) throws IOException {
        return annotateSaved(photoPath, outputDirectory, force, algorithm, BoardAnnotationAlgorithm.DEFAULT);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory, boolean force,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm) throws IOException {
        return annotateSaved(photoPath, outputDirectory, force, algorithm, boardAlgorithm,
                BoardOutlineAlgorithm.STANDARD);
    }

    public AnnotationResult annotateSaved(Path photoPath, Path outputDirectory, boolean force,
            AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm)
            throws IOException {
        return annotate(photoPath, outputDirectory, null, true, true, force, algorithm, boardAlgorithm,
                outlineAlgorithm);
    }

    /** Reprocess saved regions using independently supplied board-image grid dimensions. */
    public AnnotationResult annotateSavedWithGrid(Path photoPath, Path outputDirectory, boolean force,
            int rows, int columns) throws IOException {
        return annotate(photoPath, outputDirectory, null, true, true, force, AnnotationAlgorithm.GRABCUT,
                BoardAnnotationAlgorithm.DEFAULT, BoardOutlineAlgorithm.STANDARD,
                new GridHint(null, rows, columns));
    }

    private AnnotationResult annotate(
            Path photoPath, Path outputDirectory, RegionSelector selector, boolean reuseSavedRegions,
            boolean loadPrevious, boolean force, AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm)
            throws IOException {
        return annotate(photoPath, outputDirectory, selector, reuseSavedRegions, loadPrevious, force,
                algorithm, boardAlgorithm, outlineAlgorithm, null);
    }

    private AnnotationResult annotate(
            Path photoPath, Path outputDirectory, RegionSelector selector, boolean reuseSavedRegions,
            boolean loadPrevious, boolean force, AnnotationAlgorithm algorithm, BoardAnnotationAlgorithm boardAlgorithm,
            BoardOutlineAlgorithm outlineAlgorithm, GridHint correctedGrid)
            throws IOException {
        Objects.requireNonNull(photoPath, "photoPath");
        Objects.requireNonNull(outputDirectory, "outputDirectory");
        Objects.requireNonNull(algorithm, "algorithm");
        Objects.requireNonNull(boardAlgorithm, "boardAlgorithm");
        Objects.requireNonNull(outlineAlgorithm, "outlineAlgorithm");
        stages.accept(ProcessingStage.ANNOTATION_INPUT);
        outputDirectory = outputDirectory.toAbsolutePath().normalize();
        String photoFingerprint = RunCache.fileFingerprint(photoPath);
        Mat photo = OpenCvImages.readColor(photoPath);
        try {
            DatasetAnnotationTool tool = new DatasetAnnotationTool(progress, stages);
            stages.accept(reuseSavedRegions ? ProcessingStage.SAVED_REGIONS : ProcessingStage.REGION_SELECTION);
            AnnotationData.Annotations selection = reuseSavedRegions
                    ? tool.annotateSavedRegions(photo, photoPath, outputDirectory)
                    : tool.annotate(photo, photoPath, outputDirectory, selector, loadPrevious);
            if (correctedGrid != null && selection.confirmedPieceCount() != null
                    && (long) correctedGrid.rows() * correctedGrid.columns() != selection.confirmedPieceCount()) {
                throw new IllegalArgumentException("Grid dimensions conflict with the confirmed puzzle piece count.");
            }
            if (selector != null && selector.requiresPuzzlePieceCountConfirmation()) {
                boolean nominal = selector.puzzlePieceCountIsNominal();
                Integer previousCount = nominal ? selection.nominalPieceCount() : selection.confirmedPieceCount();
                AnnotationPreview box = previousCount == null
                        && selector.requiresBoxPieceCountPreview()
                                ? boxPreview(photo, selection.referenceObjectCorners() == null
                                        ? null
                                        : selection.referenceObjectCorners().stream()
                                                .map(point -> new AnnotationPoint(point.x(), point.y())).toList())
                                : null;
                Integer count = selector.confirmPuzzlePieceCount(previousCount, box);
                if (count != null && count < 1) {
                    throw new IOException("Puzzle piece count must be a positive integer when supplied.");
                }
                selection = nominal ? selection.withNominalPieceCount(count) : selection.withConfirmedPieceCount(count);
                progress.accept(count == null
                        ? "Puzzle piece count is unknown."
                        : (nominal ? "Approximate" : "Known") + " puzzle piece count: " + count + ".");
            }
            stages.accept(ProcessingStage.ANNOTATION_CACHE);
            progress.accept(reuseSavedRegions
                    ? "Using saved selections; checking for reusable results..."
                    : "Selections submitted; checking for reusable results...");
            RunCache.verifyFileUnchanged(photoPath, photoFingerprint);
            String input = annotationInput(photoPath, outputDirectory, photoFingerprint, selection, algorithm,
                    boardAlgorithm, outlineAlgorithm, correctedGrid);
            if (!force) {
                var cached = RunCache.find(outputDirectory, "annotations.json", input, true);
                if (cached.isPresent()) {
                    AnnotationData.Annotations existing = JSON.treeToValue(cached.get(),
                            AnnotationData.Annotations.class);
                    Path preview = outputDirectory.resolve(existing.artifactDirectory())
                            .resolve("annotations-preview.jpg");
                    if (existing.referenceAvailable() != null
                            && existing.pieceCandidates() != null && existing.coordinateMetadata() != null
                            && Files.isRegularFile(preview)) {
                        RunCache.verifyFileUnchanged(photoPath, photoFingerprint);
                        if (!input.equals(
                                annotationInput(photoPath, outputDirectory, photoFingerprint, selection, algorithm,
                                        boardAlgorithm, outlineAlgorithm, correctedGrid))) {
                            throw new IOException("Annotation inputs changed while checking cached results.");
                        }
                        progress.accept("Reusing cached annotation results; inputs and outputs are unchanged.");
                        return new AnnotationResult(existing.pieceCandidates().size(),
                                Optional.ofNullable(existing.estimatedPieceSize())
                                        .map(size -> new PieceSize(size.width(), size.height())),
                                preview);
                    }
                }
            }
            progress.accept("Detecting pieces and preparing annotation images...");
            try (RunPublication run = new RunPublication(outputDirectory, "annotation")) {
                AnnotationData.Annotations processed = tool.process(photo, selection, run.temporaryDirectory(),
                        algorithm, boardAlgorithm, outlineAlgorithm, correctedGrid);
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
                        processed.referenceImage() != null || processed.referenceCorners() != null,
                        null, processed.coordinateMetadata(), algorithm.cliName(), processed.annotationMethod(),
                        boardAlgorithm.cliName(), processed.referenceObjectCorners(), processed.confirmedPieceCount(),
                        processed.nominalPieceCount());
                stages.accept(ProcessingStage.PUBLISH_ANNOTATION);
                RunCache.verifyFileUnchanged(photoPath, photoFingerprint);
                if (!input
                        .equals(annotationInput(photoPath, outputDirectory, photoFingerprint, selection, algorithm,
                                boardAlgorithm, outlineAlgorithm, correctedGrid))) {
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
        if (renderer == null && java.util.ServiceLoader.load(SolveRenderer.class).findFirst().isEmpty()) {
            PuzzleReadiness readiness = inspectReadiness(annotationDirectory, options);
            if (!readiness.ready()) {
                throw new PuzzleNotReadyException(readiness);
            }
        }
        return new SolveRunStore(this::loadSolveInputs, this::computeSolve, progress, stages, renderer)
                .solve(annotationDirectory, options, force);
    }

    /** Inspects saved inputs without assembly, rendering or publication. */
    public PuzzleReadiness inspectReadiness(Path annotationDirectory, SolveOptions options) throws IOException {
        SolveInputs inputs = loadSolveInputs(annotationDirectory, options);
        String fingerprint = solveArtifactsFingerprint(inputs);
        try (PreparedAssets assets = prepareAssets(inputs, options)) {
            RunCache.verifyFileUnchanged(inputs.annotationsPath(), inputs.annotationFingerprint());
            if (!fingerprint.equals(solveArtifactsFingerprint(inputs))) {
                throw new IOException("Solve inputs changed during readiness inspection.");
            }
            return assets.readiness;
        }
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
                    options.minimumScore(), options.minimumMargin(), algorithm, options.colorCheck(),
                    options.gridHint());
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
        return new SolveInputLoader().load(annotationDirectory, options.referenceImage());
    }

    private ComputedSolve computeSolve(
            SolveInputs inputs, SolveOptions options, SolveRenderer activeRenderer, Path animationPath)
            throws IOException {
        stages.accept(ProcessingStage.LOAD_SOLVE_DATA);
        Path workspacePath = inputs.artifactDirectory().resolve("loose-pieces-rectified.jpg");
        Mat reference = null;
        try (PreparedAssets assets = prepareAssets(inputs, options)) {
            if (!assets.readiness.ready()) {
                throw new PuzzleNotReadyException(assets.readiness);
            }
            Mat workspace = assets.workspace;
            List<PieceCandidate> pieces = assets.pieces;
            if (inputs.referencePath() != null) {
                reference = OpenCvImages.readColor(inputs.referencePath());
            }

            stages.accept(ProcessingStage.MATCH_SLOTS);
            BoardMatchingStage.Result boardSlots = SolverDispatcher.process(assets.input, assets.prepared, progress);
            BoardSlotReport boardSlotReport = boardSlots.report();
            List<BoardSlotMatch> boardSlotSuggestions = boardSlots.suggestions();
            String note = boardSlotReport.note();
            if (options.gridHint() != null && options.gridHint().useEstimate()
                    && assets.readiness.grid() != null
                    && assets.readiness.grid().provenance() != PuzzleReadiness.GridProvenance.EXACT) {
                note += " Warning: puzzle grid dimensions are an unverified estimate; results may be incorrect.";
            }
            SolveData data = new SolveData(inputs.annotationDirectory(), workspacePath,
                    inputs.referencePath(), workspace.cols(), workspace.rows(),
                    reference == null ? 0 : reference.cols(), reference == null ? 0 : reference.rows(),
                    pieces.stream().map(PieceCandidate::piece).toList(), boardSlotReport.slotCount(),
                    boardSlotReport.colorAvailable(), note,
                    boardSlotReport.matches().stream().map(SlotMatch::from).toList(),
                    boardSlotSuggestions.stream().map(SlotMatch::from).toList(),
                    boardSlotReport.assembly(), boardSlotReport.validation(),
                    options.colorCheck()
                            ? com.jigsaw.solver.image.internal.solve.ColorChecker.check(
                                    inputs, assets.prepared, boardSlotSuggestions)
                            : null);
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
            if (reference != null) {
                reference.release();
            }
        }
    }

    private PreparedAssets prepareAssets(SolveInputs inputs, SolveOptions options) throws IOException {
        PreparedAssets assets = new PreparedAssets();
        try {
            try {
                assets.workspace = OpenCvImages
                        .readColor(inputs.artifactDirectory().resolve("loose-pieces-rectified.jpg"));
            } catch (IOException exception) {
                assets.workspace = new Mat();
                assets.annotationIssues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.MISSING_WORKSPACE,
                        exception.getMessage(), "Restore the rectified workspace or reannotate the puzzle."));
            }
            var coordinates = inputs.annotations().coordinateMetadata();
            if (coordinates != null && !assets.workspace.empty()
                    && (coordinates.photoToWorkspace().targetWidth() != assets.workspace.cols()
                            || coordinates.photoToWorkspace().targetHeight() != assets.workspace.rows())) {
                assets.annotationIssues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.INVALID_SCALE,
                        "Persisted coordinate dimensions do not match the rectified workspace.",
                        "Restore the corresponding workspace or reannotate; do not reuse stale transforms."));
            }
            assets.pieces.addAll(createCandidates(inputs.annotations(), assets.workspace, assets.annotationIssues));
            loadCanonicalPieceImages(inputs.annotations(), inputs.artifactDirectory(), assets.cutouts, assets.images);
            Path boardPath = inputs.artifactDirectory().resolve("board-region.jpg");
            assets.board = Files.isRegularFile(boardPath)
                    ? Imgcodecs.imread(boardPath.toAbsolutePath().toString(), Imgcodecs.IMREAD_COLOR)
                    : new Mat();
            String foregroundProblem = null;
            if (!assets.board.empty()) {
                try {
                    assets.foreground = BoardTraceStage.readForeground(inputs.artifactDirectory(), assets.board);
                    assets.occlusion = BoardTraceStage.readOcclusion(inputs.artifactDirectory(), assets.board);
                } catch (IOException exception) {
                    foregroundProblem = exception.getMessage();
                    if (assets.foreground != null) {
                        assets.foreground.release();
                        assets.foreground = null;
                    }
                    if (assets.occlusion != null) {
                        assets.occlusion.release();
                        assets.occlusion = null;
                    }
                }
            }
            assets.input = new BoardMatchingStage.Input(inputs.artifactDirectory(), inputs.annotations().boardTrace(),
                    inputs.referencePath(), assets.pieces, assets.images, inputs.annotations().estimatedPieceSize(),
                    options.algorithm(), "synthetic".equals(inputs.annotations().photo()), inputs.artwork().available(),
                    coordinates, inputs.annotations().pieceCandidates());
            var ids = inputs.annotations().pieceCandidates().stream()
                    .map(candidate -> candidate == null ? null : candidate.id()).toList();
            assets.prepared = BoardMatchingStage.prepare(
                    assets.input, assets.board, assets.foreground, assets.cutouts, ids, assets.occlusion);
            boolean boardOccluded = assets.occlusion != null && Core.countNonZero(assets.occlusion) > 0;
            assets.readiness = ReadinessView.from(assets.prepared.readiness(), inputs.annotations(),
                    boardOccluded, assets.board.empty(), foregroundProblem, assets.annotationIssues,
                    options.gridHint());
            return assets;
        } catch (IOException | RuntimeException | Error exception) {
            assets.close();
            throw exception;
        }
    }

    private static final class PreparedAssets implements AutoCloseable {
        Mat workspace;
        Mat board;
        Mat foreground;
        Mat occlusion;
        final List<PieceCandidate> pieces = new ArrayList<>();
        final List<PuzzleReadiness.Issue> annotationIssues = new ArrayList<>();
        final List<Mat> cutouts = new ArrayList<>();
        final Map<String, Mat> images = new HashMap<>();
        BoardMatchingStage.Input input;
        PreparedPuzzle prepared;
        PuzzleReadiness readiness;

        @Override
        public void close() {
            if (workspace != null) {
                workspace.release();
            }
            if (board != null) {
                board.release();
            }
            if (foreground != null) {
                foreground.release();
            }
            if (occlusion != null) {
                occlusion.release();
            }
            pieces.forEach(piece -> {
                if (piece != null) {
                    piece.close();
                }
            });
            cutouts.forEach(image -> {
                if (image != null) {
                    image.release();
                }
            });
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
            AnnotationData.Annotations selection, AnnotationAlgorithm algorithm,
            BoardAnnotationAlgorithm boardAlgorithm, BoardOutlineAlgorithm outlineAlgorithm, GridHint correctedGrid)
            throws IOException {
        RunCache.Fingerprint input = RunCache.inputs("annotation");
        input.add(photoPath.toAbsolutePath().normalize().toString());
        input.add(outputDirectory.toAbsolutePath().normalize().toString());
        input.add(photoFingerprint);
        ObjectNode selectionInputs = JSON.valueToTree(selection);
        input.addJson(selectionInputs);
        input.add(algorithm.cliName());
        input.add(boardAlgorithm.cliName());
        input.add(outlineAlgorithm.cliName());
        if (correctedGrid != null) {
            input.add("corrected-grid");
            input.addJson(JSON.valueToTree(correctedGrid));
        }
        return input.finish();
    }

    public record PieceSize(int width, int height) {
    }

    /** A point in the original photo's pixel coordinates. */
    public record AnnotationPoint(int x, int y) {
    }

    /**
     * Validates a loose-piece region in original-photo pixel coordinates without processing an image.
     * The region must be a nonzero-area simple polygon with at least three distinct points inside
     * the image; concave polygons are allowed.
     *
     * @throws IOException if the polygon is invalid
     */
    public static void validateLoosePieceRegion(List<AnnotationPoint> points, int imageWidth, int imageHeight)
            throws IOException {
        DatasetAnnotationTool.validateLoosePieceRegion(
                DatasetAnnotationTool.toPixelPoints(points), imageWidth, imageHeight);
    }

    /** Board/reference corners are ordered clockwise; the loose-piece region is a simple polygon. */
    public record AnnotationRegions(
            List<AnnotationPoint> board,
            List<AnnotationPoint> loosePieceRegion,
            List<AnnotationPoint> referenceCorners,
            List<AnnotationPoint> referenceObjectCorners) {
        public AnnotationRegions(List<AnnotationPoint> board, List<AnnotationPoint> loosePieceRegion,
                List<AnnotationPoint> referenceCorners) {
            this(board, loosePieceRegion, referenceCorners, null);
        }

        public AnnotationRegions {
            board = List.copyOf(board);
            loosePieceRegion = List.copyOf(loosePieceRegion);
            referenceCorners = referenceCorners == null ? null : List.copyOf(referenceCorners);
            referenceObjectCorners = referenceObjectCorners == null ? null : List.copyOf(referenceObjectCorners);
        }
    }

    static AnnotationPreview boxPreview(Mat photo, List<AnnotationPoint> corners) throws IOException {
        if (corners == null) {
            return null;
        }
        MatOfPoint polygon = new MatOfPoint(corners.stream()
                .map(point -> new Point(point.x(), point.y())).toArray(Point[]::new));
        Mat mask = null;
        Mat region = null;
        Mat source = null;
        Mat resized = new Mat();
        MatOfByte encoded = new MatOfByte();
        try {
            Rect bounds = Imgproc.boundingRect(polygon);
            source = photo.submat(bounds);
            region = new Mat(bounds.height, bounds.width, photo.type(), Scalar.all(255));
            mask = Mat.zeros(bounds.height, bounds.width, org.opencv.core.CvType.CV_8UC1);
            Imgproc.fillPoly(mask, List.of(polygon), Scalar.all(255), Imgproc.LINE_8, 0,
                    new Point(-bounds.x, -bounds.y));
            source.copyTo(region, mask);
            double scale = Math.min(1, 2400.0 / Math.max(bounds.width, bounds.height));
            Imgproc.resize(region, resized, new Size(
                    Math.max(1, Math.round(bounds.width * scale)), Math.max(1, Math.round(bounds.height * scale))),
                    0, 0, scale > 1 ? Imgproc.INTER_CUBIC : Imgproc.INTER_AREA);
            if (!Imgcodecs.imencode(".png", resized, encoded)) {
                throw new IOException("Could not encode the box piece-count preview.");
            }
            return new AnnotationPreview(encoded.toArray(), bounds.width, bounds.height);
        } finally {
            polygon.release();
            if (mask != null) {
                mask.release();
            }
            if (region != null) {
                region.release();
            }
            if (source != null) {
                source.release();
            }
            resized.release();
            encoded.release();
        }
    }

    /** A scaled PNG preview and the dimensions of the original photo. */
    public record AnnotationPreview(byte[] png, int sourceWidth, int sourceHeight) {
        public AnnotationPreview {
            png = png.clone();
        }

        @Override
        public byte[] png() {
            return png.clone();
        }
    }

    /** A heuristic preview check, not a guarantee of correct board segmentation. */
    public record BoardSampleWarning(boolean outsidePhoto, boolean inconsistentSamples,
            List<CoordinatePoint> board, List<CoordinatePoint> expandedOutline, List<BoardSample> samples) {
        public BoardSampleWarning {
            board = List.copyOf(board);
            expandedOutline = List.copyOf(expandedOutline);
            samples = List.copyOf(samples);
        }

        public BoardSampleWarning(boolean outsidePhoto, boolean inconsistentSamples) {
            this(outsidePhoto, inconsistentSamples, List.of(), List.of(), List.of());
        }

        public boolean unreliable() {
            return outsidePhoto || inconsistentSamples;
        }
    }

    /** Sample outline in preview pixels and off-photo distances in original-photo pixels. */
    public record BoardSample(List<CoordinatePoint> outline, boolean tooVaried, boolean differentColor,
            double offLeft, double offTop, double offRight, double offBottom) {
        public BoardSample {
            outline = List.copyOf(outline);
        }

        public boolean offPhoto() {
            return offLeft > 0 || offTop > 0 || offRight > 0 || offBottom > 0;
        }

        public boolean failed() {
            return offPhoto() || tooVaried || differentColor;
        }
    }

    /** Inspects preview-scale corner samples; coordinates are in preview pixels. */
    public static BoardSampleWarning inspectBoardSamples(AnnotationPreview preview, List<AnnotationPoint> board)
            throws IOException {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(board, "board");
        OpenCvImages.loadRuntime();
        MatOfByte encoded = new MatOfByte(preview.png());
        Mat image = Imgcodecs.imdecode(encoded, Imgcodecs.IMREAD_COLOR);
        try {
            if (image.empty()) {
                throw new IOException("Could not decode the annotation preview for board sample inspection.");
            }
            Point[] corners = board.stream().map(point -> new Point(point.x(), point.y())).toArray(Point[]::new);
            var inspection = BoardBackgroundRemover.inspectSamples(image, corners);
            Point[] sourceCorners = board.stream().map(point -> new Point(
                    Math.min(preview.sourceWidth() - 1,
                            Math.round((double) point.x() * preview.sourceWidth() / image.cols())),
                    Math.min(preview.sourceHeight() - 1,
                            Math.round((double) point.y() * preview.sourceHeight() / image.rows()))))
                    .toArray(Point[]::new);
            double sx = (double) (preview.sourceWidth() - 1) / Math.max(1, image.cols() - 1);
            double sy = (double) (preview.sourceHeight() - 1) / Math.max(1, image.rows() - 1);
            List<BoardSample> samples = inspection.samples().stream().map(sample -> {
                double minX = sample.outline().stream().mapToDouble(CoordinatePoint::x).min().orElseThrow();
                double maxX = sample.outline().stream().mapToDouble(CoordinatePoint::x).max().orElseThrow();
                double minY = sample.outline().stream().mapToDouble(CoordinatePoint::y).min().orElseThrow();
                double maxY = sample.outline().stream().mapToDouble(CoordinatePoint::y).max().orElseThrow();
                return new BoardSample(sample.outline(), sample.tooVaried(), sample.differentColor(),
                        Math.max(0, -minX * sx), Math.max(0, -minY * sy),
                        Math.max(0, maxX * sx - (preview.sourceWidth() - 1)),
                        Math.max(0, maxY * sy - (preview.sourceHeight() - 1)));
            }).toList();
            return new BoardSampleWarning(BoardBackgroundRemover.expandedContextOutsidePhoto(
                    sourceCorners, preview.sourceWidth(), preview.sourceHeight()), inspection.inconsistentSamples(),
                    board.stream().map(point -> new CoordinatePoint(point.x(), point.y())).toList(),
                    inspection.expandedOutline(), samples);
        } finally {
            encoded.release();
            image.release();
        }
    }

    @FunctionalInterface
    public interface RegionSelector {
        /** Select regions synchronously; the saved reference corners may be absent. */
        AnnotationRegions select(AnnotationPreview preview, Optional<AnnotationRegions> previous) throws IOException;

        default boolean requiresPuzzlePieceCountConfirmation() {
            return false;
        }

        /** Whether the selected count is a nominal estimate rather than an independently confirmed total. */
        default boolean puzzlePieceCountIsNominal() {
            return false;
        }

        /** Return the count or null if unknown; cancellation must throw an IOException. */
        default Integer confirmPuzzlePieceCount(Integer previousCount) throws IOException {
            return null;
        }

        default boolean requiresBoxPieceCountPreview() {
            return false;
        }

        /** Optional bounded source-resolution box crop; OCR suggestions still require user acceptance. */
        default Integer confirmPuzzlePieceCount(Integer previousCount, AnnotationPreview box) throws IOException {
            return confirmPuzzlePieceCount(previousCount);
        }
    }

    public record AnnotationResult(int pieceCandidateCount, Optional<PieceSize> estimatedPieceSize, Path previewPath) {
    }

    public record SolveResult(int suggestionCount, Path matchReport, Path animation) {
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
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) com.jigsaw.solver.core.AssemblySummary assembly,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) com.jigsaw.solver.core.AssemblyValidation validation,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) ColorCheckReport colorCheck) {
        public SolveData(Path annotationDirectory, Path workspaceImage, Path referenceImage,
                int workspaceWidth, int workspaceHeight, int referenceWidth, int referenceHeight,
                List<PuzzlePiece> detectedPieces, int slotCount, boolean colorAvailable, String note,
                List<SlotMatch> candidates, List<SlotMatch> suggestions,
                com.jigsaw.solver.core.AssemblySummary assembly,
                com.jigsaw.solver.core.AssemblyValidation validation) {
            this(annotationDirectory, workspaceImage, referenceImage, workspaceWidth, workspaceHeight,
                    referenceWidth, referenceHeight, detectedPieces, slotCount, colorAvailable, note,
                    candidates, suggestions, assembly, validation, null);
        }
        public SolveData(Path annotationDirectory, Path workspaceImage, Path referenceImage,
                int workspaceWidth, int workspaceHeight, int referenceWidth, int referenceHeight,
                List<PuzzlePiece> detectedPieces, int slotCount, boolean colorAvailable, String note,
                List<SlotMatch> candidates, List<SlotMatch> suggestions,
                com.jigsaw.solver.core.AssemblySummary assembly) {
            this(annotationDirectory, workspaceImage, referenceImage, workspaceWidth, workspaceHeight,
                    referenceWidth, referenceHeight, detectedPieces, slotCount, colorAvailable, note,
                    candidates, suggestions, assembly, null);
        }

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
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class) double shapeOverlap,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class) double outsideSlotFraction,
            Double colorSimilarity,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class) double score,
            int rank,
            @com.fasterxml.jackson.databind.annotation.JsonSerialize(using = OptionalMetricSerializer.class) double slotMargin,
            boolean globallyAssigned, Double targetX, Double targetY, boolean flipped, boolean eligible) {
        private static SlotMatch from(BoardSlotMatch match) {
            return new SlotMatch(match.slotId(), match.pieceId(), match.rotationDegrees(), match.shapeOverlap(),
                    match.outsideSlotFraction(), match.colorSimilarity(), match.score(), match.rank(),
                    match.slotMargin(), match.globallyAssigned(), match.targetX(), match.targetY(),
                    match.flipped(), match.eligible());
        }
    }

    public enum SolveAlgorithm {
        ZOLVER("zolver"), PUZZLESOLVER("puzzlesolver"), BEST_BUDDY("best-buddy"), LOOP_CONSTRAINTS(
                "loop-constraints"), GENETIC("genetic");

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
                    + " (choose zolver, puzzlesolver, best-buddy, loop-constraints, or genetic)");
        }
    }

    /** Independent puzzle-size information or explicit permission to use an unverified inferred grid. */
    public record GridHint(Integer pieceCount, Integer rows, Integer columns, boolean useEstimate) {
        public GridHint {
            if (pieceCount != null && pieceCount < 1) {
                throw new IllegalArgumentException("Puzzle piece count must be positive.");
            }
            if ((rows == null) != (columns == null)) {
                throw new IllegalArgumentException("Grid rows and columns must be supplied together.");
            }
            if (rows != null && (rows < 2 || columns < 2 || (long) rows * columns > Integer.MAX_VALUE)) {
                throw new IllegalArgumentException(
                        "Grid dimensions must be at least 2 and their product must fit an integer.");
            }
            if (pieceCount != null && rows != null && (long) rows * columns != pieceCount) {
                throw new IllegalArgumentException("Puzzle piece count conflicts with the grid dimensions.");
            }
            if (useEstimate && rows != null) {
                throw new IllegalArgumentException(
                        "An estimated grid cannot also have independently supplied dimensions.");
            }
        }

        public GridHint(Integer pieceCount, Integer rows, Integer columns) {
            this(pieceCount, rows, columns, false);
        }
    }

    public record SolveOptions(
            Path referenceImage,
            boolean gif,
            boolean allowFlipped,
            double minimumScore,
            double minimumMargin,
            SolveAlgorithm algorithm,
            boolean colorCheck,
            GridHint gridHint) {
        public static final double DEFAULT_MINIMUM_SCORE = 0.55;
        public static final double DEFAULT_MINIMUM_MARGIN = 0.01;

        public SolveOptions {
            Objects.requireNonNull(algorithm, "algorithm");
            if (!Double.isFinite(minimumScore) || minimumScore < 0 || minimumScore > 1
                    || !Double.isFinite(minimumMargin) || minimumMargin < 0 || minimumMargin > 1) {
                throw new IllegalArgumentException("Minimum score and margin must be numbers between 0 and 1.");
            }
        }

        public SolveOptions(Path referenceImage, boolean gif, boolean allowFlipped,
                double minimumScore, double minimumMargin, SolveAlgorithm algorithm, boolean colorCheck) {
            this(referenceImage, gif, allowFlipped, minimumScore, minimumMargin, algorithm, colorCheck, null);
        }

        public SolveOptions(Path referenceImage, boolean gif, boolean allowFlipped,
                double minimumScore, double minimumMargin, SolveAlgorithm algorithm) {
            this(referenceImage, gif, allowFlipped, minimumScore, minimumMargin, algorithm, false);
        }

        public SolveOptions(Path referenceImage, boolean gif, boolean allowFlipped,
                double minimumScore, double minimumMargin) {
            this(referenceImage, gif, allowFlipped, minimumScore, minimumMargin, SolveAlgorithm.BEST_BUDDY);
        }

        public static SolveOptions defaults() {
            return new SolveOptions(
                    null, false, true, DEFAULT_MINIMUM_SCORE, DEFAULT_MINIMUM_MARGIN);
        }
    }

    private static SolveRenderer.Geometry rendererGeometry(
            SolveInputs inputs, Mat workspace, BoardTraceStage.Result traces, boolean hasSuggestions)
            throws IOException {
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
                    candidate.canonicalRotationDegrees(), candidate.canonicalToWorkspace());
        }).toList();
        Optional<SolveRenderer.BoardGeometry> board = Optional.empty();
        if (traces != null) {
            var traceReport = annotations.boardTrace();
            Optional<SolveRenderer.BoardToWorkspace> mapping = Optional.empty();
            if (hasSuggestions) {
                DatasetAnnotationTool.validateCorners(annotations.board(),
                        annotations.imageWidth(), annotations.imageHeight(), "board");
                DatasetAnnotationTool.validateLoosePieceRegion(annotations.loosePieceRegion(),
                        annotations.imageWidth(), annotations.imageHeight());
                AnnotationData.CoordinateMetadata coordinates = annotations.coordinateMetadata();
                if (coordinates == null) {
                    var boardCorners = DatasetAnnotationTool.toOpenCvPoints(annotations.board());
                    var regionCorners = DatasetAnnotationTool.toOpenCvPoints(annotations.loosePieceRegion());
                    var boardToWorkspace = PerspectiveCropper.legacyBoardToWorkspaceTransform(
                            boardCorners, regionCorners, traceReport.boardWidth(), traceReport.boardHeight(),
                            workspace.cols(), workspace.rows());
                    var photoToBoard = PerspectiveCropper.photoToBoard(
                            boardCorners, annotations.imageWidth(), annotations.imageHeight(),
                            traceReport.boardWidth(), traceReport.boardHeight());
                    coordinates = AnnotationData.CoordinateMetadata.legacyFallback(
                            photoToBoard.then(boardToWorkspace), photoToBoard, boardToWorkspace,
                            boardToWorkspace.scaleAt(traceReport.boardWidth() / 2.0,
                                    traceReport.boardHeight() / 2.0));
                }
                var value = coordinates.boardToWorkspace();
                var origin = value.map(0, 0);
                double scale = value.scaleAt(traceReport.boardWidth() / 2.0, traceReport.boardHeight() / 2.0);
                mapping = Optional.of(new SolveRenderer.BoardToWorkspace(
                        origin.x(), origin.y(), scale, value));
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
            AnnotationData.Annotations annotations, Mat workspace, List<PuzzleReadiness.Issue> issues) {
        List<PieceCandidate> result = new ArrayList<>();
        try {
            for (int index = 0; index < annotations.pieceCandidates().size(); index++) {
                var candidate = annotations.pieceCandidates().get(index);
                if (candidate == null || candidate.rectifiedBounds() == null
                        || candidate.rectifiedPolygon() == null || candidate.rectifiedPolygon().size() < 3
                        || candidate.contourPointCount() < 3
                        || candidate.rectifiedPolygon().stream().anyMatch(Objects::isNull)
                        || (candidate.polygon() != null
                                && candidate.polygon().stream().anyMatch(Objects::isNull))) {
                    invalidCandidate(issues, index, "Incomplete candidate geometry");
                    result.add(null);
                    continue;
                }
                if (candidate.id() == null || candidate.id().isBlank()) {
                    result.add(null);
                    continue;
                }
                AnnotationData.PixelBounds pixelBounds = candidate.rectifiedBounds();
                if (pixelBounds.x() < 0 || pixelBounds.y() < 0
                        || pixelBounds.width() <= 0 || pixelBounds.height() <= 0
                        || (long) pixelBounds.x() + pixelBounds.width() > workspace.cols()
                        || (long) pixelBounds.y() + pixelBounds.height() > workspace.rows()) {
                    invalidCandidate(issues, index, "Bounds outside the rectified workspace: " + candidate.id());
                    result.add(null);
                    continue;
                }
                Point[] points = candidate.rectifiedPolygon().stream()
                        .map(point -> new Point(point.x(), point.y()))
                        .toArray(Point[]::new);
                if (java.util.Arrays.stream(points).anyMatch(point -> point.x < 0 || point.x >= workspace.cols()
                        || point.y < 0 || point.y >= workspace.rows())) {
                    invalidCandidate(issues, index, "Polygon outside the rectified workspace: " + candidate.id());
                    result.add(null);
                    continue;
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
                    invalidCandidate(issues, index, "Invalid piece candidate: " + candidate.id());
                    result.add(null);
                } catch (RuntimeException | Error exception) {
                    contour.release();
                    throw exception;
                }
            }
            return result;
        } catch (RuntimeException | Error exception) {
            result.forEach(piece -> {
                if (piece != null) {
                    piece.close();
                }
            });
            throw exception;
        }
    }

    private static void invalidCandidate(List<PuzzleReadiness.Issue> issues, int index, String message) {
        issues.add(new PuzzleReadiness.Issue(PuzzleReadiness.IssueCode.INVALID_CANDIDATE,
                "Candidate " + (index + 1) + ": " + message,
                "Review the candidate geometry and reannotate or recut the piece."));
    }

    private static void loadCanonicalPieceImages(
            AnnotationData.Annotations annotations,
            Path annotationDirectory,
            List<Mat> cutouts, Map<String, Mat> result) throws IOException {
        for (AnnotationData.PieceCandidateAnnotation candidate : annotations.pieceCandidates()) {
            if (candidate == null || candidate.imageFile() == null || candidate.imageFile().isBlank()) {
                cutouts.add(null);
                continue;
            }
            Path imagePath = annotationDirectory.resolve(candidate.imageFile()).normalize();
            if (!imagePath.startsWith(annotationDirectory)) {
                throw new IOException("Piece image path escapes the annotation folder: " + candidate.imageFile());
            }
            if (!Files.isRegularFile(imagePath)) {
                cutouts.add(null);
                continue;
            }
            Mat image = Imgcodecs.imread(imagePath.toString(), Imgcodecs.IMREAD_UNCHANGED);
            cutouts.add(image);
            result.putIfAbsent(candidate.id(), image);
        }
    }

}
