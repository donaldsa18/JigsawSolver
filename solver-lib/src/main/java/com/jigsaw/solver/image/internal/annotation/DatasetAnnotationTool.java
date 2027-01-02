package com.jigsaw.solver.image.internal.annotation;

import java.awt.geom.Line2D;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.BoardTableColorPieceDetector;
import com.jigsaw.solver.image.internal.detection.GrabCutPieceSlicer;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.detection.PieceCandidateSplitter;
import com.jigsaw.solver.image.internal.detection.PieceImageExporter;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.geometry.PolygonContainment;
import com.jigsaw.solver.image.internal.model.AnnotationData.Annotations;
import com.jigsaw.solver.image.internal.model.AnnotationData.BoardPieceTraceReport;
import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateMetadata;
import com.jigsaw.solver.image.internal.model.AnnotationData.EstimatedPieceSize;
import com.jigsaw.solver.image.internal.model.AnnotationData.PieceCandidateAnnotation;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelBounds;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelPoint;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

public final class DatasetAnnotationTool {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Consumer<String> progressListener;
    private final Consumer<JigsawImageService.ProcessingStage> stages;
    private final DatasetAnnotationImageStages imageStages;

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
                : boundsOf(referenceCorners, photo.cols(), photo.rows());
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
                initial == null ? null : initial.confirmedPieceCount());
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
                initial.referenceObjectCorners(), initial.confirmedPieceCount());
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
                    List<PieceCandidate> candidates = new ArrayList<>();
                    List<MatOfPoint> boardOutlines = List.of();
                    try {
                        boardOutlines = prepareBoardOutlines(photo, selection, rectified, size, boardAlgorithm);
                        if (detection.fallbackReason() != null) {
                            progressListener.accept(detection.fallbackReason() + " Falling back to "
                                    + detection.method() + "; review the piece outlines.");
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
                        deletePieceImages(outputDirectory.resolve("pieces"));
                        SkippedPieces skipped = new SkippedPieces(progressListener);
                        List<PieceCandidateAnnotation> pieces = outlines.isPresent()
                                ? exportSlicedPieces(
                                        photo, rectified, outlines.get(),
                                        "grabcut".equals(detection.method()) ? size : null,
                                        candidates, outputDirectory, skipped)
                                : exportDetectedPieces(
                                        photo, rectified, looseDetection, candidates, outputDirectory, skipped);
                        Set<String> confirmedLooseIds = new HashSet<>();
                        if (boardAlgorithm == JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD) {
                            pieces.addAll(exportBoardPieces(photo, rectified, looseDetection.pieceSize(), candidates,
                                    outputDirectory, workspaceReference, skipped));
                            pieces.addAll(exportSlicedPieces(photo, rectified,
                                    withoutDuplicateBoardOutlines(boardOutlines, rectified, candidates),
                                    null, candidates, outputDirectory, skipped));
                        } else if (boardAlgorithm != JigsawImageService.BoardAnnotationAlgorithm.NONE) {
                            List<PieceCandidateAnnotation> onBoard = exportSlicedPieces(photo, rectified,
                                    boardOutlines, null, candidates, outputDirectory, skipped);
                            pieces.addAll(onBoard);
                            // Table surrounds these, so they are loose even if they match the artwork below.
                            if (boardAlgorithm == JigsawImageService.BoardAnnotationAlgorithm.TABLE) {
                                onBoard.forEach(piece -> confirmedLooseIds.add(piece.id()));
                            }
                        }
                        if (skipped.count() > 0) {
                            progressListener.accept("Warning: skipped " + skipped.count()
                                    + " oversized piece candidate(s). Any real piece among them is missing from "
                                    + "the results; review the preview.");
                        }
                        Annotations processed = new Annotations(
                                selection.photo(),
                                selection.imageWidth(),
                                selection.imageHeight(),
                                selection.board(),
                                selection.loosePieceRegion(),
                                selection.referenceImage(),
                                selection.referenceCorners(),
                                estimatedSize,
                                List.copyOf(pieces), 0, null, null, null, null, null, null,
                                coordinateMetadata,
                                null, null, null, selection.referenceObjectCorners(),
                                selection.confirmedPieceCount());
                        Mat foregroundMask = PieceImageExporter.tracePiecesMask(rectified.image(), candidates);
                        try {
                            BoardPieceTraceReport boardTrace = imageStages.process(
                                    new DatasetAnnotationImageStages.BoardStageInput(
                                            photo, processed, rectified, foregroundMask, outputDirectory,
                                            boardCut, confirmedLooseIds, outlineAlgorithm));
                            processed = new Annotations(
                                    processed.photo(), processed.imageWidth(), processed.imageHeight(),
                                    processed.board(), processed.loosePieceRegion(), processed.referenceImage(),
                                    processed.referenceCorners(), processed.estimatedPieceSize(),
                                    processed.pieceCandidates(), 0, null, boardTrace, null, null, null,
                                    null, processed.coordinateMetadata(), algorithm.cliName(), detection.method(),
                                    boardAlgorithm.cliName(), processed.referenceObjectCorners(),
                                    processed.confirmedPieceCount());
                        } finally {
                            foregroundMask.release();
                        }
                        return processed;
                    } finally {
                        candidates.forEach(PieceCandidate::close);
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

    private static List<MatOfPoint> withoutDuplicateBoardOutlines(List<MatOfPoint> outlines,
            PerspectiveCropper.RectifiedRegion workspace, List<PieceCandidate> existing) {
        Mat toWorkspace = new Mat();
        try {
            Core.invert(workspace.inverseTransform(), toWorkspace);
            List<MatOfPoint> unique = new ArrayList<>();
            for (MatOfPoint outline : outlines) {
                MatOfPoint mapped = transform(outline, toWorkspace);
                try {
                    if (existing.stream().noneMatch(candidate -> substantiallyOverlaps(mapped, candidate.contour()))) {
                        unique.add(outline);
                    }
                } finally {
                    mapped.release();
                }
            }
            return unique;
        } finally {
            toWorkspace.release();
        }
    }

    private static boolean substantiallyOverlaps(MatOfPoint first, MatOfPoint second) {
        Rect a = Imgproc.boundingRect(first);
        Rect b = Imgproc.boundingRect(second);
        int x = Math.max(a.x, b.x);
        int y = Math.max(a.y, b.y);
        int width = Math.min(a.x + a.width, b.x + b.width) - x;
        int height = Math.min(a.y + a.height, b.y + b.height) - y;
        double smallerArea = Math.min(Imgproc.contourArea(first), Imgproc.contourArea(second));
        if (width <= 0 || height <= 0 || smallerArea <= 0) {
            return false;
        }
        Mat firstMask = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat secondMask = Mat.zeros(height, width, CvType.CV_8UC1);
        Mat overlap = new Mat();
        try {
            Point offset = new Point(-x, -y);
            Imgproc.fillPoly(firstMask, List.of(first), new Scalar(255), Imgproc.LINE_8, 0, offset);
            Imgproc.fillPoly(secondMask, List.of(second), new Scalar(255), Imgproc.LINE_8, 0, offset);
            Core.bitwise_and(firstMask, secondMask, overlap);
            return Core.countNonZero(overlap) >= smallerArea * 0.5;
        } finally {
            firstMask.release();
            secondMask.release();
            overlap.release();
        }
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

    /** Fallback for photos the GrabCut slicer declines: threshold detection on the workspace image. */
    private List<PieceCandidateAnnotation> exportDetectedPieces(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            LoosePieceDetectionPipeline.DetectionResult looseDetection,
            List<PieceCandidate> candidates,
            Path outputDirectory,
            SkippedPieces skipped) throws IOException {
        reportDiscardedCandidates("outside the board", looseDetection);
        return exportWorkspaceCandidates(photo, rectified, looseDetection.candidates(), looseDetection.pieceSize(),
                candidates, outputDirectory, skipped);
    }

    private List<PieceCandidateAnnotation> exportBoardPieces(Mat photo,
            PerspectiveCropper.RectifiedRegion rectified, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            List<PieceCandidate> candidates, Path outputDirectory, Point[] workspaceReference, SkippedPieces skipped)
            throws IOException {
        progressListener.accept("Checking the board area for loose pieces...");
        try (LoosePieceDetectionPipeline.DetectionResult boardDetection = new LoosePieceDetectionPipeline()
                .detect(rectified.image(), null, rectified.excludedPolygon(), size, workspaceReference)) {
            reportDiscardedCandidates("on the board", boardDetection);
            return exportWorkspaceCandidates(photo, rectified, boardDetection.candidates(), size, candidates,
                    outputDirectory, skipped);
        }
    }

    static List<PieceCandidateAnnotation> exportWorkspaceCandidates(Mat photo,
            PerspectiveCropper.RectifiedRegion rectified, List<PieceCandidate> detected,
            LoosePieceDetectionPipeline.PieceSizeEstimate size, List<PieceCandidate> candidates, Path outputDirectory,
            SkippedPieces skipped) throws IOException {
        PieceCandidateSplitter splitter = new PieceCandidateSplitter();
        int first = candidates.size();
        for (PieceCandidate candidate : detected) {
            if (PolygonContainment.contains(rectified.includedPolygon(), candidate.contour())) {
                candidates.addAll(splitter.split(rectified.image(), candidate, size, skipped.nextId(candidates)));
            }
        }
        List<PieceCandidateAnnotation> pieces = new ArrayList<>();
        for (PieceCandidate candidate : List.copyOf(candidates.subList(first, candidates.size()))) {
            String id = candidate.piece().id();
            PieceImageExporter.Metadata image;
            try {
                image = PieceImageExporter.write(
                        rectified.image(), candidate, id, outputDirectory.resolve("pieces"));
            } catch (PieceImageExporter.OversizedCutoutException oversized) {
                skipped.discard(candidates, candidate, oversized);
                continue;
            }
            pieces.add(toAnnotation(candidate, id, rectified.inverseTransform(), photo.cols(), photo.rows(), image,
                    image.canonicalToSource() == null
                            ? null
                            : image.canonicalToSource().withSpaces(
                                    "canonical-cutout", "rectified-workspace")));
        }
        return pieces;
    }

    /** Reports candidates left out for exceeding the cutout limit; their IDs are not reused. */
    static final class SkippedPieces {
        private final Consumer<String> listener;
        private int count;

        SkippedPieces(Consumer<String> listener) {
            this.listener = listener;
        }

        int count() {
            return count;
        }

        private String nextId(List<PieceCandidate> candidates) {
            return String.format("piece-%04d", candidates.size() + count + 1);
        }

        private void discard(List<PieceCandidate> candidates, PieceCandidate candidate,
                PieceImageExporter.OversizedCutoutException reason) {
            candidates.remove(candidate);
            candidate.close();
            count++;
            listener.accept("Warning: skipping piece candidate. " + reason.getMessage());
        }
    }

    private void reportDiscardedCandidates(
            String location, LoosePieceDetectionPipeline.DetectionResult detection) {
        if (detection.discardedCandidates() > 0) {
            progressListener.accept("The threshold detector omitted " + detection.discardedCandidates()
                    + " candidates " + location + " because its candidate limit was reached. "
                    + "Use a less crowded selection and review the results.");
        }
    }

    /**
     * Turns outlines found on the photo into workspace candidates, saving each cutout perspective-corrected at
     * the board's native resolution rather than the workspace's.
     */
    static List<PieceCandidateAnnotation> exportSlicedPieces(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            List<MatOfPoint> outlines,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            List<PieceCandidate> candidates,
            Path outputDirectory,
            SkippedPieces skipped) throws IOException {
        Mat toWorkspace = new Mat();
        Mat enlarge = Mat.eye(3, 3, CvType.CV_64F);
        Mat toNative = new Mat();
        Mat empty = new Mat();
        PieceCandidateSplitter splitter = new PieceCandidateSplitter();
        try {
            Core.invert(rectified.inverseTransform(), toWorkspace);
            enlarge.put(0, 0, 1 / rectified.scale());
            enlarge.put(1, 1, 1 / rectified.scale());
            Core.gemm(enlarge, toWorkspace, 1, empty, 0, toNative);
            List<MatOfPoint> ordered = new ArrayList<>();
            for (MatOfPoint outline : outlines) {
                MatOfPoint projected = transform(outline, toWorkspace);
                try {
                    if (PolygonContainment.contains(rectified.includedPolygon(), projected)) {
                        ordered.add(outline);
                    }
                } finally {
                    projected.release();
                }
            }
            ordered.sort(Comparator.comparingInt((MatOfPoint outline) -> Imgproc.boundingRect(outline).y)
                    .thenComparingInt(outline -> Imgproc.boundingRect(outline).x));
            List<Rect> bounds = new ArrayList<>();
            if (pieceSize != null) {
                for (MatOfPoint outline : ordered) {
                    MatOfPoint projected = transform(outline, toWorkspace);
                    try {
                        bounds.add(Imgproc.boundingRect(projected));
                    } finally {
                        projected.release();
                    }
                }
            }
            LoosePieceDetectionPipeline.PieceSizeEstimate splitSize = outsideSplitSize(pieceSize, bounds);
            List<PieceCandidateAnnotation> pieces = new ArrayList<>();
            for (MatOfPoint outline : ordered) {
                String id = skipped.nextId(candidates);
                PieceCandidate source = workspaceCandidate(
                        rectified.image(), transform(outline, toWorkspace), id);
                List<PieceCandidate> split;
                try {
                    split = splitSize == null
                            ? List.of(source)
                            : splitter.split(rectified.image(), source, splitSize, id,
                                    PieceCandidateSplitter.Algorithm.DISTANCE_PARTITION);
                } finally {
                    if (splitSize != null) {
                        source.close();
                    }
                }
                candidates.addAll(split);
                for (PieceCandidate candidate : split) {
                    boolean transformedOutline = split.size() != 1;
                    MatOfPoint sourceOutline = transformedOutline
                            ? transform(candidate.contour(), rectified.inverseTransform())
                            : outline;
                    try {
                        String candidateId = candidate.piece().id();
                        PieceImageExporter.Metadata image = writeNativeCutout(
                                photo, sourceOutline, toNative, candidate.piece(), outputDirectory, rectified);
                        pieces.add(toAnnotation(
                                candidate, candidateId, rectified.inverseTransform(), photo.cols(), photo.rows(), image,
                                image.canonicalToSource()));
                    } catch (PieceImageExporter.OversizedCutoutException oversized) {
                        skipped.discard(candidates, candidate, oversized);
                    } finally {
                        if (transformedOutline) {
                            sourceOutline.release();
                        }
                    }
                }
            }
            return pieces;
        } finally {
            toWorkspace.release();
            enlarge.release();
            toNative.release();
            empty.release();
        }
    }

    static LoosePieceDetectionPipeline.PieceSizeEstimate outsideSplitSize(
            LoosePieceDetectionPipeline.PieceSizeEstimate estimate, List<Rect> bounds) {
        if (estimate == null || bounds.size() < 10) {
            return estimate;
        }
        int[] widths = bounds.stream().mapToInt(rect -> rect.width).sorted().toArray();
        int[] heights = bounds.stream().mapToInt(rect -> rect.height).sorted().toArray();
        return new LoosePieceDetectionPipeline.PieceSizeEstimate(
                Math.max(estimate.width(), widths[widths.length / 2]),
                Math.max(estimate.height(), heights[heights.length / 2]));
    }

    private static PieceCandidate workspaceCandidate(Mat workspace, MatOfPoint contour, String id) {
        Rect bounds = Imgproc.boundingRect(contour);
        double aspectScore = 1 - Math.min(1, Math.abs(Math.log((double) bounds.width / bounds.height)) / Math.log(2.5));
        double rectangularity = Imgproc.contourArea(contour) / ((double) bounds.width * bounds.height);
        PuzzlePiece piece = new PuzzlePiece(
                id,
                new NormalizedBounds(
                        (double) bounds.x / workspace.cols(),
                        (double) bounds.y / workspace.rows(),
                        (double) bounds.width / workspace.cols(),
                        (double) bounds.height / workspace.rows()),
                contour.rows(),
                Math.max(0, Math.min(1, 0.65 * (1 - rectangularity) + 0.35 * aspectScore)));
        return new PieceCandidate(piece, contour, bounds);
    }

    static PieceImageExporter.Metadata writeNativeCutout(
            Mat photo, MatOfPoint outline, Mat toNative, PuzzlePiece piece, Path outputDirectory,
            PerspectiveCropper.RectifiedRegion rectified)
            throws IOException {
        MatOfPoint contour = transform(outline, toNative);
        Mat shift = Mat.eye(3, 3, CvType.CV_64F);
        Mat toCutout = new Mat();
        Mat cutout = new Mat();
        MatOfPoint local = null;
        try {
            Rect bounds = Imgproc.boundingRect(contour);
            PieceImageExporter.validateCutoutSize(contour, bounds, piece.id());
            shift.put(0, 2, -bounds.x);
            shift.put(1, 2, -bounds.y);
            Core.gemm(shift, toNative, 1, new Mat(), 0, toCutout);
            Imgproc.warpPerspective(photo, cutout, toCutout, bounds.size(), Imgproc.INTER_CUBIC);
            local = new MatOfPoint(java.util.Arrays.stream(contour.toArray())
                    .map(point -> new Point(point.x - bounds.x, point.y - bounds.y))
                    .toArray(Point[]::new));
            PieceCandidate candidate = new PieceCandidate(
                    piece, local, new Rect(0, 0, bounds.width, bounds.height));
            PieceImageExporter.Metadata image = PieceImageExporter.write(cutout, candidate, piece.id(),
                    outputDirectory.resolve("pieces"));
            CoordinateTransform photoToNativeCutout = new CoordinateTransform(
                    "photo", "native-cutout", "pixel", photo.cols(), photo.rows(), bounds.width, bounds.height,
                    matrixValues(toCutout));
            CoordinateTransform canonicalToWorkspace = image.canonicalToSource()
                    .withSpaces("canonical-cutout", "native-cutout")
                    .then(photoToNativeCutout.inverse())
                    .then(rectified.photoToWorkspace());
            return image.withCanonicalToWorkspace(canonicalToWorkspace);
        } finally {
            contour.release();
            shift.release();
            toCutout.release();
            cutout.release();
            if (local != null) {
                local.release();
            }
        }
    }

    private static MatOfPoint transform(MatOfPoint contour, Mat homography) {
        MatOfPoint2f source = new MatOfPoint2f(contour.toArray());
        MatOfPoint2f target = new MatOfPoint2f();
        try {
            Core.perspectiveTransform(source, target, homography);
            return new MatOfPoint(java.util.Arrays.stream(target.toArray())
                    .map(point -> new Point(Math.round(point.x), Math.round(point.y)))
                    .toArray(Point[]::new));
        } finally {
            source.release();
            target.release();
        }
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

    /** Removes cutouts left by an earlier run, which would otherwise look like current pieces. */
    private static void deletePieceImages(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (DirectoryStream<Path> images = Files.newDirectoryStream(directory, "piece-[0-9]*.png")) {
            for (Path image : images) {
                Files.delete(image);
            }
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
                saved.referenceAvailable(), saved.referenceObjectCorners(), saved.confirmedPieceCount());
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

    private static List<Double> matrixValues(Mat transform) {
        List<Double> values = new ArrayList<>(9);
        for (int row = 0; row < 3; row++) {
            for (int column = 0; column < 3; column++) {
                values.add(transform.get(row, column)[0]);
            }
        }
        return List.copyOf(values);
    }

    private static PieceCandidateAnnotation toAnnotation(
            PieceCandidate candidate,
            String id,
            Mat inverseTransform,
            int sourceWidth,
            int sourceHeight,
            PieceImageExporter.Metadata image,
            CoordinateTransform canonicalToWorkspace) {
        MatOfPoint2f contour = new MatOfPoint2f(candidate.contour().toArray());
        MatOfPoint2f simplified = new MatOfPoint2f();
        MatOfPoint2f sourceContour = new MatOfPoint2f();
        try {
            // pieces are small in the workspace, so a coarser tolerance would flatten their tabs
            Imgproc.approxPolyDP(contour, simplified, 1, true);
            Core.perspectiveTransform(simplified, sourceContour, inverseTransform);
            List<PixelPoint> rectifiedPolygon = toPixelPoints(simplified.toArray());
            List<PixelPoint> sourcePolygon = toPixelPoints(sourceContour.toArray());
            PixelBounds sourceBounds = boundsOf(sourcePolygon, sourceWidth, sourceHeight);
            Rect rectifiedBounds = candidate.pixelBounds();
            return new PieceCandidateAnnotation(
                    id,
                    sourceBounds,
                    sourcePolygon,
                    new PixelBounds(
                            rectifiedBounds.x, rectifiedBounds.y, rectifiedBounds.width, rectifiedBounds.height),
                    rectifiedPolygon,
                    candidate.piece().shapeConfidence(),
                    candidate.piece().contourPointCount(),
                    image.imageFile(),
                    image.canonicalRotationDegrees(),
                    canonicalToWorkspace);
        } finally {
            contour.release();
            simplified.release();
            sourceContour.release();
        }
    }

    private static List<PixelPoint> toPixelPoints(Point[] points) {
        return java.util.Arrays.stream(points)
                .map(point -> new PixelPoint((int) Math.round(point.x), (int) Math.round(point.y)))
                .toList();
    }

    private static PixelBounds boundsOf(List<PixelPoint> points, int imageWidth, int imageHeight) {
        int minX = points.stream().mapToInt(PixelPoint::x).min().orElse(0);
        int minY = points.stream().mapToInt(PixelPoint::y).min().orElse(0);
        int maxX = points.stream().mapToInt(PixelPoint::x).max().orElse(minX);
        int maxY = points.stream().mapToInt(PixelPoint::y).max().orElse(minY);
        minX = Math.max(0, Math.min(imageWidth - 1, minX));
        minY = Math.max(0, Math.min(imageHeight - 1, minY));
        maxX = Math.max(minX, Math.min(imageWidth - 1, maxX));
        maxY = Math.max(minY, Math.min(imageHeight - 1, maxY));
        return new PixelBounds(minX, minY, maxX - minX + 1, maxY - minY + 1);
    }

    private static List<JigsawImageService.AnnotationPoint> toPublicPoints(List<PixelPoint> points) {
        return points == null
                ? null
                : points.stream()
                        .map(point -> new JigsawImageService.AnnotationPoint(point.x(), point.y())).toList();
    }

    private static List<PixelPoint> toPixelPoints(List<JigsawImageService.AnnotationPoint> points) {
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
            Integer confirmedPieceCount) {
        InitialRegions(List<PixelPoint> board, List<PixelPoint> loosePieceRegion,
                PixelBounds referenceImage, List<PixelPoint> referenceCorners, Boolean referenceAvailable,
                List<PixelPoint> referenceObjectCorners) {
            this(board, loosePieceRegion, referenceImage, referenceCorners, referenceAvailable,
                    referenceObjectCorners, null);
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
