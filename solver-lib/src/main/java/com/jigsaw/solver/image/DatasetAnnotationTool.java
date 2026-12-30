package com.jigsaw.solver.image;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.Objects;
import java.util.function.Consumer;

final class DatasetAnnotationTool {
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Consumer<String> progressListener;
    private final Consumer<JigsawImageService.ProcessingStage> stages;

    DatasetAnnotationTool() {
        this(message -> { });
    }

    DatasetAnnotationTool(Consumer<String> progressListener) {
        this(progressListener, stage -> { });
    }

    DatasetAnnotationTool(Consumer<String> progressListener, Consumer<JigsawImageService.ProcessingStage> stages) {
        this.progressListener = Objects.requireNonNull(progressListener, "progressListener");
        this.stages = Objects.requireNonNull(stages, "stages");
    }

    Annotations annotate(
            Mat photo, Path photoPath, Path outputDirectory, JigsawImageService.RegionSelector selector)
            throws IOException {
        InitialRegions initial = loadExistingRegions(
                outputDirectory.resolve("annotations.json"), photoPath, photo.cols(), photo.rows());
        List<PixelPoint> savedReferenceCorners = initial == null ? null : initial.referenceCorners();
        if (savedReferenceCorners == null && initial != null && initial.referenceImage() != null) {
            savedReferenceCorners = cornersOf(initial.referenceImage());
        }
        JigsawImageService.AnnotationRegions previous = initial == null ? null
                : new JigsawImageService.AnnotationRegions(
                        toPublicPoints(initial.board()), toPublicPoints(initial.loosePieceRegion()),
                        toPublicPoints(savedReferenceCorners));
        JigsawImageService.AnnotationRegions selection =
                selector.select(OpenCvImages.selectionPreview(photo), Optional.ofNullable(previous));
        if (selection == null) {
            throw new IOException("Region selector returned no selection.");
        }
        List<PixelPoint> board = toPixelPoints(selection.board());
        List<PixelPoint> looseRegion = toPixelPoints(selection.loosePieceRegion());
        List<PixelPoint> referenceCorners = toPixelPoints(selection.referenceCorners());
        validateCorners(board, photo.cols(), photo.rows(), "board");
        validateCorners(looseRegion, photo.cols(), photo.rows(), "loose-piece area");
        validateCorners(referenceCorners, photo.cols(), photo.rows(), "reference-artwork");
        PixelBounds referenceImage = boundsOf(referenceCorners, photo.cols(), photo.rows());
        return new Annotations(
                photoPath.toAbsolutePath().toString(),
                photo.cols(),
                photo.rows(),
                List.copyOf(board),
                List.copyOf(looseRegion),
                referenceImage,
                List.copyOf(referenceCorners),
                null,
                List.of());
    }

    Annotations annotateSavedRegions(Mat photo, Path photoPath, Path outputDirectory) throws IOException {
        Path annotationPath = outputDirectory.resolve("annotations.json");
        InitialRegions initial = loadExistingRegions(annotationPath, photoPath, photo.cols(), photo.rows());
        if (initial == null) {
            throw new IOException("Silent annotation requires existing regions in " + annotationPath);
        }
        List<PixelPoint> referenceCorners = initial.referenceCorners();
        if (referenceCorners == null && initial.referenceImage() != null) {
            referenceCorners = cornersOf(initial.referenceImage());
        }
        if (referenceCorners == null) {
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
                List.of());
    }

    Annotations process(Mat photo, Annotations selection, Path outputDirectory) throws IOException {
        stages.accept(JigsawImageService.ProcessingStage.RECTIFY_WORKSPACE);
        Point[] boardCorners = toOpenCvPoints(selection.board());
        Point[] looseCorners = toOpenCvPoints(selection.loosePieceRegion());
        try (PerspectiveCropper.RectifiedRegion rectified =
                     PerspectiveCropper.rectifyRegion(photo, boardCorners, looseCorners)) {
            stages.accept(JigsawImageService.ProcessingStage.DETECT_PIECES);
            progressListener.accept("Detecting loose pieces outside the board...");
            try (LoosePieceDetectionPipeline.DetectionResult looseDetection =
                         new LoosePieceDetectionPipeline().detect(
                                 rectified.image(), rectified.excludedPolygon(), rectified.includedPolygon())) {
                stages.accept(JigsawImageService.ProcessingStage.CUT_PIECES);
                progressListener.accept("Cutting out the pieces...");
                LoosePieceDetectionPipeline.PieceSizeEstimate size = looseDetection.pieceSize();
                Optional<List<MatOfPoint>> outlines = GrabCutPieceSlicer.slice(
                        photo, looseCorners, boardCorners, photoPieceSize(size, rectified));
                progressListener.accept(outlines.isPresent()
                        ? "A warm background appears dominant; using the warm-table slicer. Review the piece outlines."
                        : "Warm-table slicing was unsuitable or piece size was unavailable; using the "
                                + "threshold detector instead. Review the piece outlines.");
                List<PieceCandidate> candidates = new ArrayList<>();
                try {
                    deletePieceImages(outputDirectory.resolve("pieces"));
                    List<PieceCandidateAnnotation> pieces = outlines.isPresent()
                            ? exportSlicedPieces(photo, rectified, outlines.get(), candidates, outputDirectory)
                            : exportDetectedPieces(photo, rectified, looseDetection, candidates, outputDirectory);
                    Annotations processed = new Annotations(
                            selection.photo(),
                            selection.imageWidth(),
                            selection.imageHeight(),
                            selection.board(),
                            selection.loosePieceRegion(),
                            selection.referenceImage(),
                            selection.referenceCorners(),
                            size == null ? null : new EstimatedPieceSize(size.width(), size.height()),
                            List.copyOf(pieces));
                    Mat foregroundMask = PieceImageExporter.tracePiecesMask(rectified.image(), candidates);
                    try {
                        BoardPieceTraceReport boardTrace =
                                write(photo, processed, rectified, foregroundMask, outputDirectory);
                        processed = new Annotations(
                                processed.photo(), processed.imageWidth(), processed.imageHeight(),
                                processed.board(), processed.loosePieceRegion(), processed.referenceImage(),
                                processed.referenceCorners(), processed.estimatedPieceSize(),
                                processed.pieceCandidates(), 0, null, boardTrace);
                    } finally {
                        foregroundMask.release();
                    }
                    return processed;
                } finally {
                    candidates.forEach(PieceCandidate::close);
                    outlines.ifPresent(list -> list.forEach(MatOfPoint::release));
                }
            }
        }
    }

    /** Fallback for photos the GrabCut slicer declines: threshold detection on the workspace image. */
    private List<PieceCandidateAnnotation> exportDetectedPieces(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            LoosePieceDetectionPipeline.DetectionResult looseDetection,
            List<PieceCandidate> candidates,
            Path outputDirectory) throws IOException {
        progressListener.accept("Checking the board area for loose pieces...");
        try (LoosePieceDetectionPipeline.DetectionResult boardDetection = new LoosePieceDetectionPipeline()
                .detect(rectified.image(), null, rectified.excludedPolygon(), looseDetection.pieceSize())) {
            reportDiscardedCandidates("outside the board", looseDetection);
            reportDiscardedCandidates("on the board", boardDetection);
            List<PieceCandidate> detected = new ArrayList<>(looseDetection.candidates());
            detected.addAll(boardDetection.candidates());
            PieceCandidateSplitter splitter = new PieceCandidateSplitter();
            for (int index = 0; index < detected.size(); index++) {
                candidates.addAll(splitter.split(rectified.image(), detected.get(index),
                        looseDetection.pieceSize(), String.format("piece-%04d", index + 1)));
            }
            List<PieceCandidateAnnotation> pieces = new ArrayList<>();
            for (PieceCandidate candidate : candidates) {
                String id = candidate.piece().id();
                PieceImageExporter.Metadata image = PieceImageExporter.write(
                        rectified.image(), candidate, id, outputDirectory.resolve("pieces"));
                pieces.add(toAnnotation(
                        candidate, id, rectified.inverseTransform(), photo.cols(), photo.rows(), image));
            }
            return pieces;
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
    private static List<PieceCandidateAnnotation> exportSlicedPieces(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            List<MatOfPoint> outlines,
            List<PieceCandidate> candidates,
            Path outputDirectory) throws IOException {
        Mat toWorkspace = new Mat();
        Mat enlarge = Mat.eye(3, 3, CvType.CV_64F);
        Mat toNative = new Mat();
        Mat empty = new Mat();
        try {
            Core.invert(rectified.inverseTransform(), toWorkspace);
            enlarge.put(0, 0, 1 / rectified.scale());
            enlarge.put(1, 1, 1 / rectified.scale());
            Core.gemm(enlarge, toWorkspace, 1, empty, 0, toNative);
            List<MatOfPoint> ordered = outlines.stream()
                    .sorted(Comparator.comparingInt((MatOfPoint outline) -> Imgproc.boundingRect(outline).y)
                            .thenComparingInt(outline -> Imgproc.boundingRect(outline).x))
                    .toList();
            List<PieceCandidateAnnotation> pieces = new ArrayList<>();
            for (MatOfPoint outline : ordered) {
                String id = String.format("piece-%04d", candidates.size() + 1);
                PieceCandidate candidate =
                        workspaceCandidate(rectified.image(), transform(outline, toWorkspace), id);
                candidates.add(candidate);
                PieceImageExporter.Metadata image =
                        writeNativeCutout(photo, outline, toNative, candidate.piece(), outputDirectory);
                pieces.add(toAnnotation(
                        candidate, id, rectified.inverseTransform(), photo.cols(), photo.rows(), image));
            }
            return pieces;
        } finally {
            toWorkspace.release();
            enlarge.release();
            toNative.release();
            empty.release();
        }
    }

    private static PieceCandidate workspaceCandidate(Mat workspace, MatOfPoint contour, String id) {
        Rect bounds = Imgproc.boundingRect(contour);
        double aspectScore =
                1 - Math.min(1, Math.abs(Math.log((double) bounds.width / bounds.height)) / Math.log(2.5));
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

    private static PieceImageExporter.Metadata writeNativeCutout(
            Mat photo, MatOfPoint outline, Mat toNative, PuzzlePiece piece, Path outputDirectory)
            throws IOException {
        MatOfPoint contour = transform(outline, toNative);
        Mat shift = Mat.eye(3, 3, CvType.CV_64F);
        Mat toCutout = new Mat();
        Mat cutout = new Mat();
        MatOfPoint local = null;
        try {
            Rect bounds = Imgproc.boundingRect(contour);
            shift.put(0, 2, -bounds.x);
            shift.put(1, 2, -bounds.y);
            Core.gemm(shift, toNative, 1, new Mat(), 0, toCutout);
            Imgproc.warpPerspective(photo, cutout, toCutout, bounds.size(), Imgproc.INTER_CUBIC);
            local = new MatOfPoint(java.util.Arrays.stream(contour.toArray())
                    .map(point -> new Point(point.x - bounds.x, point.y - bounds.y))
                    .toArray(Point[]::new));
            PieceCandidate candidate = new PieceCandidate(
                    piece, local, new Rect(0, 0, bounds.width, bounds.height));
            return PieceImageExporter.write(cutout, candidate, piece.id(), outputDirectory.resolve("pieces"));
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
        Annotations saved = JSON.readValue(annotationPath.toFile(), Annotations.class);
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
        validateCorners(saved.loosePieceRegion(), imageWidth, imageHeight, "loose-piece area");
        validateBounds(saved.referenceImage(), imageWidth, imageHeight);
        if (saved.referenceCorners() != null) {
            validateCorners(saved.referenceCorners(), imageWidth, imageHeight, "reference-artwork");
        }
        return new InitialRegions(
                saved.board(), saved.loosePieceRegion(), saved.referenceImage(), saved.referenceCorners());
    }

    private BoardPieceTraceReport write(
            Mat photo,
            Annotations annotations,
            PerspectiveCropper.RectifiedRegion rectified,
            Mat foregroundMask,
            Path outputDirectory) throws IOException {
        stages.accept(JigsawImageService.ProcessingStage.PREPARE_BOARD);
        progressListener.accept("Saving board crop and scaled annotation previews...");
        Point[] boardCorners = toOpenCvPoints(annotations.board());
        Mat board = PerspectiveCropper.rectify(photo, boardCorners);
        LoosePieceDetectionPipeline.PieceSizeEstimate boardPieceSize = boardPieceSize(
                board, rectified.excludedPolygon(), annotations.estimatedPieceSize());
        BoardPieceTraceReport boardTrace;
        try {
            Mat boardWithoutBackground = new BoardBackgroundRemover()
                    .remove(board, photo, boardCorners, boardPieceSize);
            Mat correctedReference = null;
            try {
                OpenCvImages.writeImage(outputDirectory.resolve("board-region.jpg"), board);
                if (annotations.referenceCorners() != null || annotations.referenceImage() != null) {
                    writeReferenceImage(photo, annotations, outputDirectory);
                    correctedReference = refineBoardForeground(boardWithoutBackground, boardPieceSize, outputDirectory);
                }
                OpenCvImages.writeImage(
                        outputDirectory.resolve("board-region-background-removed.png"), boardWithoutBackground);
                Mat boardForegroundMask = new Mat();
                try {
                    Core.extractChannel(boardWithoutBackground, boardForegroundMask, 3);
                    Mat puzzleForegroundMask = excludeLooseCandidatesFromBoardMask(
                            boardForegroundMask,
                            LooseCandidateFilter.notMatchingArtwork(
                                    board, correctedReference, annotations.pieceCandidates(), boardCorners),
                            boardCorners);
                    try {
                        stages.accept(JigsawImageService.ProcessingStage.TRACE_BOARD);
                        boardTrace = writeBoardPieceTraces(
                                board, boardForegroundMask, puzzleForegroundMask, boardPieceSize, outputDirectory);
                    } finally {
                        puzzleForegroundMask.release();
                    }
                } finally {
                    boardForegroundMask.release();
                }
            } finally {
                boardWithoutBackground.release();
                if (correctedReference != null) {
                    correctedReference.release();
                }
            }
        } finally {
            board.release();
        }

        stages.accept(JigsawImageService.ProcessingStage.WRITE_PREVIEWS);
        Mat rectifiedLooseMask = polygonMask(
                rectified.image().rows(),
                rectified.image().cols(),
                new MatOfPoint(rectified.includedPolygon()),
                null);
        Mat rectifiedLoose = new Mat(
                rectified.image().rows(), rectified.image().cols(), rectified.image().type(),
                new Scalar(127, 127, 127));
        Mat backgroundRemoved = transparentImage(rectified.image(), foregroundMask);
        try {
            rectified.image().copyTo(rectifiedLoose, rectifiedLooseMask);
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-rectified.jpg"), rectifiedLoose);
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-background-removed.png"), backgroundRemoved);
        } finally {
            rectifiedLooseMask.release();
            rectifiedLoose.release();
            backgroundRemoved.release();
        }

        Mat preview = OpenCvImages.createPreview(photo);
        double scaleX = (double) preview.cols() / photo.cols();
        double scaleY = (double) preview.rows() / photo.rows();
        MatOfPoint boardContour = scaledContour(annotations.board(), scaleX, scaleY);
        MatOfPoint looseContour = scaledContour(annotations.loosePieceRegion(), scaleX, scaleY);
        Mat looseMask = polygonMask(
                preview.rows(),
                preview.cols(),
                new MatOfPoint(looseContour.toArray()),
                new MatOfPoint(boardContour.toArray()));
        Mat loosePhoto = new Mat(preview.rows(), preview.cols(), preview.type(), new Scalar(127, 127, 127));
        try {
            preview.copyTo(loosePhoto, looseMask);
            Imgproc.polylines(preview, List.of(boardContour), true, new Scalar(0, 140, 255), 3);
            Imgproc.polylines(preview, List.of(looseContour), true, new Scalar(255, 180, 0), 3);
            for (PieceCandidateAnnotation piece : annotations.pieceCandidates()) {
                MatOfPoint polygon = scaledContour(piece.polygon(), scaleX, scaleY);
                try {
                    Imgproc.polylines(preview, List.of(polygon), true, new Scalar(0, 220, 0), 1);
                } finally {
                    polygon.release();
                }
            }
            if (annotations.referenceCorners() != null || annotations.referenceImage() != null) {
                if (annotations.referenceCorners() != null) {
                    MatOfPoint referenceContour =
                            scaledContour(annotations.referenceCorners(), scaleX, scaleY);
                    try {
                        Imgproc.polylines(preview, List.of(referenceContour), true, new Scalar(0, 220, 0), 3);
                    } finally {
                        referenceContour.release();
                    }
                } else {
                    Imgproc.rectangle(preview, scaledBounds(annotations.referenceImage(), scaleX, scaleY),
                            new Scalar(0, 220, 0), 3);
                }
            }
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-excluding-board.jpg"), loosePhoto);
            OpenCvImages.writeImage(outputDirectory.resolve("annotations-preview.jpg"), preview);
        } finally {
            boardContour.release();
            looseContour.release();
            looseMask.release();
            loosePhoto.release();
            preview.release();
        }
        return boardTrace;
    }

    private void writeReferenceImage(Mat photo, Annotations annotations, Path outputDirectory)
            throws IOException {
        Path output = outputDirectory.resolve("reference-image.jpg");
        if (annotations.referenceCorners() == null) {
            Mat reference = photo.submat(toOpenCvRectangle(annotations.referenceImage()));
            try {
                OpenCvImages.writeImage(output, reference);
            } finally {
                reference.release();
            }
            return;
        }
        CurvedReferenceRectifier.Result rectification = CurvedReferenceRectifier.rectify(
                photo, toOpenCvPoints(annotations.referenceCorners()));
        try {
            progressListener.accept(rectification.dewarped()
                    ? "Detected printed-artwork boundaries and aligned them to the crop edges."
                    : "Printed-artwork boundary detection was uncertain; using perspective-corrected reference image.");
            OpenCvImages.writeImage(output, rectification.image());
        } finally {
            rectification.image().release();
        }
    }

    /**
     * Cleans the board cutout against the reference and saves the color-corrected reference, which is returned
     * unless the correction was unreliable.
     */
    private Mat refineBoardForeground(Mat boardWithoutBackground,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Path outputDirectory)
            throws IOException {
        stages.accept(JigsawImageService.ProcessingStage.REFINE_BOARD);
        progressListener.accept("Refining the board cutout against the reference image (this takes a minute or two)...");
        Mat board = OpenCvImages.readColor(outputDirectory.resolve("board-region.jpg"));
        Mat reference = null;
        try {
            reference = OpenCvImages.readColor(outputDirectory.resolve("reference-image.jpg"));
            BoardForegroundRefiner.Result result =
                    BoardForegroundRefiner.refine(board, boardWithoutBackground, reference, pieceSize);
            Path correctedPath = outputDirectory.resolve("reference-image-board-corrected.jpg");
            if (result.correctedReference() == null) {
                Files.deleteIfExists(correctedPath);
                progressListener.accept("Board refinement was unavailable or uncertain; keeping the original "
                        + "reference image and cutout. " + result.note());
                return null;
            }
            try {
                if (result.mask() != null) {
                    Core.insertChannel(result.mask(), boardWithoutBackground, 3);
                }
                OpenCvImages.writeImage(correctedPath, result.correctedReference());
                progressListener.accept((result.mask() == null
                        ? "Keeping the original board cutout; created a color-corrected reference. "
                        : "Refined the board cutout and created a color-corrected reference. ") + result.note());
                return result.correctedReference();
            } catch (IOException | RuntimeException | Error exception) {
                result.correctedReference().release();
                throw exception;
            } finally {
                if (result.mask() != null) {
                    result.mask().release();
                }
            }
        } finally {
            board.release();
            if (reference != null) {
                reference.release();
            }
        }
    }

    private BoardPieceTraceReport writeBoardPieceTraces(
            Mat board,
            Mat foregroundMask,
            Mat outlineForegroundMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            Path outputDirectory) throws IOException {
        // Tracing and outlining only read their inputs, so they run side by side.
        ForkJoinTask<BoardPieceTracer.TraceResult> tracing = ForkJoinPool.commonPool().submit(
                () -> new BoardPieceTracer().trace(board, foregroundMask, pieceSize));
        progressListener.accept("Outlining the placed pieces...");
        PlacedPieceOutliner.Result outlines;
        try {
            outlines = PlacedPieceOutliner.outline(board, outlineForegroundMask);
        } finally {
            // The caller releases the images, so the trace must have finished with them.
            tracing.quietlyJoin();
        }
        BoardPieceTracer.TraceResult result = tracing.join();
        PuzzleProgress puzzleProgress = outlines.columns() == 0 ? null : new PuzzleProgress(
                outlines.columns(), outlines.rows(), outlines.totalPieces(), outlines.placedPieces());
        progressListener.accept(puzzleProgress == null
                ? "No piece grid was found; the piece count is unknown and only gap edges are outlined."
                : String.format("Puzzle: about %d pieces (%d x %d). Placed: %d (%d%%), still to place: %d.",
                        puzzleProgress.totalPieces(), puzzleProgress.columns(), puzzleProgress.rows(),
                        puzzleProgress.placedPieces(),
                        Math.round(100.0 * puzzleProgress.placedPieces() / puzzleProgress.totalPieces()),
                        puzzleProgress.totalPieces() - puzzleProgress.placedPieces()));
        Mat gapOutline = BoardPieceTracer.createObservedGapOutline(
                board, outlineForegroundMask, outlines.seams(), outlines.columns(), outlines.rows());
        List<BoardPieceTraceAnnotation> traces = new ArrayList<>();
        List<BoardPieceTraceAnnotation> gaps = new ArrayList<>();
        try {
            for (int index = 0; index < result.traces().size(); index++) {
                BoardPieceTracer.BoundaryTrace trace = result.traces().get(index);
                traces.add(new BoardPieceTraceAnnotation(
                        String.format("placed-piece-%04d", index + 1),
                        new PixelBounds(
                                trace.bounds().x, trace.bounds().y,
                                trace.bounds().width, trace.bounds().height),
                        toPixelPoints(trace.polygon()),
                        trace.confidence()));
            }
            for (int index = 0; index < result.gaps().size(); index++) {
                BoardPieceTracer.BoundaryTrace gap = result.gaps().get(index);
                gaps.add(new BoardPieceTraceAnnotation(
                        String.format("missing-slot-%04d", index + 1),
                        new PixelBounds(
                                gap.bounds().x, gap.bounds().y,
                                gap.bounds().width, gap.bounds().height),
                        toPixelPoints(gap.polygon()),
                        gap.confidence()));
            }
            Files.createDirectories(outputDirectory);
            OpenCvImages.writeImage(outputDirectory.resolve("board-gap-outline.png"), gapOutline);
            return new BoardPieceTraceReport(
                            board.cols(),
                            board.rows(),
                            pieceSize == null ? null
                                    : new EstimatedPieceSize(pieceSize.width(), pieceSize.height()),
                            result.note(),
                            puzzleProgress,
                            List.copyOf(traces),
                            List.copyOf(gaps));
        } finally {
            gapOutline.release();
        }
    }

    static Mat excludeLooseCandidatesFromBoardMask(
            Mat foregroundMask,
            List<PieceCandidateAnnotation> candidates,
            Point[] boardCorners) {
        if (foregroundMask.empty() || foregroundMask.channels() != 1
                || candidates == null || boardCorners == null || boardCorners.length != 4) {
            throw new IllegalArgumentException(
                    "Board-mask refinement requires a foreground mask, loose-piece candidates, and four board corners.");
        }
        if (candidates.isEmpty()) {
            return foregroundMask.clone();
        }

        MatOfPoint2f sourceCorners = new MatOfPoint2f(boardCorners);
        MatOfPoint2f boardCornersOutput = new MatOfPoint2f(
                new Point(0, 0),
                new Point(foregroundMask.cols() - 1, 0),
                new Point(foregroundMask.cols() - 1, foregroundMask.rows() - 1),
                new Point(0, foregroundMask.rows() - 1));
        MatOfPoint2f boardSourceContour = new MatOfPoint2f(boardCorners);
        Mat sourceToBoard = Imgproc.getPerspectiveTransform(sourceCorners, boardCornersOutput);
        Mat exclusions = Mat.zeros(foregroundMask.rows(), foregroundMask.cols(), foregroundMask.type());
        Mat includeMask = new Mat();
        Mat puzzleMask = new Mat();
        try {
            for (PieceCandidateAnnotation candidate : candidates) {
                if (candidate.polygon() == null || candidate.polygon().size() < 3) {
                    throw new IllegalArgumentException(
                            "Loose-piece candidate " + candidate.id() + " has no usable source polygon.");
                }
                Point[] sourcePoints = toOpenCvPoints(candidate.polygon());
                double centerX = 0;
                double centerY = 0;
                for (Point point : sourcePoints) {
                    centerX += point.x / sourcePoints.length;
                    centerY += point.y / sourcePoints.length;
                }
                if (Imgproc.pointPolygonTest(boardSourceContour, new Point(centerX, centerY), false) < 0) {
                    continue;
                }
                MatOfPoint2f sourcePolygon = new MatOfPoint2f(sourcePoints);
                MatOfPoint2f boardPolygon = new MatOfPoint2f();
                MatOfPoint exclusionPolygon = null;
                try {
                    Core.perspectiveTransform(sourcePolygon, boardPolygon, sourceToBoard);
                    exclusionPolygon = new MatOfPoint(boardPolygon.toArray());
                    Imgproc.fillPoly(exclusions, List.of(exclusionPolygon), new Scalar(255));
                } finally {
                    sourcePolygon.release();
                    boardPolygon.release();
                    if (exclusionPolygon != null) {
                        exclusionPolygon.release();
                    }
                }
            }
            Core.bitwise_not(exclusions, includeMask);
            Core.bitwise_and(foregroundMask, includeMask, puzzleMask);
            return puzzleMask;
        } catch (RuntimeException | Error exception) {
            puzzleMask.release();
            throw exception;
        } finally {
            sourceCorners.release();
            boardCornersOutput.release();
            boardSourceContour.release();
            sourceToBoard.release();
            exclusions.release();
            includeMask.release();
        }
    }

    private static LoosePieceDetectionPipeline.PieceSizeEstimate boardPieceSize(
            Mat board,
            Point[] boardInWorkspace,
            EstimatedPieceSize workspacePieceSize) {
        if (workspacePieceSize == null) {
            return null;
        }
        double workspaceWidth = (distance(boardInWorkspace[0], boardInWorkspace[1])
                + distance(boardInWorkspace[3], boardInWorkspace[2])) / 2;
        double workspaceHeight = (distance(boardInWorkspace[0], boardInWorkspace[3])
                + distance(boardInWorkspace[1], boardInWorkspace[2])) / 2;
        if (workspaceWidth <= 0 || workspaceHeight <= 0) {
            return null;
        }
        return new LoosePieceDetectionPipeline.PieceSizeEstimate(
                Math.max(1, (int) Math.round(workspacePieceSize.width() * board.cols() / workspaceWidth)),
                Math.max(1, (int) Math.round(workspacePieceSize.height() * board.rows() / workspaceHeight)));
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }

    private static Mat polygonMask(
            int rows, int columns, MatOfPoint includedContour, MatOfPoint excludedContour) {
        Mat mask = Mat.zeros(rows, columns, org.opencv.core.CvType.CV_8UC1);
        try {
            Imgproc.fillPoly(mask, List.of(includedContour), new Scalar(255));
            if (excludedContour != null) {
                Imgproc.fillPoly(mask, List.of(excludedContour), new Scalar(0));
            }
            return mask;
        } finally {
            includedContour.release();
            if (excludedContour != null) {
                excludedContour.release();
            }
        }
    }

    private static Mat transparentImage(Mat image, Mat alpha) {
        List<Mat> channels = new ArrayList<>();
        Core.split(image, channels);
        channels.add(alpha.clone());
        Mat rgba = new Mat();
        try {
            Core.merge(channels, rgba);
            return rgba;
        } finally {
            channels.forEach(Mat::release);
        }
    }

    private static PieceCandidateAnnotation toAnnotation(
            PieceCandidate candidate,
            String id,
            Mat inverseTransform,
            int sourceWidth,
            int sourceHeight,
            PieceImageExporter.Metadata image) {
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
                    image.canonicalRotationDegrees());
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

    private static MatOfPoint scaledContour(List<PixelPoint> points, double scaleX, double scaleY) {
        return new MatOfPoint(points.stream()
                .map(point -> new Point(point.x() * scaleX, point.y() * scaleY))
                .toArray(Point[]::new));
    }

    private static Rect scaledBounds(PixelBounds bounds, double scaleX, double scaleY) {
        int left = (int) Math.round(bounds.x() * scaleX);
        int top = (int) Math.round(bounds.y() * scaleY);
        int right = (int) Math.round((bounds.x() + bounds.width()) * scaleX);
        int bottom = (int) Math.round((bounds.y() + bounds.height()) * scaleY);
        return new Rect(left, top, Math.max(1, right - left), Math.max(1, bottom - top));
    }

    private static List<JigsawImageService.AnnotationPoint> toPublicPoints(List<PixelPoint> points) {
        return points == null ? null : points.stream()
                .map(point -> new JigsawImageService.AnnotationPoint(point.x(), point.y())).toList();
    }

    private static List<PixelPoint> toPixelPoints(List<JigsawImageService.AnnotationPoint> points) {
        return points == null ? null : points.stream()
                .map(point -> point == null ? null : new PixelPoint(point.x(), point.y())).toList();
    }

    static void validateCorners(
            List<PixelPoint> points, int imageWidth, int imageHeight, String regionName) throws IOException {
        if (points == null || points.size() != 4
                || points.stream().anyMatch(point -> point == null || point.x() < 0 || point.x() >= imageWidth
                        || point.y() < 0 || point.y() >= imageHeight)) {
            throw new IOException("Invalid " + regionName + " corners.");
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

    private static Rect toOpenCvRectangle(PixelBounds bounds) {
        return new Rect(bounds.x(), bounds.y(), bounds.width(), bounds.height());
    }

    static Point[] toOpenCvPoints(List<PixelPoint> points) {
        return points.stream()
                .map(point -> new Point(point.x(), point.y()))
                .toArray(Point[]::new);
    }

    record InitialRegions(
            List<PixelPoint> board,
            List<PixelPoint> loosePieceRegion,
            PixelBounds referenceImage,
            List<PixelPoint> referenceCorners) {
    }

    @JsonIgnoreProperties({"previousRuns", "cache", "historyFormatVersion", "report"})
    record Annotations(
            String photo,
            int imageWidth,
            int imageHeight,
            List<PixelPoint> board,
            List<PixelPoint> loosePieceRegion,
            PixelBounds referenceImage,
            List<PixelPoint> referenceCorners,
            EstimatedPieceSize estimatedPieceSize,
            List<PieceCandidateAnnotation> pieceCandidates,
            int formatVersion,
            String artifactDirectory,
            BoardPieceTraceReport boardTrace,
            ReferenceAlignment referenceAlignment) {
        Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace, null);
        }

        Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, 0, null, null);
        }
    }

    record ReferenceAlignment(String boardFingerprint, String referenceFingerprint) {
    }

    record BoardPieceTraceReport(
            int boardWidth,
            int boardHeight,
            EstimatedPieceSize estimatedPieceSize,
            String note,
            PuzzleProgress progress,
            List<BoardPieceTraceAnnotation> traces,
            List<BoardPieceTraceAnnotation> gaps) {
    }

    private record PuzzleProgress(int columns, int rows, int totalPieces, int placedPieces) {
    }

    private record BoardPieceTraceAnnotation(
            String id,
            PixelBounds bounds,
            List<PixelPoint> polygon,
            double confidence) {
    }

    record EstimatedPieceSize(int width, int height) {
    }

    record PieceCandidateAnnotation(
            String id,
            PixelBounds bounds,
            List<PixelPoint> polygon,
            PixelBounds rectifiedBounds,
            List<PixelPoint> rectifiedPolygon,
            double confidence,
            int contourPointCount,
            String imageFile,
            double canonicalRotationDegrees) {
    }

    record PixelPoint(int x, int y) {
    }

    record PixelBounds(int x, int y, int width, int height) {
    }
}
