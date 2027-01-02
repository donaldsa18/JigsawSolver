package com.jigsaw.solver.image.internal.annotation;

import java.awt.geom.Line2D;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.BoardTableColorPieceDetector;
import com.jigsaw.solver.image.internal.detection.GrabCutPieceSlicer;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData.Annotations;
import com.jigsaw.solver.image.internal.model.AnnotationData.BoardPieceTraceReport;
import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateMetadata;
import com.jigsaw.solver.image.internal.model.AnnotationData.EstimatedPieceSize;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelBounds;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelPoint;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

public final class DatasetAnnotationTool {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Consumer<String> progressListener;
    private final Consumer<JigsawImageService.ProcessingStage> stages;
    private final DatasetAnnotationImageStages imageStages;
    private final DatasetAnnotationCandidateExporter candidateExporter;

    public DatasetAnnotationTool() {
        this(message -> {
        });
    }

    public DatasetAnnotationTool(Consumer<String> progressListener) {
        this(progressListener, stage -> {
        });
    }

    public DatasetAnnotationTool(Consumer<String> progressListener,
            Consumer<JigsawImageService.ProcessingStage> stages) {
        this.progressListener = Objects.requireNonNull(progressListener, "progressListener");
        this.stages = Objects.requireNonNull(stages, "stages");
        this.imageStages = new DatasetAnnotationImageStages(this.progressListener, this.stages);
        this.candidateExporter = new DatasetAnnotationCandidateExporter(this.progressListener);
    }

    public Annotations annotate(
            Mat photo, Path photoPath, Path outputDirectory, JigsawImageService.RegionSelector selector)
            throws IOException {
        return annotate(photo, photoPath, outputDirectory, selector, true);
    }

    public Annotations annotate(
            Mat photo, Path photoPath, Path outputDirectory, JigsawImageService.RegionSelector selector,
            boolean loadPrevious) throws IOException {
        InitialRegions initial = loadPrevious
                ? loadExistingRegions(outputDirectory.resolve("annotations.json"), photoPath, photo.cols(),
                        photo.rows())
                : null;
        List<PixelPoint> savedReferenceCorners = initial == null ? null : initial.referenceCorners();
        if (savedReferenceCorners == null && initial != null && initial.referenceImage() != null) {
            savedReferenceCorners = cornersOf(initial.referenceImage());
        }
        JigsawImageService.AnnotationRegions previous = initial == null
                ? null
                : new JigsawImageService.AnnotationRegions(
                        toPublicPoints(initial.board()), toPublicPoints(initial.loosePieceRegion()),
                        toPublicPoints(savedReferenceCorners), toPublicPoints(initial.referenceObjectCorners()));
        JigsawImageService.AnnotationRegions selection = selector.select(OpenCvImages.selectionPreview(photo),
                Optional.ofNullable(previous));
        if (selection == null) {
            throw new IOException("Region selector returned no selection.");
        }
        List<PixelPoint> board = toPixelPoints(selection.board());
        List<PixelPoint> looseRegion = toPixelPoints(selection.loosePieceRegion());
        List<PixelPoint> referenceCorners = toPixelPoints(selection.referenceCorners());
        List<PixelPoint> referenceObjectCorners = toPixelPoints(selection.referenceObjectCorners());
        validateCorners(board, photo.cols(), photo.rows(), "board");
        validateLoosePieceRegion(looseRegion, photo.cols(), photo.rows());
        if (referenceCorners != null) {
            validateCorners(referenceCorners, photo.cols(), photo.rows(), "reference-artwork");
        }
        if (referenceObjectCorners != null) {
            validateCorners(referenceObjectCorners, photo.cols(), photo.rows(), "reference-object");
        }
        PixelBounds referenceImage = referenceCorners == null
                ? null
                : AnnotationPixelGeometry.boundsOf(referenceCorners, photo.cols(), photo.rows());
        return new Annotations(
                photoPath.toAbsolutePath().toString(),
                photo.cols(),
                photo.rows(),
                List.copyOf(board),
                List.copyOf(looseRegion),
                referenceImage,
                referenceCorners == null ? null : List.copyOf(referenceCorners),
                null,
                List.of(),
                0, null, null, null, null, null, null, null, null, null, null,
                referenceObjectCorners == null ? null : List.copyOf(referenceObjectCorners),
                initial == null ? null : initial.confirmedPieceCount(),
                initial == null ? null : initial.nominalPieceCount());
    }

    public Annotations annotateSavedRegions(Mat photo, Path photoPath, Path outputDirectory) throws IOException {
        Path annotationPath = outputDirectory.resolve("annotations.json");
        InitialRegions initial = loadExistingRegions(annotationPath, photoPath, photo.cols(), photo.rows());
        if (initial == null) {
            throw new IOException("Silent annotation requires existing regions in " + annotationPath);
        }
        List<PixelPoint> referenceCorners = initial.referenceCorners();
        if (referenceCorners == null && initial.referenceImage() != null) {
            referenceCorners = cornersOf(initial.referenceImage());
        }
        if (referenceCorners == null && !Boolean.FALSE.equals(initial.referenceAvailable())) {
            throw new IOException("Silent annotation requires saved reference-artwork coordinates in "
                    + annotationPath);
        }
        return new Annotations(
                photoPath.toAbsolutePath().toString(),
                photo.cols(),
                photo.rows(),
                initial.board(),
                initial.loosePieceRegion(),
                initial.referenceImage(),
                referenceCorners,
                null,
                List.of(),
                0, null, null, null, null, null, null, null, null, null, null,
                initial.referenceObjectCorners(), initial.confirmedPieceCount(), initial.nominalPieceCount());
    }

    public Annotations process(Mat photo, Annotations selection, Path outputDirectory) throws IOException {
        return process(photo, selection, outputDirectory, JigsawImageService.AnnotationAlgorithm.GRABCUT);
    }

    public Annotations process(Mat photo, Annotations selection, Path outputDirectory,
            JigsawImageService.AnnotationAlgorithm algorithm) throws IOException {
        return process(photo, selection, outputDirectory, algorithm,
                JigsawImageService.BoardAnnotationAlgorithm.DEFAULT);
    }

    public Annotations process(Mat photo, Annotations selection, Path outputDirectory,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm)
            throws IOException {
        return process(photo, selection, outputDirectory, algorithm, boardAlgorithm,
                JigsawImageService.BoardOutlineAlgorithm.STANDARD);
    }

    public Annotations process(Mat photo, Annotations selection, Path outputDirectory,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm,
            JigsawImageService.BoardOutlineAlgorithm outlineAlgorithm)
            throws IOException {
        return process(photo, selection, outputDirectory, algorithm, boardAlgorithm, outlineAlgorithm, null);
    }

    public Annotations process(Mat photo, Annotations selection, Path outputDirectory,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm,
            JigsawImageService.BoardOutlineAlgorithm outlineAlgorithm,
            JigsawImageService.GridHint correctedGrid) throws IOException {
        AnnotationStrategy strategy = AnnotationStrategy.forAlgorithm(Objects.requireNonNull(algorithm, "algorithm"));
        Objects.requireNonNull(boardAlgorithm, "boardAlgorithm");
        Objects.requireNonNull(outlineAlgorithm, "outlineAlgorithm");
        stages.accept(JigsawImageService.ProcessingStage.RECTIFY_WORKSPACE);
        Point[] boardCorners = toOpenCvPoints(selection.board());
        Point[] looseCorners = toOpenCvPoints(selection.loosePieceRegion());
        Point[] referenceExclusion = referenceExclusion(selection);
        try (PerspectiveCropper.RectifiedRegion rectified = PerspectiveCropper.rectifyRegion(photo, boardCorners,
                looseCorners)) {
            Point[] workspaceReference = optionalPoints(
                    transformPoints(referenceExclusion, rectified.photoToWorkspace()));
            int boardWidth = PerspectiveCropper.rectifiedWidth(boardCorners);
            int boardHeight = PerspectiveCropper.rectifiedHeight(boardCorners);
            CoordinateMetadata coordinateMetadata = PerspectiveCropper.coordinateMetadata(
                    photo.cols(), photo.rows(), boardCorners, boardWidth, boardHeight, rectified);
            stages.accept(JigsawImageService.ProcessingStage.DETECT_PIECES);
            progressListener.accept("Detecting loose pieces outside the board...");
            try (LoosePieceDetectionPipeline.DetectionResult looseDetection = new LoosePieceDetectionPipeline().detect(
                    rectified.image(), rectified.excludedPolygon(), rectified.includedPolygon(),
                    null, workspaceReference)) {
                stages.accept(JigsawImageService.ProcessingStage.CUT_PIECES);
                progressListener.accept("Cutting out the pieces...");
                LoosePieceDetectionPipeline.PieceSizeEstimate size = looseDetection.pieceSize();
                EstimatedPieceSize estimatedSize = size == null
                        ? null
                        : new EstimatedPieceSize(size.width(), size.height());
                try (DatasetAnnotationImageStages.PendingBoardCut boardCut = DatasetAnnotationImageStages
                        .startBoardCut(photo, selection.board(), rectified, estimatedSize,
                                selection.referenceObjectCorners() == null
                                        ? null
                                        : toOpenCvPoints(selection.referenceObjectCorners()));
                        AnnotationStrategy.Result detection = strategy.detect(
                                photo, looseCorners, boardCorners, photoPieceSize(size, rectified),
                                referenceExclusion)) {
                    if (detection.outcome() instanceof AnnotationStrategy.Failed failed) {
                        throw failed.failure();
                    }
                    Optional<List<MatOfPoint>> outlines = detection
                            .outcome() instanceof AnnotationStrategy.Candidates found
                                    ? Optional.of(found.contours())
                                    : Optional.empty();
                    List<MatOfPoint> boardOutlines = List.of();
                    try {
                        boardOutlines = prepareBoardOutlines(photo, selection, rectified, size, boardAlgorithm);
                        if (detection.fallbackReason() != null) {
                            progressListener.accept(detection.fallbackReason() + " Falling back to "
                                    + detection.method().reportName() + "; review the piece outlines.");
                        } else {
                            progressListener.accept(algorithm == JigsawImageService.AnnotationAlgorithm.GRABCUT
                                    ? "Using region-seeded GrabCut. Review the piece outlines."
                                    : algorithm == JigsawImageService.AnnotationAlgorithm.THRESHOLD
                                            ? "Using the threshold detector. Review the piece outlines."
                                            : outlines.isPresent()
                                                    ? "A warm background appears dominant; using the warm-table slicer. "
                                                            + "Review the piece outlines."
                                                    : "Warm-table slicing was unsuitable or piece size was unavailable; using the "
                                                            + "threshold detector instead. Review the piece outlines.");
                        }
                        try (DatasetAnnotationCandidateExporter.ExportedCandidates exported = candidateExporter.export(
                                photo, rectified, looseDetection, outlines, detection.method(),
                                boardAlgorithm, boardOutlines, workspaceReference, outputDirectory)) {
                            Annotations processed = new Annotations(
                                    selection.photo(),
                                    selection.imageWidth(),
                                    selection.imageHeight(),
                                    selection.board(),
                                    selection.loosePieceRegion(),
                                    selection.referenceImage(),
                                    selection.referenceCorners(),
                                    estimatedSize,
                                    exported.annotations(), 0, null, null, null, null, null, null,
                                    coordinateMetadata,
                                    null, null, null, selection.referenceObjectCorners(),
                                    selection.confirmedPieceCount(), selection.nominalPieceCount());
                            Mat foregroundMask = exported.tracePiecesMask(rectified.image());
                            try {
                                BoardPieceTraceReport boardTrace = imageStages.process(
                                        new DatasetAnnotationImageStages.BoardStageInput(
                                                photo, processed, rectified, foregroundMask, outputDirectory,
                                                boardCut, exported.confirmedLooseIds(), outlineAlgorithm),
                                        correctedGrid);
                                processed = new Annotations(
                                        processed.photo(), processed.imageWidth(), processed.imageHeight(),
                                        processed.board(), processed.loosePieceRegion(), processed.referenceImage(),
                                        processed.referenceCorners(), processed.estimatedPieceSize(),
                                        processed.pieceCandidates(), 0, null, boardTrace, null, null, null,
                                        null, processed.coordinateMetadata(), algorithm.cliName(),
                                        detection.method().reportName(),
                                        boardAlgorithm.cliName(), processed.referenceObjectCorners(),
                                        processed.confirmedPieceCount(), processed.nominalPieceCount());
                            } finally {
                                foregroundMask.release();
                            }
                            return processed;
                        }
                    } finally {
                        boardOutlines.forEach(MatOfPoint::release);
                    }
                }
            }
        }
    }

    // Allow a 5% border on each side for the lid surrounding the selected artwork.
    public static Point[] referenceExclusion(List<PixelPoint> corners) {
        if (corners == null) {
            return new Point[0];
        }

        Point[] points = toOpenCvPoints(corners);
        double centerX = 0;
        double centerY = 0;
        for (Point point : points) {
            centerX += point.x / points.length;
            centerY += point.y / points.length;
        }
        for (Point point : points) {
            point.x = centerX + (point.x - centerX) * 1.1;
            point.y = centerY + (point.y - centerY) * 1.1;
        }
        return points;
    }

    private static Point[] referenceExclusion(Annotations annotations) {
        return annotations.referenceObjectCorners() != null
                ? toOpenCvPoints(annotations.referenceObjectCorners())
                : optionalPoints(referenceExclusion(annotations.referenceCorners()));
    }

    private List<MatOfPoint> prepareBoardOutlines(Mat photo, Annotations selection,
            PerspectiveCropper.RectifiedRegion workspace, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            JigsawImageService.BoardAnnotationAlgorithm algorithm) throws IOException {
        Point[] board = toOpenCvPoints(selection.board());
        if (algorithm == JigsawImageService.BoardAnnotationAlgorithm.TABLE) {
            progressListener.accept("Checking the table inside the puzzle for loose pieces...");
            var found = BoardTableColorPieceDetector.detect(photo, board,
                    toOpenCvPoints(selection.loosePieceRegion()),
                    referenceExclusion(selection));
            if (found.isEmpty()) {
                progressListener.accept("Pieces inside the puzzle were not checked: too few pieces around the "
                        + "board to measure a piece.");
            }
            return found.orElse(List.of());
        }
        if (algorithm == JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD) {
            var warm = GrabCutPieceSlicer.sliceOnBoard(photo, toOpenCvPoints(selection.loosePieceRegion()), board,
                    photoPieceSize(size, workspace), referenceExclusion(selection));
            if (warm.isPresent()) {
                try {
                    progressListener.accept("Checking for additional board pieces with warm-table segmentation...");
                    return warm.get();
                } catch (RuntimeException | Error failure) {
                    warm.get().forEach(MatOfPoint::release);
                    throw failure;
                }
            }
            return List.of();
        }
        if (algorithm == JigsawImageService.BoardAnnotationAlgorithm.SHADOW) {
            progressListener.accept("Checking the board for shadowed loose pieces...");
            try (var result = new BoardShadowAnnotationAdapter().detect(photo, board, workspace, size,
                    BoardShadowAnnotationAdapter.OutputSpace.PHOTO)) {
                if (result.status() != BoardShadowAnnotationAdapter.Status.READY) {
                    throw new IOException("Board shadow detector requires an image-derived piece size.");
                }
                return result.takeContours();
            }
        }
        if (algorithm == JigsawImageService.BoardAnnotationAlgorithm.REFERENCE) {
            progressListener.accept("Checking the board against the reference artwork...");
            List<PixelPoint> corners = selection.referenceCorners();
            if (corners == null && selection.referenceImage() != null) {
                corners = cornersOf(selection.referenceImage());
            }
            try (var result = BoardReferenceLoosePieceAdapter.detect(photo, board,
                    corners == null ? null : toOpenCvPoints(corners), workspace, size)) {
                if (!result.available()) {
                    throw new IOException("Board reference detector unavailable: " + result.note());
                }
                progressListener.accept(result.note());
                List<MatOfPoint> copies = new ArrayList<>();
                try {
                    for (MatOfPoint contour : result.contours()) {
                        copies.add(new MatOfPoint(contour.toArray()));
                    }
                    return copies;
                } catch (RuntimeException | Error failure) {
                    copies.forEach(MatOfPoint::release);
                    throw failure;
                }
            }
        }
        return List.of();
    }

    private static Point[] transformPoints(Point[] points, CoordinateTransform transform) {
        if (points == null) {
            return new Point[0];
        }
        Point[] mapped = new Point[points.length];
        for (int i = 0; i < points.length; i++) {
            var point = transform.map(points[i].x, points[i].y);
            mapped[i] = new Point(point.x(), point.y());
        }
        return mapped;
    }

    private static Point[] optionalPoints(Point[] points) {
        return points.length == 0 ? null : points;
    }

    /** The workspace piece size estimate expressed in photo pixels, measured around the board. */
    private static LoosePieceDetectionPipeline.PieceSizeEstimate photoPieceSize(
            LoosePieceDetectionPipeline.PieceSizeEstimate size, PerspectiveCropper.RectifiedRegion rectified) {
        if (size == null) {
            return null;
        }
        Point[] board = rectified.excludedPolygon();
        double x = java.util.Arrays.stream(board).mapToDouble(point -> point.x).average().orElseThrow();
        double y = java.util.Arrays.stream(board).mapToDouble(point -> point.y).average().orElseThrow();
        MatOfPoint2f source = new MatOfPoint2f(
                new Point(x, y), new Point(x + size.width(), y), new Point(x, y + size.height()));
        MatOfPoint2f target = new MatOfPoint2f();
        try {
            Core.perspectiveTransform(source, target, rectified.inverseTransform());
            Point[] points = target.toArray();
            return new LoosePieceDetectionPipeline.PieceSizeEstimate(
                    (int) Math.round(distance(points[0], points[1])),
                    (int) Math.round(distance(points[0], points[2])));
        } finally {
            source.release();
            target.release();
        }
    }

    static InitialRegions loadExistingRegions(
            Path annotationPath, Path photoPath, int imageWidth, int imageHeight) throws IOException {
        if (!Files.isRegularFile(annotationPath)) {
            return null;
        }
        Annotations saved = readAnnotations(annotationPath);
        if (saved != null && saved.formatVersion() != 1) {
            throw new IOException("Unsupported annotation format in " + annotationPath
                    + ". Create a new annotation run in a new folder.");
        }
        if (saved == null || saved.photo() == null
                || !Path.of(saved.photo()).toAbsolutePath().normalize()
                        .equals(photoPath.toAbsolutePath().normalize())
                || saved.imageWidth() != imageWidth || saved.imageHeight() != imageHeight) {
            throw new IOException("Existing annotation regions belong to a different photo or image size.");
        }
        validateCorners(saved.board(), imageWidth, imageHeight, "board");
        validateLoosePieceRegion(saved.loosePieceRegion(), imageWidth, imageHeight);
        validateBounds(saved.referenceImage(), imageWidth, imageHeight);
        if (saved.referenceCorners() != null) {
            validateCorners(saved.referenceCorners(), imageWidth, imageHeight, "reference-artwork");
        }
        if (saved.referenceObjectCorners() != null) {
            validateCorners(saved.referenceObjectCorners(), imageWidth, imageHeight, "reference-object");
        }
        if (Boolean.FALSE.equals(saved.referenceAvailable())
                && (saved.referenceCorners() != null || saved.referenceImage() != null)) {
            throw new IOException("Existing annotations mark the reference unavailable but contain reference regions.");
        }
        return new InitialRegions(
                saved.board(), saved.loosePieceRegion(), saved.referenceImage(), saved.referenceCorners(),
                saved.referenceAvailable(), saved.referenceObjectCorners(), saved.confirmedPieceCount(),
                saved.nominalPieceCount());
    }

    public static Annotations readAnnotations(Path path) throws IOException {
        JsonNode document = JSON.readTree(path.toFile());
        if (document != null) {
            if (document.has("referenceAvailable") && !document.get("referenceAvailable").isBoolean()) {
                throw new IOException("Annotation referenceAvailable must be a boolean: " + path);
            }
            if (document.hasNonNull("artworkAvailable") && !document.get("artworkAvailable").isBoolean()) {
                throw new IOException("Annotation artworkAvailable must be a boolean: " + path);
            }
        }
        return JSON.treeToValue(document, Annotations.class);
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }

    private static List<JigsawImageService.AnnotationPoint> toPublicPoints(List<PixelPoint> points) {
        return points == null
                ? null
                : points.stream()
                        .map(point -> new JigsawImageService.AnnotationPoint(point.x(), point.y())).toList();
    }

    public static List<PixelPoint> toPixelPoints(List<JigsawImageService.AnnotationPoint> points) {
        return points == null
                ? null
                : points.stream()
                        .map(point -> point == null ? null : new PixelPoint(point.x(), point.y())).toList();
    }

    public static void validateCorners(
            List<PixelPoint> points, int imageWidth, int imageHeight, String regionName) throws IOException {
        if (points == null || points.size() != 4
                || points.stream().anyMatch(point -> point == null || point.x() < 0 || point.x() >= imageWidth
                        || point.y() < 0 || point.y() >= imageHeight)) {
            throw new IOException("Invalid " + regionName + " corners.");
        }
    }

    public static void validateLoosePieceRegion(List<PixelPoint> points, int imageWidth, int imageHeight)
            throws IOException {
        if (points == null || points.size() < 3 || points.stream().anyMatch(point -> point == null
                || point.x() < 0 || point.x() >= imageWidth || point.y() < 0 || point.y() >= imageHeight)
                || new HashSet<>(points).size() != points.size()) {
            throw new IOException("Invalid loose-piece area polygon: use at least three distinct points in the photo.");
        }
        double area = 0;
        int n = points.size();
        for (int i = 0; i < n; i++) {
            PixelPoint a = points.get(i);
            PixelPoint b = points.get((i + 1) % n);
            PixelPoint c = points.get((i + 2) % n);
            area += (double) a.x() * b.y() - (double) b.x() * a.y();
            double cross = ((double) b.x() - a.x()) * (c.y() - b.y())
                    - ((double) b.y() - a.y()) * (c.x() - b.x());
            double dot = ((double) b.x() - a.x()) * (c.x() - b.x())
                    + ((double) b.y() - a.y()) * (c.y() - b.y());
            if (cross == 0 && dot < 0) {
                throw new IOException("Invalid loose-piece area polygon: edges overlap.");
            }
            for (int j = i + 1; j < n; j++) {
                if (j == i + 1 || (i == 0 && j == n - 1)) {
                    continue;
                }
                PixelPoint d = points.get(j);
                PixelPoint e = points.get((j + 1) % n);
                if (Line2D.linesIntersect(a.x(), a.y(), b.x(), b.y(), d.x(), d.y(), e.x(), e.y())) {
                    throw new IOException("Invalid loose-piece area polygon: edges must not cross or touch.");
                }
            }
        }
        if (Math.abs(area) < 1) {
            throw new IOException("Invalid loose-piece area polygon: area must be nonzero.");
        }
    }

    private static void validateBounds(PixelBounds bounds, int imageWidth, int imageHeight) throws IOException {
        if (bounds != null && (bounds.x() < 0 || bounds.y() < 0 || bounds.width() <= 0 || bounds.height() <= 0
                || (long) bounds.x() + bounds.width() > imageWidth
                || (long) bounds.y() + bounds.height() > imageHeight)) {
            throw new IOException("Existing reference-artwork rectangle is invalid.");
        }
    }

    private static List<PixelPoint> cornersOf(PixelBounds bounds) {
        return List.of(
                new PixelPoint(bounds.x(), bounds.y()),
                new PixelPoint(bounds.x() + bounds.width() - 1, bounds.y()),
                new PixelPoint(bounds.x() + bounds.width() - 1, bounds.y() + bounds.height() - 1),
                new PixelPoint(bounds.x(), bounds.y() + bounds.height() - 1));
    }

    public static Point[] toOpenCvPoints(List<PixelPoint> points) {
        return points.stream()
                .map(point -> new Point(point.x(), point.y()))
                .toArray(Point[]::new);
    }

    record InitialRegions(
            List<PixelPoint> board,
            List<PixelPoint> loosePieceRegion,
            PixelBounds referenceImage,
            List<PixelPoint> referenceCorners,
            Boolean referenceAvailable,
            List<PixelPoint> referenceObjectCorners,
            Integer confirmedPieceCount, Integer nominalPieceCount) {
        InitialRegions(List<PixelPoint> board, List<PixelPoint> loosePieceRegion,
                PixelBounds referenceImage, List<PixelPoint> referenceCorners, Boolean referenceAvailable,
                List<PixelPoint> referenceObjectCorners) {
            this(board, loosePieceRegion, referenceImage, referenceCorners, referenceAvailable,
                    referenceObjectCorners, null, null);
        }

        InitialRegions(List<PixelPoint> board, List<PixelPoint> loosePieceRegion,
                PixelBounds referenceImage, List<PixelPoint> referenceCorners) {
            this(board, loosePieceRegion, referenceImage, referenceCorners, null, null);
        }

        InitialRegions(List<PixelPoint> board, List<PixelPoint> loosePieceRegion,
                PixelBounds referenceImage, List<PixelPoint> referenceCorners, Boolean referenceAvailable) {
            this(board, loosePieceRegion, referenceImage, referenceCorners, referenceAvailable, null);
        }
    }

}
