package com.jigsaw.solver.cli;

import com.jigsaw.solver.cli.desktop.DesktopRegionSelector;
import com.jigsaw.solver.cli.desktop.ReferenceImageChooser;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationResult;
import com.jigsaw.solver.image.JigsawImageService.PieceSize;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.JigsawImageService.SolveResult;
import com.jigsaw.solver.image.SyntheticPuzzle;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

public final class JigsawSolverCli {
    private JigsawSolverCli() {
    }

    public static void main(String[] args) {
        int exitCode;
        try {
            exitCode = run(args);
        } catch (IllegalArgumentException exception) {
            System.err.println(exception.getMessage());
            printUsage();
            exitCode = 2;
        } catch (IOException exception) {
            System.err.println(exception.getMessage());
            exitCode = 1;
        }
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    static int run(String[] args) throws IOException {
        return run(args, new MetArtworkClient()::download);
    }

    static int run(String[] args, ArtworkDownloader downloader) throws IOException {
        if (args.length == 0) {
            printUsage();
            return 2;
        }
        if (args.length == 1 && (args[0].equalsIgnoreCase("help")
                || args[0].equalsIgnoreCase("--help") || args[0].equalsIgnoreCase("-h"))) {
            printUsage();
            return 0;
        }
        return switch (args[0]) {
            case "help", "--help", "-h" -> {
                printUsage();
                yield 0;
            }
            case "solve" -> solve(args);
            case "evaluate" -> evaluate(args);
            case "annotate-scene" -> annotateScene(args);
            case "generate" -> generate(args, downloader);
            case "annotate" -> annotate(args);
            default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
        };
    }

    private static int evaluate(String[] args) throws IOException {
        if (args.length >= 3 && args[1].equals("solve")) {
            return GeneratedSolveEvaluation.run(withoutSecondArgument(args));
        }
        if (args.length >= 4 && args[1].equals("scene")) {
            return evaluateScene(withoutSecondArgument(args));
        }
        if (args.length >= 4 && args[1].equals("scene-solve")) {
            return SceneSolveEvaluation.run(withoutSecondArgument(args));
        }
        if (args.length >= 4 && args[1].equals("scene-suite")) {
            return SceneScenarioSuite.run(withoutSecondArgument(args));
        }
        throw new IllegalArgumentException(
                "evaluate expects solve, scene, scene-solve, or scene-suite with their required arguments");
    }

    private static int generate(String[] args, ArtworkDownloader downloader) throws IOException {
        if (args.length < 3 || args[2].startsWith("-")
                || !(args[1].equals("puzzle") || args[1].equals("scene"))) {
            throw new IllegalArgumentException("generate expects puzzle or scene followed by an output directory");
        }
        return generatePuzzle(withoutSecondArgument(args), downloader, args[1].equals("scene"));
    }

    private static String[] withoutSecondArgument(String[] args) {
        String[] result = new String[args.length - 1];
        result[0] = args[0];
        System.arraycopy(args, 2, result, 1, args.length - 2);
        return result;
    }

    private static int annotateScene(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException("annotate-scene expects scene-ground-truth.json and an output directory");
        }
        var result = SyntheticPuzzle.annotateScene(Path.of(args[1]), Path.of(args[2]));
        System.out.printf("Annotated generated scene using known regions; detected %d loose-piece candidates.%n",
                result.pieceCandidateCount());
        return 0;
    }

    private static int evaluateScene(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException("evaluate scene expects scene-ground-truth.json and annotations.json");
        }
        var result = SyntheticPuzzle.evaluateScene(Path.of(args[1]), Path.of(args[2]));
        System.out.printf("Loose pieces: %d matched, %d expected, %d detected (IoU >= 0.5)%n",
                result.matchedPieces(), result.expectedPieces(), result.detectedPieces());
        System.out.printf("Precision: %s; recall: %s; mean matched IoU: %s; board corner error: %.2f px%n",
                metric(result.precision()), metric(result.recall()),
                metric(result.meanMatchedIntersectionOverUnion()), result.meanBoardCornerErrorPixels());
        return 0;
    }

    private static String metric(Double value) {
        return value == null ? "n/a" : String.format(java.util.Locale.ROOT, "%.3f", value);
    }

    private static int generatePuzzle(String[] args, ArtworkDownloader downloader, boolean scene)
            throws IOException {
        int pieces = 1000;
        long seed = ThreadLocalRandom.current().nextLong();
        Integer completion = null;
        boolean white = false;
        SyntheticPuzzle.CutStyle cutStyle = SyntheticPuzzle.CutStyle.RANDOM;
        double megapixels = SyntheticPuzzle.Options.DEFAULT_SCENE_MEGAPIXELS;
        Path image = null;
        Set<String> seen = new HashSet<>();
        for (int index = 2; index < args.length; index++) {
            String option = args[index];
            if (!Set.of("-white", "-image", "-pieces", "-seed", "-completion", "-cut", "-megapixels")
                    .contains(option) || (option.equals("-megapixels") && !scene)) {
                throw new IllegalArgumentException("Unknown generate option: " + option);
            }
            if (!seen.add(option)) {
                throw new IllegalArgumentException("generate accepts " + option + " only once");
            }
            if (option.equals("-white")) {
                white = true;
                continue;
            }
            if (++index >= args.length) {
                throw new IllegalArgumentException(option + " requires a value");
            }
            String value = args[index];
            try {
                switch (option) {
                    case "-image" -> image = Path.of(value);
                    case "-pieces" -> pieces = Integer.parseInt(value);
                    case "-seed" -> seed = Long.parseLong(value);
                    case "-completion" -> completion = Integer.parseInt(value);
                    case "-cut" -> cutStyle = SyntheticPuzzle.CutStyle.fromCliName(value);
                    case "-megapixels" -> megapixels = Double.parseDouble(value);
                    default -> throw new IllegalArgumentException("Unknown generate option: " + option);
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException(option + (option.equals("-megapixels")
                        ? " requires a number" : " requires an integer"), exception);
            }
        }
        if (white && image != null) {
            throw new IllegalArgumentException("Choose at most one of -white or -image <path>");
        }
        var options = SyntheticPuzzle.Options.forPieceCount(pieces, seed, image, completion);
        options = new SyntheticPuzzle.Options(
                options.rows(), options.columns(), seed, image, completion, scene, cutStyle, megapixels);
        Path output = Path.of(args[1]);
        if (scene) {
            generateAnnotatedScene(output, options, white, downloader);
        } else {
            generateDataset(output, options, white, downloader);
        }
        return 0;
    }

    private static void generateDataset(Path output, SyntheticPuzzle.Options options, boolean white,
            ArtworkDownloader downloader) throws IOException {
        SyntheticPuzzle.Dataset dataset;
        if (!white && options.image() == null) {
            System.out.println("Downloading a public-domain painting from The Metropolitan Museum of Art...");
            int scale = options.scene() ? SyntheticPuzzle.sceneArtworkScale(options) : 1;
            try (var artwork = downloader.download(options.seed(), options.rows(), options.columns(), scale)) {
                var source = artwork.source();
                System.out.printf("Artwork: %s - %s. %s%n", source.artist(), source.title(), source.objectUrl());
                var downloaded = new SyntheticPuzzle.Options(options.rows(), options.columns(), options.seed(),
                        artwork.image(), options.completionPercentage(), options.scene(), options.cutStyle(),
                        options.sceneMegapixels());
                dataset = SyntheticPuzzle.generate(output, downloaded, source);
            }
        } else {
            dataset = SyntheticPuzzle.generate(output, options);
        }
        int total = dataset.rows() * dataset.columns();
        System.out.printf("Generated %s %dx%d puzzle with seed %d: %s (%d/%d placed, %d loose pieces)%n",
                dataset.mode(), dataset.rows(), dataset.columns(), dataset.seed(), output,
                total - dataset.placements().size(), total, dataset.placements().size());
        System.out.println("Cut style: " + dataset.cutStyle().cliName());
    }

    /** Keeps the generated truth in {@code synthetic} so the output itself is an ordinary annotation folder. */
    private static void generateAnnotatedScene(Path output, SyntheticPuzzle.Options options, boolean white,
            ArtworkDownloader downloader) throws IOException {
        Path synthetic = output.resolve("synthetic");
        boolean created = !Files.exists(output);
        if (created) {
            Files.createDirectory(output);
        } else if (!Files.isRegularFile(synthetic.resolve("annotations.json"))) {
            throw new IOException("Existing output is not a generated scene directory: " + output);
        }
        boolean success = false;
        try {
            generateDataset(synthetic, options, white, downloader);
            Path truth = synthetic.resolve(SyntheticPuzzle.readGenerated(synthetic).annotationArtifacts())
                    .resolve("scene-ground-truth.json");
            var result = SyntheticPuzzle.annotateScene(truth, output);
            System.out.printf("Annotated the scene using known regions; detected %d loose-piece candidates. Review %s%n",
                    result.pieceCandidateCount(), result.previewPath());
            System.out.println("Scene ground truth: " + truth);
            success = true;
        } finally {
            if (created && !success) {
                deleteRecursively(output);
            }
        }
    }

    private static void deleteRecursively(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    @FunctionalInterface
    interface ArtworkDownloader {
        MetArtworkClient.Downloaded download(long seed, int rows, int columns, int artworkScale) throws IOException;
    }

    private static int annotate(String[] args) throws IOException {
        if (args.length < 2 || args.length > 5) {
            throw new IllegalArgumentException(
                    "annotate expects a puzzle photo, an optional output folder, and optional -silent and -force");
        }
        Path photoPath = Path.of(args[1]);
        Path outputDirectory = Path.of("jigsaw-output");
        boolean outputDirectorySpecified = false;
        boolean silent = false;
        boolean force = false;
        for (int index = 2; index < args.length; index++) {
            if (args[index].equals("-silent")) {
                if (silent) {
                    throw new IllegalArgumentException("annotate accepts -silent only once");
                }
                silent = true;
            } else if (args[index].equals("-force")) {
                if (force) {
                    throw new IllegalArgumentException("annotate accepts -force only once");
                }
                force = true;
            } else if (args[index].startsWith("-")) {
                throw new IllegalArgumentException("Unknown annotate option: " + args[index]);
            } else if (outputDirectorySpecified) {
                throw new IllegalArgumentException("annotate accepts only one output folder");
            } else {
                outputDirectory = Path.of(args[index]);
                outputDirectorySpecified = true;
            }
        }

        CliProgress progress = new CliProgress(System.out);
        JigsawImageService service = new JigsawImageService(System.out::println, progress::start);
        AnnotationResult result;
        boolean success = false;
        try {
            result = silent
                    ? service.annotateSaved(photoPath, outputDirectory, force)
                    : service.annotate(photoPath, outputDirectory, new DesktopRegionSelector(), force);
            success = true;
        } finally {
            progress.finish(success);
        }
        String estimate = result.estimatedPieceSize()
                .map(JigsawSolverCli::formatPieceSize)
                .orElse("unknown");
        System.out.printf("Detected %d loose-piece candidates (estimated size: %s). Review %s%n",
                result.pieceCandidateCount(), estimate, result.previewPath());
        return 0;
    }

    private static String formatPieceSize(PieceSize size) {
        return size.width() + "x" + size.height() + " rectified pixels";
    }

    private static int solve(String[] args) throws IOException {
        if (args.length < 2 || args.length > 12) {
            throw new IllegalArgumentException(
                    "solve expects an annotation folder, an optional reference-image path or 'choose', "
                            + "and optional -gif, -no-flip, -min-score, -min-margin, -algorithm, and -force options");
        }
        SolveArguments parsed = parseSolveArguments(args);
        String referenceArgument = parsed.referenceArgument();
        boolean gif = parsed.gif();
        boolean allowFlipped = parsed.allowFlipped();
        boolean force = parsed.force();
        double minimumScore = parsed.minimumScore();
        double minimumMargin = parsed.minimumMargin();
        boolean minimumScoreSpecified = parsed.minimumScoreSpecified();
        boolean minimumMarginSpecified = parsed.minimumMarginSpecified();
        SolveAlgorithm algorithm = parsed.algorithm();

        Path referencePath = referenceArgument == null
                ? null
                : "choose".equalsIgnoreCase(referenceArgument)
                        ? ReferenceImageChooser.choose()
                        : Path.of(referenceArgument);
        if (!allowFlipped || minimumScoreSpecified || minimumMarginSpecified) {
            System.out.println("Face-down and slot-score options are ignored by the remaining assembly solvers.");
        }
        SolveOptions options = new SolveOptions(
                referencePath, gif, allowFlipped, minimumScore, minimumMargin, algorithm);
        CliProgress progress = new CliProgress(System.out);
        SolveResult result;
        boolean success = false;
        try {
            result = new JigsawImageService(System.out::println, progress::start)
                    .solve(Path.of(args[1]), options, force);
            success = true;
        } finally {
            progress.finish(success);
        }
        System.out.printf("Board-slot suggestions: %d. Report: %s%nSuggestion animation: %s%n",
                result.suggestionCount(), result.matchReport(), result.animation());
        return 0;
    }

    private record SolveArguments(String referenceArgument, boolean gif, boolean allowFlipped, boolean force,
            double minimumScore, double minimumMargin, boolean minimumScoreSpecified,
            boolean minimumMarginSpecified, SolveAlgorithm algorithm) {
    }

    private static SolveArguments parseSolveArguments(String[] args) {
        String referenceArgument = null;
        boolean gif = false;
        boolean allowFlipped = true;
        boolean force = false;
        double minimumScore = SolveOptions.DEFAULT_MINIMUM_SCORE;
        double minimumMargin = SolveOptions.DEFAULT_MINIMUM_MARGIN;
        boolean minimumScoreSpecified = false;
        boolean minimumMarginSpecified = false;
        SolveAlgorithm algorithm = SolveOptions.defaults().algorithm();
        boolean algorithmSpecified = false;
        for (int index = 2; index < args.length; index++) {
            if (args[index].equals("-gif")) {
                if (gif) {
                    throw new IllegalArgumentException("solve accepts -gif only once");
                }
                gif = true;
                continue;
            }
            if (args[index].equals("-no-flip")) {
                if (!allowFlipped) {
                    throw new IllegalArgumentException("solve accepts -no-flip only once");
                }
                allowFlipped = false;
                continue;
            }
            if (args[index].equals("-force")) {
                force = enableForce(force);
                continue;
            }
            if (args[index].equals("-min-score")) {
                if (minimumScoreSpecified) {
                    throw new IllegalArgumentException("solve accepts -min-score only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-min-score requires a value between 0 and 1");
                }
                minimumScore = parseThreshold(args[index], "-min-score");
                minimumScoreSpecified = true;
                continue;
            }
            if (args[index].equals("-min-margin")) {
                if (minimumMarginSpecified) {
                    throw new IllegalArgumentException("solve accepts -min-margin only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-min-margin requires a value between 0 and 1");
                }
                minimumMargin = parseThreshold(args[index], "-min-margin");
                minimumMarginSpecified = true;
                continue;
            }
            if (args[index].equals("-algorithm")) {
                if (algorithmSpecified) {
                    throw new IllegalArgumentException("solve accepts -algorithm only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-algorithm requires a solver name; see help for available algorithms");
                }
                algorithm = SolveAlgorithm.fromCliName(args[index]);
                algorithmSpecified = true;
                continue;
            }
            referenceArgument = parseSolveReference(args[index], referenceArgument);
        }

        return new SolveArguments(referenceArgument, gif, allowFlipped, force, minimumScore, minimumMargin,
                minimumScoreSpecified, minimumMarginSpecified, algorithm);
    }

    private static boolean enableForce(boolean force) {
        if (force) {
            throw new IllegalArgumentException("solve accepts -force only once");
        }
        return true;
    }

    private static String parseSolveReference(String argument, String referenceArgument) {
        if (argument.startsWith("-")) {
            throw new IllegalArgumentException("Unknown solve option: " + argument);
        } else if (referenceArgument != null) {
            throw new IllegalArgumentException("solve accepts only one reference image");
        } else {
            return argument;
        }
    }

    static double parseThreshold(String value, String optionName) {
        try {
            double threshold = Double.parseDouble(value);
            if (Double.isFinite(threshold) && threshold >= 0 && threshold <= 1) {
                return threshold;
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(optionName + " must be a number between 0 and 1", exception);
        }
        throw new IllegalArgumentException(optionName + " must be a number between 0 and 1");
    }

    private static void printUsage() {
        System.err.println("""
                Usage:
                  java -jar jigsaw-solver.jar help
                  java -jar jigsaw-solver.jar annotate <photo> [output-folder] [-silent] [-force]
                    Select image regions, detect pieces, and save polygons, cutouts, and rectified images.
                    The reference artwork selection can be skipped.
                    -silent reuses saved regions from annotations.json without opening selection windows.
                  java -jar jigsaw-solver.jar solve <annotation-folder> [reference-image|choose] [-gif] [-no-flip]
                    [-min-score 0..1] [-min-margin 0..1] [-algorithm <name>] [-force]
                    Assemble pieces and create an MP4 of unconfirmed suggestions.
                    -gif creates a GIF instead of an MP4.
                    -no-flip, -min-score, and -min-margin are accepted for compatibility but ignored.
                    -algorithm selects the solver (default: genetic); zolver requires an unstarted puzzle.
                    Names: zolver, puzzlesolver, best-buddy, loop-constraints, genetic.
                    The contour assemblers support unstarted and partially assembled puzzles; existing pieces remain fixed.
                  java -jar jigsaw-solver.jar evaluate solve <generated-puzzle-folder>
                    [-algorithm <name>] [-repeat 1..10] [-json]
                    Compare all solvers with generated ground truth, without publishing a solve or animation.
                  java -jar jigsaw-solver.jar evaluate scene <scene-ground-truth.json> <annotations.json>
                    Compare annotated loose-piece polygons and board corners against a generated scene.
                  java -jar jigsaw-solver.jar evaluate scene-solve <scene-ground-truth.json> <annotation-folder>
                    [-algorithm <name>] [-repeat 1..10] [-json]
                    Run ordinary scene annotation when annotations.json is absent, then solve without publication.
                    Known scene regions are used only for annotation selection; segmentation and solving remain ordinary.
                    Reuses an existing annotations.json when supplied; reports mapping, grid, inventory and solve metrics.
                  java -jar jigsaw-solver.jar evaluate scene-suite <scene-ground-truth.json> <output-folder>
                    [-algorithm <name>] [-repeat 1..10] [-json]
                    Run baseline, global-brightness-proxy, and uniform-0.8x-scale scene fixtures reproducibly.
                  java -jar jigsaw-solver.jar annotate-scene <scene-ground-truth.json> <annotation-folder>
                    Annotate a generated scene using its known board, workspace, and reference regions.
                  java -jar jigsaw-solver.jar generate puzzle|scene <output-directory> [-white | -image <path>]
                    [-pieces <count>] [-seed <integer>] [-completion 0..100] [-cut <style>]
                    [-megapixels <0.1..48>]
                    Generate a seeded, solve-ready partial puzzle with transparent pieces and ground truth.
                    The scene form also draws an angled scene and annotates it using its known regions,
                    so the output folder can be solved like any annotate output. The exact puzzle and
                    scene ground truth are kept in <output-directory>/synthetic.
                    Without -white or -image, download a public-domain painting from The Met.
                    -pieces requests an approximate piece count (default: 1000); the grid is near-square,
                      or follows the shape of the -image picture.
                    -completion sets the percent of placed pieces; 0 starts with an empty board.
                    -cut selects random (default), classic, jittered-grid, or rounded.
                    -megapixels sets the scene photo resolution (default: 12; scene only).
                    Random selection is seeded.
                  Annotate and solve reuse unchanged results unless -force is specified.

                Workflow:
                  annotate photo.jpg puzzle-data
                  solve puzzle-data
                """);
    }
}
