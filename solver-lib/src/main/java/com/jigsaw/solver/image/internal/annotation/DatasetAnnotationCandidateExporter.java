package com.jigsaw.solver.image.internal.annotation;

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

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.detection.PieceCandidateSplitter;
import com.jigsaw.solver.image.internal.detection.PieceImageExporter;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.geometry.PolygonContainment;
import com.jigsaw.solver.image.internal.model.AnnotationData.PieceCandidateAnnotation;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelBounds;
import com.jigsaw.solver.image.internal.model.AnnotationData.PixelPoint;

final class DatasetAnnotationCandidateExporter {
    private final Consumer<String> progressListener;

    DatasetAnnotationCandidateExporter(Consumer<String> progressListener) {
        this.progressListener = Objects.requireNonNull(progressListener, "progressListener");
    }

    /**
     * Detector results and outlines are borrowed; the returned result owns generated candidates until it is closed.
     */
    ExportedCandidates export(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            LoosePieceDetectionPipeline.DetectionResult looseDetection,
            Optional<List<MatOfPoint>> looseOutlines,
            AnnotationStrategy.Method detectionMethod,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm,
            List<MatOfPoint> boardOutlines,
            Point[] workspaceReference,
            Path outputDirectory) throws IOException {
        Objects.requireNonNull(looseDetection, "looseDetection");
        Objects.requireNonNull(looseOutlines, "looseOutlines");
        Objects.requireNonNull(detectionMethod, "detectionMethod");
        Objects.requireNonNull(boardAlgorithm, "boardAlgorithm");
        deletePieceImages(outputDirectory.resolve("pieces"));
        try (CandidateOwner owner = new CandidateOwner()) {
            List<PieceCandidate> candidates = owner.borrowedCandidates();
            SkippedPieces skipped = new SkippedPieces(progressListener);
            List<PieceCandidateAnnotation> annotations = looseOutlines.isPresent()
                    ? exportSlicedPieces(
                            photo, rectified, looseOutlines.get(),
                            detectionMethod.sizeAssistedSplitting() ? looseDetection.pieceSize() : null,
                            candidates, outputDirectory, skipped)
                    : exportDetectedPieces(photo, rectified, looseDetection, candidates, outputDirectory, skipped);
            Set<String> confirmedLooseIds = new HashSet<>();
            if (boardAlgorithm == JigsawImageService.BoardAnnotationAlgorithm.THRESHOLD) {
                annotations.addAll(exportBoardPieces(
                        photo, rectified, looseDetection.pieceSize(), candidates, outputDirectory, workspaceReference,
                        skipped));
                annotations.addAll(exportSlicedPieces(photo, rectified,
                        withoutDuplicateBoardOutlines(boardOutlines, rectified, candidates),
                        null, candidates, outputDirectory, skipped));
            } else if (boardAlgorithm != JigsawImageService.BoardAnnotationAlgorithm.NONE) {
                List<PieceCandidateAnnotation> onBoard = exportSlicedPieces(
                        photo, rectified, boardOutlines, null, candidates, outputDirectory, skipped);
                annotations.addAll(onBoard);
                if (boardAlgorithm == JigsawImageService.BoardAnnotationAlgorithm.TABLE) {
                    onBoard.forEach(piece -> confirmedLooseIds.add(piece.id()));
                }
            }
            if (skipped.count() > 0) {
                progressListener.accept("Warning: skipped " + skipped.count()
                        + " oversized piece candidate(s). Any real piece among them is missing from "
                        + "the results; review the preview.");
            }
            return owner.transfer(annotations, confirmedLooseIds);
        }
    }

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

    private List<PieceCandidateAnnotation> exportBoardPieces(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            LoosePieceDetectionPipeline.PieceSizeEstimate size,
            List<PieceCandidate> candidates,
            Path outputDirectory,
            Point[] workspaceReference,
            SkippedPieces skipped) throws IOException {
        progressListener.accept("Checking the board area for loose pieces...");
        try (LoosePieceDetectionPipeline.DetectionResult boardDetection = new LoosePieceDetectionPipeline()
                .detect(rectified.image(), null, rectified.excludedPolygon(), size, workspaceReference)) {
            reportDiscardedCandidates("on the board", boardDetection);
            return exportWorkspaceCandidates(photo, rectified, boardDetection.candidates(), size, candidates,
                    outputDirectory, skipped);
        }
    }

    static List<PieceCandidateAnnotation> exportWorkspaceCandidates(
            Mat photo,
            PerspectiveCropper.RectifiedRegion rectified,
            List<PieceCandidate> detected,
            LoosePieceDetectionPipeline.PieceSizeEstimate size,
            List<PieceCandidate> candidates,
            Path outputDirectory,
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

    static final class SkippedPieces {
        private final Consumer<String> listener;
        private int count;

        SkippedPieces(Consumer<String> listener) {
            this.listener = Objects.requireNonNull(listener, "listener");
        }

        int count() {
            return count;
        }

        private String nextId(List<PieceCandidate> candidates) {
            return String.format("piece-%04d", candidates.size() + count + 1);
        }

        private void discard(
                List<PieceCandidate> candidates,
                PieceCandidate candidate,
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
        double aspectScore = 1 - Math.min(1, Math.abs(Math.log((double) bounds.width / bounds.height))
                / Math.log(2.5));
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
        Mat empty = new Mat();
        MatOfPoint local = null;
        try {
            Rect bounds = Imgproc.boundingRect(contour);
            PieceImageExporter.validateCutoutSize(contour, bounds, piece.id());
            shift.put(0, 2, -bounds.x);
            shift.put(1, 2, -bounds.y);
            Core.gemm(shift, toNative, 1, empty, 0, toCutout);
            Imgproc.warpPerspective(photo, cutout, toCutout, bounds.size(), Imgproc.INTER_CUBIC);
            local = new MatOfPoint(java.util.Arrays.stream(contour.toArray())
                    .map(point -> new Point(point.x - bounds.x, point.y - bounds.y))
                    .toArray(Point[]::new));
            PieceImageExporter.Metadata image;
            try (PieceCandidate candidate = new PieceCandidate(
                    piece, local, new Rect(0, 0, bounds.width, bounds.height))) {
                local = null;
                image = PieceImageExporter.write(cutout, candidate, piece.id(), outputDirectory.resolve("pieces"));
            }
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
            empty.release();
            if (local != null) {
                local.release();
            }
        }
    }

    private static List<MatOfPoint> withoutDuplicateBoardOutlines(
            List<MatOfPoint> outlines, PerspectiveCropper.RectifiedRegion workspace, List<PieceCandidate> existing) {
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
            Imgproc.approxPolyDP(contour, simplified, 1, true);
            Core.perspectiveTransform(simplified, sourceContour, inverseTransform);
            List<PixelPoint> rectifiedPolygon = toPixelPoints(simplified.toArray());
            List<PixelPoint> sourcePolygon = toPixelPoints(sourceContour.toArray());
            PixelBounds sourceBounds = AnnotationPixelGeometry.boundsOf(sourcePolygon, sourceWidth, sourceHeight);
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

    static final class CandidateOwner implements AutoCloseable {
        private final List<PieceCandidate> candidates = new ArrayList<>();
        private boolean transferred;

        List<PieceCandidate> borrowedCandidates() {
            return candidates;
        }

        ExportedCandidates transfer(
                List<PieceCandidateAnnotation> annotations, Set<String> confirmedLooseIds) {
            ExportedCandidates result = new ExportedCandidates(annotations, confirmedLooseIds, candidates);
            transferred = true;
            return result;
        }

        @Override
        public void close() {
            if (!transferred) {
                candidates.forEach(PieceCandidate::close);
            }
        }
    }

    static final class ExportedCandidates implements AutoCloseable {
        private final List<PieceCandidate> candidates;
        private final List<PieceCandidateAnnotation> annotations;
        private final Set<String> confirmedLooseIds;
        private boolean closed;

        private ExportedCandidates(
                List<PieceCandidateAnnotation> annotations,
                Set<String> confirmedLooseIds,
                List<PieceCandidate> candidates) {
            this.annotations = List.copyOf(annotations);
            this.confirmedLooseIds = Set.copyOf(confirmedLooseIds);
            this.candidates = List.copyOf(candidates);
        }

        List<PieceCandidateAnnotation> annotations() {
            return annotations;
        }

        Set<String> confirmedLooseIds() {
            return confirmedLooseIds;
        }

        /** Returns a new mask owned by the caller. */
        Mat tracePiecesMask(Mat workspace) throws IOException {
            if (closed) {
                throw new IllegalStateException("Exported candidates have been closed.");
            }
            return PieceImageExporter.tracePiecesMask(workspace, candidates);
        }

        @Override
        public void close() {
            if (!closed) {
                closed = true;
                candidates.forEach(PieceCandidate::close);
            }
        }
    }
}
