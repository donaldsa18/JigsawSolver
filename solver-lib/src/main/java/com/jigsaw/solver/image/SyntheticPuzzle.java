package com.jigsaw.solver.image;

import com.jigsaw.solver.image.internal.synthetic.SyntheticPuzzleGenerator;
import com.jigsaw.solver.image.internal.synthetic.SceneAnnotationEvaluation;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Reproducible synthetic puzzle generation and oracle-contour matching benchmarks. */
public final class SyntheticPuzzle {
    private static final int TILE = 64;

    private SyntheticPuzzle() {
    }

    public record Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
            boolean scene) {
        public Options {
            if (rows < 2 || columns < 2
                    || (long) rows * columns > Integer.MAX_VALUE
                    || (long) rows * TILE > Integer.MAX_VALUE
                    || (long) columns * TILE > Integer.MAX_VALUE) {
                throw new IllegalArgumentException("Synthetic puzzle dimensions are outside the supported integer range.");
            }
            if (completionPercentage != null && (completionPercentage < 0 || completionPercentage > 100)) {
                throw new IllegalArgumentException("Synthetic puzzle completion must be between 0 and 100 percent.");
            }
        }

        public Options(int rows, int columns, long seed, Path image) {
            this(rows, columns, seed, image, null, false);
        }

        public Options(int rows, int columns, long seed, Path image, Integer completionPercentage) {
            this(rows, columns, seed, image, completionPercentage, false);
        }

        public static Options forPieceCount(int count, long seed, Path image, Integer completionPercentage) {
            if (count < 1) {
                throw new IllegalArgumentException("Synthetic puzzle piece count must be positive.");
            }
            int rows = Math.max(2, (int) Math.sqrt(count));
            int columns = Math.max(2, (int) (((long) count + rows - 1) / rows));
            return new Options(rows, columns, seed, image, completionPercentage);
        }
    }

    public record Pixel(int x, int y) {
    }

    public record Placement(String slotId, String pieceId, int rotationDegrees,
            int workspaceX, int workspaceY, List<Pixel> slotContour) {
        public Placement {
            slotContour = List.copyOf(slotContour);
        }
    }

    public record Dataset(int formatVersion, long seed, int rows, int columns,
            String mode, List<Placement> placements, Integer completionPercentage) {
        public Dataset {
            placements = List.copyOf(placements);
        }

        public Dataset(int formatVersion, long seed, int rows, int columns,
                String mode, List<Placement> placements) {
            this(formatVersion, seed, rows, columns, mode, placements, null);
        }
    }

    /** Rotation error is measured only for correctly top-ranked pieces, before placement refinement. */
    public record Result(JigsawImageService.SolveAlgorithm algorithm, int slots, int top1, int top3,
            int correctAssigned, int assigned, Double meanTop1RotationErrorDegrees,
            boolean artworkAvailable, long matchingNanos) {
    }

    public record SceneEvaluation(int expectedPieces, int detectedPieces, int matchedPieces,
            Double precision, Double recall, Double meanMatchedIntersectionOverUnion,
            double meanBoardCornerErrorPixels) {
    }

    /** Provenance for an externally sourced artwork copied into a generated run. */
    public record ArtworkSource(String provider, int objectId, String title, String artist,
            String creditLine, String objectUrl, String imageUrl) {
    }

    /** Creates a puzzle or publishes another run in an existing synthetic puzzle directory. */
    public static Dataset generate(Path output, Options options) throws IOException {
        return SyntheticPuzzleGenerator.generate(output, options);
    }

    /** Copies the supplied source image and its provenance into the published run. */
    public static Dataset generate(Path output, Options options, ArtworkSource source) throws IOException {
        return SyntheticPuzzleGenerator.generate(output, options, source);
    }

    public static Result evaluate(Path directory, JigsawImageService.SolveAlgorithm algorithm) throws IOException {
        return SyntheticPuzzleGenerator.evaluate(directory, algorithm);
    }

    /** Evaluates photo-space loose-piece polygons against a generated scene at 0.5 IoU. */
    public static SceneEvaluation evaluateScene(Path groundTruth, Path annotations) throws IOException {
        return SceneAnnotationEvaluation.evaluate(groundTruth, annotations);
    }

    /** Runs annotation using the scene's known regions rather than interactive selection. */
    public static JigsawImageService.AnnotationResult annotateScene(Path groundTruth, Path output)
            throws IOException {
        return SceneAnnotationEvaluation.annotate(groundTruth, output);
    }
}
