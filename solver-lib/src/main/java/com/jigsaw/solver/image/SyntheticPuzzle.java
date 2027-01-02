package com.jigsaw.solver.image;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

import javax.imageio.ImageIO;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import com.jigsaw.solver.image.internal.synthetic.SceneAnnotationEvaluation;
import com.jigsaw.solver.image.internal.synthetic.ScenePipelineEvaluation;
import com.jigsaw.solver.image.internal.synthetic.SyntheticPuzzleGenerator;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Reproducible synthetic puzzle generation and scene evaluation. */
public final class SyntheticPuzzle {
    private static final int TILE = 64;

    private SyntheticPuzzle() {
    }

    public enum CutStyle {
        RANDOM("random"), CLASSIC("classic"), JITTERED_GRID("jittered-grid"), ROUNDED("rounded");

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

        @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE", justification = "A single seeded draw intentionally provides reproducible style selection.")
        public CutStyle resolve(long seed) {
            if (this != RANDOM) {
                return this;
            }
            Random random = new Random(seed);
            return switch (random.nextInt(3)) {
                case 0 -> CLASSIC;
                case 1 -> JITTERED_GRID;
                default -> ROUNDED;
            };
        }

    }

    public enum SceneArrangement {
        SPACED("spaced"), TOUCHING("touching"), CLUSTERED("clustered");

        private final String cliName;

        SceneArrangement(String cliName) {
            this.cliName = cliName;
        }

        @JsonValue
        public String cliName() {
            return cliName;
        }

        @JsonCreator
        public static SceneArrangement fromCliName(String name) {
            for (SceneArrangement arrangement : values()) {
                if (arrangement.cliName.equals(name)) {
                    return arrangement;
                }
            }
            throw new IllegalArgumentException("Unknown scene arrangement: " + name
                    + " (choose spaced, touching, or clustered)");
        }
    }

    /** How a scene shows the reference picture. */
    public enum ReferenceStyle {
        RANDOM("random"), BOX("box"), POSTER("poster");

        private final String cliName;

        ReferenceStyle(String cliName) {
            this.cliName = cliName;
        }

        @JsonValue
        public String cliName() {
            return cliName;
        }

        @JsonCreator
        public static ReferenceStyle fromCliName(String name) {
            for (ReferenceStyle style : values()) {
                if (style.cliName.equals(name)) {
                    return style;
                }
            }
            throw new IllegalArgumentException("Unknown reference style: " + name
                    + " (choose random, box, or poster)");
        }
    }

    /**
     * Puzzle brands whose packaging scenes imitate, with the closest available cut: varied grid cuts are
     * {@code classic}, uniform ribbon cuts {@code rounded} and random cuts {@code jittered-grid}.
     */
    public enum Manufacturer {
        RANDOM("random", "Random", CutStyle.RANDOM), RAVENSBURGER("ravensburger", "Ravensburger",
                CutStyle.CLASSIC), CLEMENTONI("clementoni", "Clementoni", CutStyle.CLASSIC), EDUCA("educa", "Educa",
                        CutStyle.CLASSIC), TREFL("trefl", "Trefl", CutStyle.CLASSIC), SCHMIDT("schmidt", "Schmidt",
                                CutStyle.CLASSIC), HEYE("heye", "HEYE", CutStyle.CLASSIC), EUROGRAPHICS("eurographics",
                                        "Eurographics", CutStyle.CLASSIC), CASTORLAND("castorland", "Castorland",
                                                CutStyle.CLASSIC), JUMBO("jumbo", "Jumbo",
                                                        CutStyle.CLASSIC), BUFFALO_GAMES("buffalo-games",
                                                                "Buffalo Games", CutStyle.ROUNDED), CEACO("ceaco",
                                                                        "Ceaco", CutStyle.ROUNDED), MASTERPIECES(
                                                                                "masterpieces", "MasterPieces",
                                                                                CutStyle.ROUNDED), GALISON("galison",
                                                                                        "Galison",
                                                                                        CutStyle.ROUNDED), POMEGRANATE(
                                                                                                "pomegranate",
                                                                                                "Pomegranate",
                                                                                                CutStyle.ROUNDED), EEBOO(
                                                                                                        "eeboo",
                                                                                                        "eeBoo",
                                                                                                        CutStyle.ROUNDED), COBBLE_HILL(
                                                                                                                "cobble-hill",
                                                                                                                "Cobble Hill",
                                                                                                                CutStyle.JITTERED_GRID), SPRINGBOK(
                                                                                                                        "springbok",
                                                                                                                        "Springbok",
                                                                                                                        CutStyle.JITTERED_GRID), WHITE_MOUNTAIN(
                                                                                                                                "white-mountain",
                                                                                                                                "White Mountain",
                                                                                                                                CutStyle.CLASSIC), NEW_YORK_PUZZLE_COMPANY(
                                                                                                                                        "new-york-puzzle-company",
                                                                                                                                        "New York Puzzle Company",
                                                                                                                                        CutStyle.JITTERED_GRID);

        private final String cliName;
        private final String displayName;
        private final CutStyle cutStyle;

        Manufacturer(String cliName, String displayName, CutStyle cutStyle) {
            this.cliName = cliName;
            this.displayName = displayName;
            this.cutStyle = cutStyle;
        }

        @JsonValue
        public String cliName() {
            return cliName;
        }

        public String displayName() {
            return displayName;
        }

        public CutStyle cutStyle() {
            return cutStyle;
        }

        @JsonCreator
        public static Manufacturer fromCliName(String name) {
            for (Manufacturer manufacturer : values()) {
                if (manufacturer.cliName.equals(name)) {
                    return manufacturer;
                }
            }
            throw new IllegalArgumentException("Unknown manufacturer: " + name + " (choose "
                    + String.join(", ", java.util.Arrays.stream(values()).map(Manufacturer::cliName).toList()) + ")");
        }
    }

    public record Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
            boolean scene, CutStyle cutStyle, double sceneMegapixels, SceneArrangement sceneArrangement,
            boolean boardPieces, ReferenceStyle referenceStyle, Manufacturer manufacturer) {
        public static final double DEFAULT_SCENE_MEGAPIXELS = 12;

        public Options {
            Objects.requireNonNull(cutStyle, "cutStyle");
            Objects.requireNonNull(sceneArrangement, "sceneArrangement");
            Objects.requireNonNull(referenceStyle, "referenceStyle");
            Objects.requireNonNull(manufacturer, "manufacturer");
            if (!scene && sceneArrangement != SceneArrangement.SPACED) {
                throw new IllegalArgumentException(sceneArrangement.cliName() + " arrangement requires a scene.");
            }
            if (!scene && boardPieces) {
                throw new IllegalArgumentException("Pieces on the board require a scene.");
            }
            if (!scene && (referenceStyle != ReferenceStyle.RANDOM || manufacturer != Manufacturer.RANDOM)) {
                throw new IllegalArgumentException("A reference style or manufacturer requires a scene.");
            }
            if (rows < 2 || columns < 2
                    || (long) rows * columns > Integer.MAX_VALUE
                    || (long) rows * TILE > Integer.MAX_VALUE
                    || (long) columns * TILE > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(
                        "Synthetic puzzle dimensions are outside the supported integer range.");
            }
            if (completionPercentage != null && (completionPercentage < 0 || completionPercentage > 100)) {
                throw new IllegalArgumentException("Synthetic puzzle completion must be between 0 and 100 percent.");
            }
            if (!Double.isFinite(sceneMegapixels) || sceneMegapixels < 0.1 || sceneMegapixels > 48) {
                throw new IllegalArgumentException("Scene resolution must be between 0.1 and 48 megapixels.");
            }
        }

        public Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
                boolean scene, CutStyle cutStyle, double sceneMegapixels, SceneArrangement sceneArrangement) {
            this(rows, columns, seed, image, completionPercentage, scene, cutStyle, sceneMegapixels,
                    sceneArrangement, false);
        }

        public Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
                boolean scene, CutStyle cutStyle, double sceneMegapixels, SceneArrangement sceneArrangement,
                boolean boardPieces) {
            this(rows, columns, seed, image, completionPercentage, scene, cutStyle, sceneMegapixels,
                    sceneArrangement, boardPieces, ReferenceStyle.RANDOM, Manufacturer.RANDOM);
        }

        /** The seeded manufacturer, unless one was chosen. */
        public Manufacturer resolvedManufacturer() {
            if (manufacturer != Manufacturer.RANDOM) {
                return manufacturer;
            }
            Manufacturer[] choices = Manufacturer.values();
            return choices[1 + (int) Math.floorMod(mix(seed ^ 0x4d414b4552L), (long) choices.length - 1)];
        }

        /** Box or poster, chosen by the seed unless requested. */
        public ReferenceStyle resolvedReference() {
            if (referenceStyle != ReferenceStyle.RANDOM) {
                return referenceStyle;
            }
            return Math.floorMod(mix(seed ^ 0x504f53544552L), 2L) == 0 ? ReferenceStyle.BOX : ReferenceStyle.POSTER;
        }

        /** In a scene, a random cut follows the manufacturer. */
        public CutStyle resolvedCutStyle() {
            if (scene && cutStyle == CutStyle.RANDOM) {
                return resolvedManufacturer().cutStyle();
            }
            return cutStyle.resolve(seed);
        }

        // SplitMix64 finalizer: java.util.Random correlates badly across small, adjacent seeds.
        private static long mix(long value) {
            long mixed = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
            mixed = (mixed ^ (mixed >>> 27)) * 0x94d049bb133111ebL;
            return mixed ^ (mixed >>> 31);
        }

        public Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
                boolean scene, CutStyle cutStyle, double sceneMegapixels) {
            this(rows, columns, seed, image, completionPercentage, scene, cutStyle, sceneMegapixels,
                    SceneArrangement.SPACED);
        }

        public Options(int rows, int columns, long seed, Path image, Integer completionPercentage,
                boolean scene, CutStyle cutStyle) {
            this(rows, columns, seed, image, completionPercentage, scene, cutStyle, DEFAULT_SCENE_MEGAPIXELS);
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
            double aspect = aspectRatio(image);
            if (aspect > 0) {
                // Follow the supplied picture's shape so that little of it is cropped away.
                rows = (int) Math.max(2, Math.round(Math.sqrt(count / aspect)));
                columns = (int) Math.max(2, Math.round((double) count / rows));
            }
            return new Options(rows, columns, seed, image, completionPercentage);
        }

        private static double aspectRatio(Path image) {
            if (image == null) {
                return 0;
            }
            try (var input = ImageIO.createImageInputStream(image.toFile())) {
                var readers = input == null ? null : ImageIO.getImageReaders(input);
                if (readers == null || !readers.hasNext()) {
                    return 0;
                }
                var reader = readers.next();
                try {
                    reader.setInput(input);
                    return (double) reader.getWidth(0) / reader.getHeight(0);
                } finally {
                    reader.dispose();
                }
            } catch (IOException exception) {
                // Generation reports unreadable artwork itself.
                return 0;
            }
        }
    }

    public record Pixel(int x, int y) {
    }

    /** Conservative artwork sampling scale for a scene before its desk layout is known. */
    public static int sceneArtworkScale(Options options) {
        return SyntheticPuzzleGenerator.sceneArtworkScale(options);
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

    public record SceneEvaluation(int expectedPieces, int detectedPieces, int matchedPieces,
            Double precision, Double recall, Double meanMatchedIntersectionOverUnion,
            double meanBoardCornerErrorPixels) {
    }

    /** Evaluation-only overlap and boundary quality for one matched detected piece. */
    public record DetectionMatch(String detectedId, String expectedId, double intersectionOverUnion,
            Double boundaryPrecision, Double boundaryRecall, Double boundaryF1) {
    }

    /** Detection metrics and evaluation-only mapping from detected IDs to ground-truth IDs. */
    public record DetectionEvaluation(SceneEvaluation metrics, Map<String, String> detectedToExpected,
            List<String> missedPieceIds, List<String> extraDetectionIds,
            double matchIouThreshold, int boundaryTolerancePixels,
            Double boundaryPrecision, Double boundaryRecall, Double boundaryF1, List<DetectionMatch> matches) {
        public DetectionEvaluation(SceneEvaluation metrics, Map<String, String> detectedToExpected,
                List<String> missedPieceIds, List<String> extraDetectionIds,
                double matchIouThreshold, int boundaryTolerancePixels,
                Double boundaryPrecision, Double boundaryRecall, Double boundaryF1) {
            this(metrics, detectedToExpected, missedPieceIds, extraDetectionIds, matchIouThreshold,
                    boundaryTolerancePixels, boundaryPrecision, boundaryRecall, boundaryF1, List.of());
        }

        public DetectionEvaluation {
            detectedToExpected = Map.copyOf(detectedToExpected);
            missedPieceIds = List.copyOf(missedPieceIds);
            extraDetectionIds = List.copyOf(extraDetectionIds);
            matches = List.copyOf(matches);
        }
    }

    /** Cumulative saved board predictions, scored in rectified-board pixels. */
    public record BoardOutlineEvaluation(int expectedRows, int expectedColumns, BoardOutlineScore standard,
            BoardOutlineScore experimental, List<String> limitations) {
        public BoardOutlineEvaluation {
            limitations = List.copyOf(limitations);
        }
    }

    public record BoardOutlineScore(String algorithm, DetectionEvaluation pieces, Map<String, Double> seams,
            Integer incompleteCells, Integer uncertainCells) {
        public BoardOutlineScore {
            seams = Map.copyOf(seams);
        }
    }

    /** Provenance for an externally sourced artwork copied into a generated run. */
    public record ArtworkSource(String provider, int objectId, String title, String artist,
            String creditLine, String objectUrl, String imageUrl, ArtworkProvenance provenance) {
        public ArtworkSource(String provider, int objectId, String title, String artist,
                String creditLine, String objectUrl, String imageUrl) {
            this(provider, objectId, title, artist, creditLine, objectUrl, imageUrl, null);
        }
    }

    /** Native source crop and downloaded-image identity for reproducible artwork selection. */
    public record ArtworkProvenance(String catalogVersion, String imageId, String license,
            int nativeWidth, int nativeHeight, ArtworkCrop crop, int width, int height, String sha256) {
    }

    public record ArtworkCrop(int x, int y, int width, int height) {
    }

    /** Creates a puzzle or publishes another run in an existing synthetic puzzle directory. */
    public static Dataset generate(Path output, Options options) throws IOException {
        return SyntheticPuzzleGenerator.generate(output, options);
    }

    /** Scores alternative splitters against the same scene-derived connected components. */
    public static List<TouchingSplitterEvaluation> evaluateTouchingSplitters(Path groundTruth, Path annotations)
            throws IOException {
        return ScenePipelineEvaluation.evaluateSplitters(groundTruth, annotations);
    }

    public record TouchingSplitterEvaluation(String algorithm, AnnotationPipelineEvaluation.StageResult result) {
    }

    /** Copies the supplied source image and its provenance into the published run. */
    public static Dataset generate(Path output, Options options, ArtworkSource source) throws IOException {
        return SyntheticPuzzleGenerator.generate(output, options, source);
    }

    /** Copies the original artwork alongside a separately prepared PNG used for generation. */
    public static Dataset generate(Path output, Options options, ArtworkSource source, Path originalArtwork)
            throws IOException {
        return SyntheticPuzzleGenerator.generate(output, options, source, originalArtwork);
    }

    /** Reads and validates the ground truth belonging to the current generated annotation run. */
    public static Generated readGenerated(Path directory) throws IOException {
        return SyntheticPuzzleGenerator.readGenerated(directory);
    }

    /** Evaluates photo-space loose-piece polygons against a generated scene at 0.5 IoU. */
    public static SceneEvaluation evaluateScene(Path groundTruth, Path annotations) throws IOException {
        return SceneAnnotationEvaluation.evaluate(groundTruth, annotations);
    }

    /** Evaluates detections and returns evaluation-only truth mappings and boundary metrics. */
    public static DetectionEvaluation evaluateSceneDetailed(Path groundTruth, Path annotations) throws IOException {
        return SceneAnnotationEvaluation.detailedEvaluate(groundTruth, annotations);
    }

    public static BoardOutlineEvaluation evaluateBoardOutlines(Path groundTruth, Path annotations) throws IOException {
        return ScenePipelineEvaluation.evaluateBoardOutlines(groundTruth, annotations);
    }

    /** Scores individual production annotation operations using independent scene-derived inputs. */
    public static AnnotationPipelineEvaluation evaluateAnnotationStages(Path groundTruth, Path annotations)
            throws IOException {
        return ScenePipelineEvaluation.evaluate(groundTruth, annotations);
    }

    public static AnnotationPipelineEvaluation evaluateAnnotationStages(Path groundTruth, Path annotations,
            List<AnnotationPipelineEvaluation.Stage> stages) throws IOException {
        return ScenePipelineEvaluation.evaluate(groundTruth, annotations, stages);
    }

    /** Runs annotation using the scene's known regions rather than interactive selection. */
    public static JigsawImageService.AnnotationResult annotateScene(Path groundTruth, Path output)
            throws IOException {
        return annotateScene(groundTruth, output, JigsawImageService.AnnotationAlgorithm.GRABCUT);
    }

    public static JigsawImageService.AnnotationResult annotateScene(Path groundTruth, Path output,
            JigsawImageService.AnnotationAlgorithm algorithm) throws IOException {
        return annotateScene(groundTruth, output, algorithm, JigsawImageService.BoardAnnotationAlgorithm.DEFAULT);
    }

    public static JigsawImageService.AnnotationResult annotateScene(Path groundTruth, Path output,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm) throws IOException {
        return SceneAnnotationEvaluation.annotate(groundTruth, output, algorithm, boardAlgorithm);
    }

    public static JigsawImageService.AnnotationResult annotateScene(Path groundTruth, Path output,
            JigsawImageService.AnnotationAlgorithm algorithm,
            JigsawImageService.BoardAnnotationAlgorithm boardAlgorithm,
            JigsawImageService.BoardOutlineAlgorithm outlineAlgorithm) throws IOException {
        return SceneAnnotationEvaluation.annotate(groundTruth, output, algorithm, boardAlgorithm, outlineAlgorithm);
    }
}
