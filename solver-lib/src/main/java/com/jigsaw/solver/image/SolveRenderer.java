package com.jigsaw.solver.image;

import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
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
            List<Point> photoContour, Optional<Path> canonicalImage, double canonicalRotationDegrees) {
        public PieceGeometry {
            workspaceContour = List.copyOf(workspaceContour);
            photoContour = List.copyOf(photoContour);
            Objects.requireNonNull(canonicalImage, "canonicalImage");
        }
    }

    /** Slot bounds and contour use rectified-board pixels. */
    record SlotGeometry(String slotId, Bounds bounds, List<Point> contour, double confidence) {
        public SlotGeometry {
            contour = List.copyOf(contour);
        }
    }

    /** Maps rectified-board pixels to workspace pixels: (x + boardX * scale, y + boardY * scale). */
    record BoardToWorkspace(double x, double y, double scale) {
    }

    record BoardGeometry(Path image, int width, int height, Optional<JigsawImageService.PieceSize> pieceSize,
            Optional<BoardToWorkspace> toWorkspace, List<SlotGeometry> slots) {
        public BoardGeometry {
            Objects.requireNonNull(pieceSize, "pieceSize");
            Objects.requireNonNull(toWorkspace, "toWorkspace");
            slots = List.copyOf(slots);
        }
    }

    record Geometry(Path artifactDirectory, Optional<JigsawImageService.PieceSize> workspacePieceSize,
            List<PieceGeometry> pieces, Optional<BoardGeometry> board) {
        public Geometry {
            Objects.requireNonNull(workspacePieceSize, "workspacePieceSize");
            pieces = List.copyOf(pieces);
            Objects.requireNonNull(board, "board");
        }
    }

    /** Renderers receive the typed result, input artifact paths, format and requested output path. */
    final class Request {
        private final Path output;
        private final JigsawImageService.SolveData result;
        private final JigsawImageService.SolveAlgorithm algorithm;
        private final boolean gif;
        private final Geometry geometry;
        final Mat workspace;
        final DatasetAnnotationTool.Annotations annotations;
        final List<PieceCandidate> pieces;
        final Map<String, Mat> canonicalPieces;
        final List<BoardSlotMatcher.BoardSlotMatch> matches;
        final Path artifactDirectory;
        final Consumer<String> progress;

        Request(Path output, JigsawImageService.SolveData result, JigsawImageService.SolveAlgorithm algorithm,
                boolean gif, Geometry geometry, Mat workspace,
                DatasetAnnotationTool.Annotations annotations, List<PieceCandidate> pieces,
                Map<String, Mat> canonicalPieces, List<BoardSlotMatcher.BoardSlotMatch> matches,
                Path artifactDirectory, Consumer<String> progress) {
            this.output = output;
            this.result = result;
            this.algorithm = Objects.requireNonNull(algorithm, "algorithm");
            this.gif = gif;
            this.geometry = geometry;
            this.workspace = workspace;
            this.annotations = annotations;
            this.pieces = pieces;
            this.canonicalPieces = canonicalPieces;
            this.matches = matches;
            this.artifactDirectory = artifactDirectory;
            this.progress = progress;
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
    }
}
