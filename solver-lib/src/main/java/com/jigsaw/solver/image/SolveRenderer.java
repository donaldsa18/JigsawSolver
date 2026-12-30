package com.jigsaw.solver.image;

import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Optional adapter for publishing a visual representation of a solve. */
public interface SolveRenderer {
    void render(Request request) throws IOException;

    /** Renderers receive the typed result, input artifact paths, format and requested output path. */
    final class Request {
        private final Path output;
        private final JigsawImageService.SolveData result;
        private final boolean gif;
        final Mat workspace;
        final DatasetAnnotationTool.Annotations annotations;
        final List<PieceCandidate> pieces;
        final Map<String, Mat> canonicalPieces;
        final List<BoardSlotMatcher.BoardSlotMatch> matches;
        final Path artifactDirectory;
        final Consumer<String> progress;

        Request(Path output, JigsawImageService.SolveData result, boolean gif, Mat workspace,
                DatasetAnnotationTool.Annotations annotations, List<PieceCandidate> pieces,
                Map<String, Mat> canonicalPieces, List<BoardSlotMatcher.BoardSlotMatch> matches,
                Path artifactDirectory, Consumer<String> progress) {
            this.output = output;
            this.result = result;
            this.gif = gif;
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

        public boolean gif() {
            return gif;
        }
    }
}
