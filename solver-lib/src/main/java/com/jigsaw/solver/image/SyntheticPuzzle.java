package com.jigsaw.solver.image;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.jigsaw.solver.image.internal.synthetic.SyntheticPuzzleGenerator;
import com.jigsaw.solver.image.internal.synthetic.SceneAnnotationEvaluation;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/** Reproducible synthetic puzzle generation and oracle-contour matching benchmarks. */
public final class SyntheticPuzzle {
    private static final int TILE = 64;

    private SyntheticPuzzle() {
    }

    public enum CutStyle {
        RANDOM("random"), CLASSIC("classic"), JITTERED_GRID("jittered-grid"),
        ROUNDED("rounded");

        private final String cliName;

        CutStyle(String cliName) {
            this.cliName = cliName;
        }

        @JsonValue
        public String cliName() {
            return cliName;
        }

        @JsonCreator
        public static CutStyle fromCliName(String name) {
            for (CutStyle style : values()) {
                if (style.cliName.equals(name)) {
                    return style;
                }
            }
            throw new IllegalArgumentException("Unknown cut style: " + name
                    + " (choose random, classic, jittered-grid, or rounded)");
        }

        public CutStyle resolve(long seed) {
            if (this != RANDOM) {
                return this;
            }
            return switch (new Random(seed).nextInt(3)) {
                case 0 -> CLASSIC;
                case 1 -> JITTERED_GRID;
                default -> ROUNDED;
            };
        }

    }

    public record Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
            boolean scene, CutStyle cutStyle) {
        public Options {
            Objects.requireNonNull(cutStyle, "cutStyle");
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

        public Options(int rows, int columns, long seed, Path image, Integer completionPercentage, boolean scene) {
            this(rows, columns, seed, image, completionPercentage, scene, CutStyle.RANDOM);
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
            String mode, List<Placement> placements, Integer completionPercentage, CutStyle cutStyle) {
        public Dataset {
            placements = List.copyOf(placements);
            // Saved datasets predating cut selection used circular tabs.
            cutStyle = cutStyle == null ? CutStyle.ROUNDED : cutStyle;
            if (cutStyle == CutStyle.RANDOM) {
                throw new IllegalArgumentException("Ground truth must record the resolved cut style.");
            }
        }

        public Dataset(int formatVersion, long seed, int rows, int columns,
                String mode, List<Placement> placements, Integer completionPercentage) {
            this(formatVersion, seed, rows, columns, mode, placements, completionPercentage, CutStyle.ROUNDED);
        }

        public Dataset(int formatVersion, long seed, int rows, int columns,
                String mode, List<Placement> placements) {
            this(formatVersion, seed, rows, columns, mode, placements, null);
        }
    }

    /** Ground truth and dimensions for the current generated annotation run. */
    public record Generated(Dataset dataset, String annotationArtifacts, int boardWidth, int boardHeight) {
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

    /** Reads and validates the ground truth belonging to the current generated annotation run. */
    public static Generated readGenerated(Path directory) throws IOException {
        return SyntheticPuzzleGenerator.readGenerated(directory);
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
