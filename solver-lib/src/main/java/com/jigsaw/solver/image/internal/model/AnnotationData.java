package com.jigsaw.solver.image.internal.model;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.jigsaw.solver.image.CoordinateTransform;
import com.jigsaw.solver.image.PuzzleReadiness.GridProvenance;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;

/** Saved annotation data shared by image processing, solvers and run storage. */
// Namespace for the related annotation records.
@SuppressWarnings("PMD.MissingStaticMethodInNonInstantiatableClass")
public final class AnnotationData {
    private AnnotationData() {
    }

    @JsonIgnoreProperties({"previousRuns", "cache", "historyFormatVersion", "report"})
    public record Annotations(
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
            ReferenceAlignment referenceAlignment,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean artworkAvailable,
            @JsonInclude(JsonInclude.Include.NON_NULL) Boolean referenceAvailable,
            @JsonInclude(JsonInclude.Include.NON_NULL) CutStyle cutStyle,
            @JsonInclude(JsonInclude.Include.NON_NULL) CoordinateMetadata coordinateMetadata,
            @JsonInclude(JsonInclude.Include.NON_NULL) String annotationAlgorithm,
            @JsonInclude(JsonInclude.Include.NON_NULL) String annotationMethod,
            @JsonInclude(JsonInclude.Include.NON_NULL) String boardAnnotationAlgorithm,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<PixelPoint> referenceObjectCorners,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer confirmedPieceCount,
            @JsonInclude(JsonInclude.Include.NON_NULL) Integer nominalPieceCount) {
        public Annotations {
            board = board == null ? null : List.copyOf(board);
            loosePieceRegion = loosePieceRegion == null ? null : List.copyOf(loosePieceRegion);
            referenceCorners = referenceCorners == null ? null : List.copyOf(referenceCorners);
            referenceObjectCorners = referenceObjectCorners == null ? null : List.copyOf(referenceObjectCorners);
            pieceCandidates = pieceCandidates == null ? null : List.copyOf(pieceCandidates);
            if (confirmedPieceCount != null && confirmedPieceCount < 1) {
                throw new IllegalArgumentException("Confirmed puzzle piece count must be positive.");
            }
            if (nominalPieceCount != null && (nominalPieceCount < 1 || confirmedPieceCount != null)) {
                throw new IllegalArgumentException("Nominal puzzle piece count must be positive and not confirmed.");
            }
            if (coordinateMetadata != null) {
                CoordinateTransform photoToWorkspace = coordinateMetadata.photoToWorkspace();
                CoordinateTransform photoToBoard = coordinateMetadata.photoToBoard();
                CoordinateTransform boardToWorkspace = coordinateMetadata.boardToWorkspace();
                if (photoToWorkspace.sourceWidth() != imageWidth || photoToWorkspace.sourceHeight() != imageHeight
                        || photoToBoard.sourceWidth() != imageWidth || photoToBoard.sourceHeight() != imageHeight
                        || photoToBoard.targetWidth() != boardToWorkspace.sourceWidth()
                        || photoToBoard.targetHeight() != boardToWorkspace.sourceHeight()
                        || photoToWorkspace.targetWidth() != boardToWorkspace.targetWidth()
                        || photoToWorkspace.targetHeight() != boardToWorkspace.targetHeight()
                        || (boardTrace != null && (boardTrace.boardWidth() != photoToBoard.targetWidth()
                                || boardTrace.boardHeight() != photoToBoard.targetHeight()))
                        || (pieceCandidates != null && pieceCandidates.stream().anyMatch(candidate -> candidate == null
                                || candidate.canonicalToWorkspace() == null
                                || !"canonical-cutout".equals(
                                        candidate.canonicalToWorkspace().sourceSpace())
                                || !"rectified-workspace".equals(
                                        candidate.canonicalToWorkspace().targetSpace())
                                || candidate.canonicalToWorkspace().targetWidth() != photoToWorkspace.targetWidth()
                                || candidate.canonicalToWorkspace().targetHeight() != photoToWorkspace
                                        .targetHeight()))) {
                    throw new IllegalArgumentException("Annotation coordinate metadata dimensions do not match "
                            + "the saved photo, board, workspace, or cutouts.");
                }
            }
        }

        public Annotations withPieceCandidates(List<PieceCandidateAnnotation> candidates) {
            return new Annotations(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage,
                    referenceCorners, estimatedPieceSize, candidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    annotationAlgorithm, annotationMethod, boardAnnotationAlgorithm, referenceObjectCorners,
                    confirmedPieceCount, nominalPieceCount);
        }

        public Annotations withConfirmedPieceCount(Integer count) {
            return new Annotations(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage,
                    referenceCorners, estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    annotationAlgorithm, annotationMethod, boardAnnotationAlgorithm, referenceObjectCorners, count,
                    null);
        }

        public Annotations withNominalPieceCount(Integer count) {
            return new Annotations(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage,
                    referenceCorners, estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    annotationAlgorithm, annotationMethod, boardAnnotationAlgorithm, referenceObjectCorners, null,
                    count);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable,
                CutStyle cutStyle, CoordinateMetadata coordinateMetadata, String annotationAlgorithm,
                String annotationMethod, String boardAnnotationAlgorithm, List<PixelPoint> referenceObjectCorners,
                Integer confirmedPieceCount) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    annotationAlgorithm, annotationMethod, boardAnnotationAlgorithm, referenceObjectCorners,
                    confirmedPieceCount, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable,
                CutStyle cutStyle, CoordinateMetadata coordinateMetadata, String annotationAlgorithm,
                String annotationMethod, String boardAnnotationAlgorithm, List<PixelPoint> referenceObjectCorners) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    annotationAlgorithm, annotationMethod, boardAnnotationAlgorithm, referenceObjectCorners, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable,
                CutStyle cutStyle, CoordinateMetadata coordinateMetadata, String annotationAlgorithm,
                String annotationMethod, String boardAnnotationAlgorithm) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    annotationAlgorithm, annotationMethod, boardAnnotationAlgorithm, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable,
                CutStyle cutStyle, CoordinateMetadata coordinateMetadata) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, coordinateMetadata,
                    null, null, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable,
                CutStyle cutStyle) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, cutStyle, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, null, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, null, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, null, null, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace, null, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, 0, null, null, null);
        }
    }

    /**
     * Persisted pixel homographies used by annotation export and renderers. Old annotation JSON omits this field;
     * consumers reconstruct the explicit legacy fallback from its saved corners and artifact dimensions.
     */
    public record CoordinateMetadata(
            CoordinateTransform photoToWorkspace,
            CoordinateTransform photoToBoard,
            CoordinateTransform boardToWorkspace,
            double workspaceScale) {
        public CoordinateMetadata {
            Objects.requireNonNull(photoToWorkspace, "photoToWorkspace");
            Objects.requireNonNull(photoToBoard, "photoToBoard");
            Objects.requireNonNull(boardToWorkspace, "boardToWorkspace");
            if (!Double.isFinite(workspaceScale) || workspaceScale <= 0
                    || !"photo".equals(photoToWorkspace.sourceSpace())
                    || !"rectified-workspace".equals(photoToWorkspace.targetSpace())
                    || !"photo".equals(photoToBoard.sourceSpace())
                    || !"rectified-board".equals(photoToBoard.targetSpace())
                    || !"rectified-board".equals(boardToWorkspace.sourceSpace())
                    || !"rectified-workspace".equals(boardToWorkspace.targetSpace())
                    || photoToWorkspace.sourceWidth() != photoToBoard.sourceWidth()
                    || photoToWorkspace.sourceHeight() != photoToBoard.sourceHeight()
                    || photoToBoard.targetWidth() != boardToWorkspace.sourceWidth()
                    || photoToBoard.targetHeight() != boardToWorkspace.sourceHeight()
                    || photoToWorkspace.targetWidth() != boardToWorkspace.targetWidth()
                    || photoToWorkspace.targetHeight() != boardToWorkspace.targetHeight()) {
                throw new IllegalArgumentException("Coordinate metadata has invalid named spaces or workspace scale.");
            }
            boardToWorkspace.similarityScale();
        }

        /** Marks transforms reconstructed from pre-metadata annotation corners for legacy compatibility. */
        public static CoordinateMetadata legacyFallback(
                CoordinateTransform photoToWorkspace, CoordinateTransform photoToBoard,
                CoordinateTransform boardToWorkspace, double workspaceScale) {
            return new CoordinateMetadata(photoToWorkspace, photoToBoard, boardToWorkspace, workspaceScale);
        }

        public CoordinateTransform cutoutToBoard(PieceCandidateAnnotation candidate) {
            if (candidate == null || candidate.canonicalToWorkspace() == null) {
                throw new IllegalArgumentException("Candidate has no persisted canonical-cutout transform.");
            }
            return candidate.canonicalToWorkspace().then(boardToWorkspace.inverse());
        }

        /** Constant board pixels per canonical-cutout pixel; rejects projective or nonuniform mappings. */
        public double cutoutToBoardScale(PieceCandidateAnnotation candidate) {
            return cutoutToBoard(candidate).similarityScale();
        }

        /** Workspace pixels per board pixel; only valid when the persisted map is a uniform similarity. */
        public double boardToWorkspaceScale() {
            return boardToWorkspace.similarityScale();
        }

        /** Board pixels per workspace pixel. */
        public double workspaceToBoardScale() {
            return 1 / boardToWorkspaceScale();
        }
    }

    public record ReferenceAlignment(String boardFingerprint, String referenceFingerprint) {
    }

    public record BoardPieceTraceReport(
            int boardWidth,
            int boardHeight,
            EstimatedPieceSize estimatedPieceSize,
            String note,
            PuzzleProgress progress,
            List<BoardPieceTraceAnnotation> traces,
            List<BoardPieceTraceAnnotation> gaps,
            @JsonInclude(JsonInclude.Include.NON_NULL) GridProvenance gridProvenance) {
        public BoardPieceTraceReport {
            traces = traces == null ? null : List.copyOf(traces);
            gaps = gaps == null ? null : List.copyOf(gaps);
        }

        public BoardPieceTraceReport(int boardWidth, int boardHeight, EstimatedPieceSize estimatedPieceSize,
                String note, PuzzleProgress progress, List<BoardPieceTraceAnnotation> traces,
                List<BoardPieceTraceAnnotation> gaps) {
            this(boardWidth, boardHeight, estimatedPieceSize, note, progress, traces, gaps, null);
        }
    }

    public record PuzzleProgress(int columns, int rows, int totalPieces, int placedPieces) {
    }

    public record BoardPieceTraceAnnotation(
            String id,
            PixelBounds bounds,
            List<PixelPoint> polygon,
            double confidence) {
        public BoardPieceTraceAnnotation {
            polygon = polygon == null ? null : List.copyOf(polygon);
        }
    }

    public record EstimatedPieceSize(int width, int height) {
    }

    public record PieceCandidateAnnotation(
            String id,
            PixelBounds bounds,
            List<PixelPoint> polygon,
            PixelBounds rectifiedBounds,
            List<PixelPoint> rectifiedPolygon,
            double confidence,
            int contourPointCount,
            String imageFile,
            double canonicalRotationDegrees,
            @JsonInclude(JsonInclude.Include.NON_NULL) CoordinateTransform canonicalToWorkspace) {
        public PieceCandidateAnnotation(String id, PixelBounds bounds, List<PixelPoint> polygon,
                PixelBounds rectifiedBounds, List<PixelPoint> rectifiedPolygon, double confidence,
                int contourPointCount, String imageFile, double canonicalRotationDegrees) {
            this(id, bounds, polygon, rectifiedBounds, rectifiedPolygon, confidence, contourPointCount,
                    imageFile, canonicalRotationDegrees, null);
        }

        public PieceCandidateAnnotation {
            polygon = polygon == null ? null : List.copyOf(polygon);
            rectifiedPolygon = rectifiedPolygon == null ? null : List.copyOf(rectifiedPolygon);
        }
    }

    public record PixelPoint(int x, int y) {
    }

    public record PixelBounds(int x, int y, int width, int height) {
    }
}
