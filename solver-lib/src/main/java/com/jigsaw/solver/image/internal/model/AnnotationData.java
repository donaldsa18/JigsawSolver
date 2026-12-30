package com.jigsaw.solver.image.internal.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.jigsaw.solver.image.PuzzleReadiness.GridProvenance;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;

import java.util.List;

/** Saved annotation data shared by image processing, solvers and run storage. */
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
            @JsonInclude(JsonInclude.Include.NON_NULL) CutStyle cutStyle) {
        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable, Boolean referenceAvailable) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, referenceAvailable, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment, Boolean artworkAvailable) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, artworkAvailable, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace,
                ReferenceAlignment referenceAlignment) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace,
                    referenceAlignment, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates,
                int formatVersion, String artifactDirectory, BoardPieceTraceReport boardTrace) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, formatVersion, artifactDirectory, boardTrace, null);
        }

        public Annotations(String photo, int imageWidth, int imageHeight, List<PixelPoint> board,
                List<PixelPoint> loosePieceRegion, PixelBounds referenceImage, List<PixelPoint> referenceCorners,
                EstimatedPieceSize estimatedPieceSize, List<PieceCandidateAnnotation> pieceCandidates) {
            this(photo, imageWidth, imageHeight, board, loosePieceRegion, referenceImage, referenceCorners,
                    estimatedPieceSize, pieceCandidates, 0, null, null);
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
            double canonicalRotationDegrees) {
    }

    public record PixelPoint(int x, int y) {
    }

    public record PixelBounds(int x, int y, int width, int height) {
    }
}
