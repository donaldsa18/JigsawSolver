package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.imgcodecs.Imgcodecs;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.PuzzleReadiness;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Owns file-backed native inputs borrowed by the prepared puzzle until close. */
public final class PreparedSolveAssets implements AutoCloseable {
    private Mat workspace;
    private Mat board;
    private Mat foreground;
    private Mat occlusion;
    private final List<PieceCandidate> pieces = new ArrayList<>();
    private final List<PuzzleReadiness.Issue> annotationIssues = new ArrayList<>();
    private final List<Mat> cutouts = new ArrayList<>();
    private final Map<String, Mat> images = new HashMap<>();
    private BoardMatchingStage.Input input;
    private PreparedPuzzle prepared;
    private PuzzleReadiness readiness;

    private PreparedSolveAssets() {
    }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "Native workspace is borrowed until this owner is closed.")
    public Mat workspace() {
        return workspace;
    }
    public List<PieceCandidate> pieces() {
        return Collections.unmodifiableList(pieces);
    }
    public BoardMatchingStage.Input input() {
        return input;
    }
    public PreparedPuzzle prepared() {
        return prepared;
    }
    public PuzzleReadiness readiness() {
        return readiness;
    }

    public static PreparedSolveAssets load(SolveInputs inputs, SolveOptions options) throws IOException {
        PreparedSolveAssets assets = new PreparedSolveAssets();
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
