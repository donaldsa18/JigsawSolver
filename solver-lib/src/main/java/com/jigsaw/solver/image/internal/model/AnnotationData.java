package com.jigsaw.solver.image.internal.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.jigsaw.solver.image.PuzzleReadiness.GridProvenance;
import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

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
            @JsonInclude(JsonInclude.Include.NON_NULL) CutStyle cutStyle,
            @JsonInclude(JsonInclude.Include.NON_NULL) CoordinateMetadata coordinateMetadata) {
        public Annotations {
            board = board == null ? null : List.copyOf(board);
            loosePieceRegion = loosePieceRegion == null ? null : List.copyOf(loosePieceRegion);
            referenceCorners = referenceCorners == null ? null : List.copyOf(referenceCorners);
            pieceCandidates = pieceCandidates == null ? null : List.copyOf(pieceCandidates);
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
                        || boardTrace != null && (boardTrace.boardWidth() != photoToBoard.targetWidth()
                                || boardTrace.boardHeight() != photoToBoard.targetHeight())
                        || pieceCandidates != null && pieceCandidates.stream().anyMatch(candidate ->
                                candidate == null || candidate.canonicalToWorkspace() == null
                                        || !"canonical-cutout".equals(
                                                candidate.canonicalToWorkspace().sourceSpace())
                                        || !"rectified-workspace".equals(
                                                candidate.canonicalToWorkspace().targetSpace())
                                        || candidate.canonicalToWorkspace().targetWidth()
                                                != photoToWorkspace.targetWidth()
                                        || candidate.canonicalToWorkspace().targetHeight()
                                                != photoToWorkspace.targetHeight())) {
                    throw new IllegalArgumentException("Annotation coordinate metadata dimensions do not match "
                            + "the saved photo, board, workspace, or cutouts.");
                }
            }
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
     * An immutable projective mapping between named pixel coordinate spaces. Matrix values are row-major
     * homogeneous coordinates, so a point is transformed by dividing the first two rows by the third.
     */
    public record CoordinateTransform(
            String sourceSpace,
            String targetSpace,
            String units,
            int sourceWidth,
            int sourceHeight,
            int targetWidth,
            int targetHeight,
            List<Double> matrix) {
        public CoordinateTransform {
            if (sourceSpace == null || sourceSpace.isBlank() || targetSpace == null || targetSpace.isBlank()
                    || units == null || units.isBlank()
                    || sourceWidth <= 0 || sourceHeight <= 0 || targetWidth <= 0 || targetHeight <= 0
                    || matrix == null || matrix.size() != 9
                    || matrix.stream().anyMatch(value -> value == null || !Double.isFinite(value))
                    || Math.abs(determinant(matrix)) < 1e-12) {
                throw new IllegalArgumentException("Coordinate transform requires named spaces, dimensions, "
                        + "and a finite invertible 3x3 matrix.");
            }
            matrix = List.copyOf(matrix);
        }

        public CoordinatePoint map(double x, double y) {
            double denominator = matrix.get(6) * x + matrix.get(7) * y + matrix.get(8);
            if (!Double.isFinite(x) || !Double.isFinite(y) || Math.abs(denominator) < 1e-12) {
                throw new IllegalArgumentException("Point cannot be projected by this coordinate transform.");
            }
            double targetX = (matrix.get(0) * x + matrix.get(1) * y + matrix.get(2)) / denominator;
            double targetY = (matrix.get(3) * x + matrix.get(4) * y + matrix.get(5)) / denominator;
            if (!Double.isFinite(targetX) || !Double.isFinite(targetY)) {
                throw new IllegalArgumentException("Point projects to non-finite coordinates.");
            }
            return new CoordinatePoint(targetX, targetY);
        }

        /** Local geometric-mean scale in target pixels per source pixel. */
        public double scaleAt(double x, double y) {
            CoordinatePoint mapped = map(x, y);
            double denominator = matrix.get(6) * x + matrix.get(7) * y + matrix.get(8);
            double dxNumerator = matrix.get(0) * denominator
                    - (matrix.get(0) * x + matrix.get(1) * y + matrix.get(2)) * matrix.get(6);
            double dyNumerator = matrix.get(1) * denominator
                    - (matrix.get(0) * x + matrix.get(1) * y + matrix.get(2)) * matrix.get(7);
            double dxOtherNumerator = matrix.get(3) * denominator
                    - (matrix.get(3) * x + matrix.get(4) * y + matrix.get(5)) * matrix.get(6);
            double dyOtherNumerator = matrix.get(4) * denominator
                    - (matrix.get(3) * x + matrix.get(4) * y + matrix.get(5)) * matrix.get(7);
            double determinant = (dxNumerator * dyOtherNumerator - dyNumerator * dxOtherNumerator)
                    / Math.pow(denominator, 4);
            double scale = Math.sqrt(Math.abs(determinant));
            if (!Double.isFinite(mapped.x()) || !Double.isFinite(scale) || scale <= 0) {
                throw new IllegalArgumentException("Coordinate transform has no finite local scale.");
            }
            return scale;
        }

        /** Constant scale for an affine similarity; rejects projective, anisotropic, or sheared mappings. */
        public double similarityScale() {
            double denominator = matrix.get(8);
            if (Math.abs(denominator) < 1e-12
                    || Math.abs(matrix.get(6) / denominator) > 1e-10
                    || Math.abs(matrix.get(7) / denominator) > 1e-10) {
                throw new IllegalArgumentException("Coordinate mapping is projective, not a uniform scale.");
            }
            double a = matrix.get(0) / denominator;
            double b = matrix.get(1) / denominator;
            double d = matrix.get(3) / denominator;
            double e = matrix.get(4) / denominator;
            double xScaleSquared = a * a + d * d;
            double yScaleSquared = b * b + e * e;
            double dot = a * b + d * e;
            double tolerance = 1e-9 * Math.max(xScaleSquared, yScaleSquared);
            if (Math.abs(xScaleSquared - yScaleSquared) > tolerance || Math.abs(dot) > tolerance) {
                throw new IllegalArgumentException(
                        "Coordinate mapping is anisotropic or sheared, not a uniform scale.");
            }
            double scale = Math.sqrt((xScaleSquared + yScaleSquared) / 2);
            if (!Double.isFinite(scale) || scale <= 0) {
                throw new IllegalArgumentException("Coordinate scale must be finite and positive.");
            }
            return scale;
        }

        public CoordinateTransform inverse() {
            double[] inverse = invert(matrix);
            return new CoordinateTransform(targetSpace, sourceSpace, units,
                    targetWidth, targetHeight, sourceWidth, sourceHeight, boxed(inverse));
        }

        /** Compose this mapping followed by {@code next}. */
        public CoordinateTransform then(CoordinateTransform next) {
            Objects.requireNonNull(next, "next");
            if (!targetSpace.equals(next.sourceSpace) || !units.equals(next.units)
                    || targetWidth != next.sourceWidth || targetHeight != next.sourceHeight) {
                throw new IllegalArgumentException("Coordinate transforms do not share a compatible space.");
            }
            return new CoordinateTransform(sourceSpace, next.targetSpace, units,
                    sourceWidth, sourceHeight, next.targetWidth, next.targetHeight,
                    boxed(multiply(next.matrix, matrix)));
        }

        public CoordinateTransform withSpaces(String source, String target) {
            return new CoordinateTransform(source, target, units, sourceWidth, sourceHeight,
                    targetWidth, targetHeight, matrix);
        }

        public static CoordinateTransform affine(
                String sourceSpace, String targetSpace, int sourceWidth, int sourceHeight,
                int targetWidth, int targetHeight, double a, double b, double c,
                double d, double e, double f) {
            return new CoordinateTransform(sourceSpace, targetSpace, "pixel", sourceWidth, sourceHeight,
                    targetWidth, targetHeight, List.of(a, b, c, d, e, f, 0.0, 0.0, 1.0));
        }

        private static double determinant(List<Double> m) {
            return m.get(0) * (m.get(4) * m.get(8) - m.get(5) * m.get(7))
                    - m.get(1) * (m.get(3) * m.get(8) - m.get(5) * m.get(6))
                    + m.get(2) * (m.get(3) * m.get(7) - m.get(4) * m.get(6));
        }

        private static double[] invert(List<Double> matrix) {
            double determinant = determinant(matrix);
            double[] result = new double[9];
            result[0] = (matrix.get(4) * matrix.get(8) - matrix.get(5) * matrix.get(7)) / determinant;
            result[1] = (matrix.get(2) * matrix.get(7) - matrix.get(1) * matrix.get(8)) / determinant;
            result[2] = (matrix.get(1) * matrix.get(5) - matrix.get(2) * matrix.get(4)) / determinant;
            result[3] = (matrix.get(5) * matrix.get(6) - matrix.get(3) * matrix.get(8)) / determinant;
            result[4] = (matrix.get(0) * matrix.get(8) - matrix.get(2) * matrix.get(6)) / determinant;
            result[5] = (matrix.get(2) * matrix.get(3) - matrix.get(0) * matrix.get(5)) / determinant;
            result[6] = (matrix.get(3) * matrix.get(7) - matrix.get(4) * matrix.get(6)) / determinant;
            result[7] = (matrix.get(1) * matrix.get(6) - matrix.get(0) * matrix.get(7)) / determinant;
            result[8] = (matrix.get(0) * matrix.get(4) - matrix.get(1) * matrix.get(3)) / determinant;
            return result;
        }

        private static double[] multiply(List<Double> left, List<Double> right) {
            double[] result = new double[9];
            for (int row = 0; row < 3; row++) {
                for (int column = 0; column < 3; column++) {
                    for (int index = 0; index < 3; index++) {
                        result[row * 3 + column] += left.get(row * 3 + index) * right.get(index * 3 + column);
                    }
                }
            }
            return result;
        }

        private static List<Double> boxed(double[] values) {
            List<Double> result = new ArrayList<>(values.length);
            for (double value : values) {
                result.add(value);
            }
            return result;
        }
    }

    public record CoordinatePoint(double x, double y) {
        public CoordinatePoint {
            if (!Double.isFinite(x) || !Double.isFinite(y)) {
                throw new IllegalArgumentException("Coordinate points must be finite.");
            }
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
