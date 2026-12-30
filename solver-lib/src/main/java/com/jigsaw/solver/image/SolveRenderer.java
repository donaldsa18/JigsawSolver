package com.jigsaw.solver.image;

import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinatePoint;
import com.jigsaw.solver.image.internal.model.AnnotationData.CoordinateTransform;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Optional adapter for publishing a visual representation of a solve. */
public interface SolveRenderer {
    void render(Request request) throws IOException;

    /** A point in the coordinate space identified by its containing geometry. */
    record Point(double x, double y) {
    }

    record Bounds(int x, int y, int width, int height) {
    }

    /** Piece contours are in rectified-workspace and original-photo pixels, respectively. */
    record PieceGeometry(String pieceId, Bounds workspaceBounds, List<Point> workspaceContour,
            List<Point> photoContour, Optional<Path> canonicalImage, double canonicalRotationDegrees,
            CoordinateTransform canonicalToWorkspace) {
        public PieceGeometry {
            workspaceContour = List.copyOf(workspaceContour);
            photoContour = List.copyOf(photoContour);
            Objects.requireNonNull(canonicalImage, "canonicalImage");
        }

        public PieceGeometry(String pieceId, Bounds workspaceBounds, List<Point> workspaceContour,
                List<Point> photoContour, Optional<Path> canonicalImage, double canonicalRotationDegrees) {
            this(pieceId, workspaceBounds, workspaceContour, photoContour, canonicalImage,
                    canonicalRotationDegrees, null);
        }
    }

    /** Slot bounds and contour use rectified-board pixels. */
    record SlotGeometry(String slotId, Bounds bounds, List<Point> contour, double confidence) {
        public SlotGeometry {
            contour = List.copyOf(contour);
        }
    }

    /** Maps rectified-board pixels to workspace pixels; transform-backed scales must be similarities. */
    record BoardToWorkspace(double x, double y, double scale, CoordinateTransform transform) {
        public BoardToWorkspace {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(scale) || scale <= 0) {
                throw new IllegalArgumentException("Board-to-workspace mapping requires finite coordinates and scale.");
            }
            if (transform != null) {
                if (!"rectified-board".equals(transform.sourceSpace())
                        || !"rectified-workspace".equals(transform.targetSpace())) {
                    throw new IllegalArgumentException("Board mapping must use rectified board/workspace spaces.");
                }
                transform.similarityScale();
            }
        }

        public BoardToWorkspace(double x, double y, double scale) {
            this(x, y, scale, null);
        }

        public CoordinatePoint map(double boardX, double boardY) {
            return transform == null
                    ? new CoordinatePoint(x + boardX * scale, y + boardY * scale)
                    : transform.map(boardX, boardY);
        }

        public double scaleAt(double boardX, double boardY) {
            return transform == null ? scale : transform.similarityScale();
        }
    }

    record BoardGeometry(Path image, int width, int height, Optional<JigsawImageService.PieceSize> pieceSize,
            Optional<BoardToWorkspace> toWorkspace, List<SlotGeometry> slots) {
        public BoardGeometry {
            Objects.requireNonNull(pieceSize, "pieceSize");
            Objects.requireNonNull(toWorkspace, "toWorkspace");
            slots = List.copyOf(slots);
        }
    }

    /** Synthetic cutouts retain their generated board scale and are centered on their workspace bounds. */
    record Geometry(Path artifactDirectory, Optional<JigsawImageService.PieceSize> workspacePieceSize,
            List<PieceGeometry> pieces, Optional<BoardGeometry> board, boolean synthetic) {
        public Geometry {
            Objects.requireNonNull(workspacePieceSize, "workspacePieceSize");
            pieces = List.copyOf(pieces);
            Objects.requireNonNull(board, "board");
        }

        public Geometry(Path artifactDirectory, Optional<JigsawImageService.PieceSize> workspacePieceSize,
                List<PieceGeometry> pieces, Optional<BoardGeometry> board) {
            this(artifactDirectory, workspacePieceSize, pieces, board, false);
        }
    }

    /** Renderers receive the typed result, input artifact paths, format and requested output path. */
    final class Request {
        private final Path output;
        private final JigsawImageService.SolveData result;
        private final JigsawImageService.SolveAlgorithm algorithm;
        private final boolean gif;
        private final Geometry geometry;
        private final Consumer<String> progress;

        public Request(Path output, JigsawImageService.SolveData result, JigsawImageService.SolveAlgorithm algorithm,
                boolean gif, Geometry geometry, Consumer<String> progress) {
            this.output = Objects.requireNonNull(output, "output");
            this.result = Objects.requireNonNull(result, "result");
            this.algorithm = Objects.requireNonNull(algorithm, "algorithm");
            this.gif = gif;
            this.geometry = Objects.requireNonNull(geometry, "geometry");
            this.progress = Objects.requireNonNull(progress, "progress");
        }

        public Path output() {
            return output;
        }

        public JigsawImageService.SolveData result() {
            return result;
        }

        public JigsawImageService.SolveAlgorithm algorithm() {
            return algorithm;
        }

        public boolean gif() {
            return gif;
        }

        public Geometry geometry() {
            return geometry;
        }

        /** Receives renderer progress and warnings through the solve's progress callback. */
        public Consumer<String> progress() {
            return progress;
        }
    }
}
