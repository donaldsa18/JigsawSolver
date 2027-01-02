package com.jigsaw.solver.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import com.jigsaw.solver.cli.desktop.DesktopRegionSelector;
import com.jigsaw.solver.cli.desktop.GridDimensionsChooser;
import com.jigsaw.solver.cli.desktop.ReferenceImageChooser;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.AnnotationResult;
import com.jigsaw.solver.image.JigsawImageService.BoardAnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.BoardOutlineAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.GridHint;
import com.jigsaw.solver.image.JigsawImageService.PieceSize;
import com.jigsaw.solver.image.JigsawImageService.RegionSelector;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.JigsawImageService.SolveResult;
import com.jigsaw.solver.image.PuzzleReadiness.Grid;
import com.jigsaw.solver.image.PuzzleReadiness.GridProvenance;
import com.jigsaw.solver.image.PuzzleReadiness.IssueCode;
import com.jigsaw.solver.image.SyntheticPuzzle;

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
        return run(args, ArtworkProvider::download);
    }

    static int run(String[] args, ArtworkDownloader downloader) throws IOException {
        return run(args, downloader, new DesktopRegionSelector(), GridDimensionsChooser::choose);
    }

    static int run(String[] args, ArtworkDownloader downloader, RegionSelector selector, GridPrompt gridPrompt)
            throws IOException {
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
            case "--version" -> {
                if (args.length != 1) {
                    throw new IllegalArgumentException("--version does not accept arguments");
                }
                System.out.println("Jigsaw Solver version: " + CliVersion.current());
                yield 0;
            }
            case "help", "--help", "-h" -> {
                printUsage();
                yield 0;
            }
            case "solve" -> solve(args, selector, gridPrompt);
            case "evaluate" -> EvaluateCommand.run(args, downloader);
            case "generate" -> generate(args, downloader);
            case "annotate" -> annotate(args, selector);
            default -> {
                if (args.length == 1 && Files.isRegularFile(Path.of(args[0]))) {
                    yield solve(new String[]{"solve", args[0]}, selector, gridPrompt);
                }
                throw new IllegalArgumentException("Unknown command: " + args[0]);
            }
        };
    }

    private static int generate(String[] args, ArtworkDownloader downloader) throws IOException {
        if (args.length < 3 || args[2].startsWith("-")
                || !(args[1].equals("puzzle") || args[1].equals("scene"))) {
            throw new IllegalArgumentException("generate expects puzzle or scene followed by an output directory");
        }
        boolean scene = args[1].equals("scene");
        GenerateArguments parsed = parseGenerateOptions(
                "generate", Arrays.copyOfRange(args, 3, args.length), 1000, null, scene);
        Path output = Path.of(args[2]);
        ProjectLayout project = ProjectLayout.openOrCreate(output, scene ? "scene" : "puzzle");
        if (scene) {
            generateAnnotatedScene(project, parsed, downloader);
        } else {
            generateDataset(project.generated(), parsed, downloader, System.out);
        }
        return 0;
    }

    record GenerateArguments(SyntheticPuzzle.Options options, boolean white, AnnotationAlgorithm annotationAlgorithm,
            BoardAnnotationAlgorithm boardAlgorithm, BoardOutlineAlgorithm boardOutlineAlgorithm,
            ArtworkProvider artworkProvider) {
        GenerateArguments(SyntheticPuzzle.Options options, boolean white, AnnotationAlgorithm annotationAlgorithm,
                BoardAnnotationAlgorithm boardAlgorithm, ArtworkProvider artworkProvider) {
            this(options, white, annotationAlgorithm, boardAlgorithm, BoardOutlineAlgorithm.STANDARD, artworkProvider);
        }
    }

    static GenerateArguments parseGenerateOptions(String command, String[] args, int defaultPieces,
            Integer defaultCompletion, boolean scene) {
        int pieces = defaultPieces;
        long seed = ThreadLocalRandom.current().nextLong();
        Integer completion = defaultCompletion;
        boolean white = false;
        boolean boardPieces = scene;
        boolean referenceSheet = false;
        SyntheticPuzzle.ReferenceStyle referenceStyle = SyntheticPuzzle.ReferenceStyle.RANDOM;
        SyntheticPuzzle.Manufacturer manufacturer = SyntheticPuzzle.Manufacturer.RANDOM;
        SyntheticPuzzle.CutStyle cutStyle = SyntheticPuzzle.CutStyle.RANDOM;
        double megapixels = SyntheticPuzzle.Options.DEFAULT_SCENE_MEGAPIXELS;
        SyntheticPuzzle.SceneArrangement arrangement = SyntheticPuzzle.SceneArrangement.SPACED;
        Path image = null;
        ArtworkProvider artworkProvider = ArtworkProvider.RIJKSMUSEUM;
        AnnotationAlgorithm annotationAlgorithm = AnnotationAlgorithm.GRABCUT;
        BoardAnnotationAlgorithm boardAlgorithm = BoardAnnotationAlgorithm.DEFAULT;
        BoardOutlineAlgorithm boardOutlineAlgorithm = BoardOutlineAlgorithm.STANDARD;
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < args.length; index++) {
            String option = args[index];
            if (!Set.of("-white", "-image", "-pieces", "-seed", "-completion", "-cut", "-megapixels",
                    "-annotation-algorithm", "-board-annotation-algorithm", "-board-outline-algorithm",
                    "-arrangement", "-board-pieces",
                    "-no-board-pieces", "-reference-sheet", "-reference", "-manufacturer", "-artwork-source")
                    .contains(option)
                    || ((option.equals("-megapixels") || option.equals("-annotation-algorithm")
                            || option.equals("-board-annotation-algorithm") || option.equals("-board-outline-algorithm")
                            || option.equals("-arrangement") || option.equals("-board-pieces")
                            || option.equals("-no-board-pieces")
                            || option.equals("-reference-sheet") || option.equals("-reference")
                            || option.equals("-manufacturer")) && !scene)) {
                throw new IllegalArgumentException("Unknown " + command + " option: " + option);
            }
            if (!seen.add(option)) {
                throw new IllegalArgumentException(command + " accepts " + option + " only once");
            }
            if (option.equals("-white")) {
                white = true;
                continue;
            }
            if (option.equals("-board-pieces") || option.equals("-no-board-pieces")) {
                if (seen.contains("-board-pieces") && seen.contains("-no-board-pieces")) {
                    throw new IllegalArgumentException("Choose at most one of -board-pieces or -no-board-pieces");
                }
                boardPieces = option.equals("-board-pieces");
                continue;
            }
            if (option.equals("-reference-sheet")) {
                referenceSheet = true;
                continue;
            }
            if (++index >= args.length) {
                throw new IllegalArgumentException(option + " requires a value");
            }
            String value = args[index];
            try {
                switch (option) {
                    case "-image" -> image = Path.of(value);
                    case "-artwork-source" -> artworkProvider = ArtworkProvider.fromCliName(value);
                    case "-pieces" -> pieces = Integer.parseInt(value);
                    case "-seed" -> seed = Long.parseLong(value);
                    case "-completion" -> completion = Integer.parseInt(value);
                    case "-cut" -> cutStyle = SyntheticPuzzle.CutStyle.fromCliName(value);
                    case "-megapixels" -> megapixels = Double.parseDouble(value);
                    case "-annotation-algorithm" -> annotationAlgorithm = AnnotationAlgorithm.fromCliName(value);
                    case "-board-annotation-algorithm" -> boardAlgorithm = BoardAnnotationAlgorithm.fromCliName(value);
                    case "-board-outline-algorithm" -> boardOutlineAlgorithm = BoardOutlineAlgorithm.fromCliName(value);
                    case "-arrangement" -> arrangement = SyntheticPuzzle.SceneArrangement.fromCliName(value);
                    case "-reference" -> referenceStyle = SyntheticPuzzle.ReferenceStyle.fromCliName(value);
                    case "-manufacturer" -> manufacturer = SyntheticPuzzle.Manufacturer.fromCliName(value);
                    default -> throw new IllegalArgumentException("Unknown generate option: " + option);
                }
            } catch (NumberFormatException exception) {
                throw new IllegalArgumentException(option + (option.equals("-megapixels")
                        ? " requires a number"
                        : " requires an integer"), exception);
            }
        }
        if (white && image != null) {
            throw new IllegalArgumentException("Choose at most one of -white or -image <path>");
        }
        if (seen.contains("-artwork-source") && (white || image != null)) {
            throw new IllegalArgumentException("-artwork-source cannot be combined with -white or -image");
        }
        if (referenceSheet) {
            if (seen.contains("-reference")) {
                throw new IllegalArgumentException("Choose at most one of -reference-sheet or -reference <style>");
            }
            referenceStyle = SyntheticPuzzle.ReferenceStyle.POSTER;
        }
        var options = SyntheticPuzzle.Options.forPieceCount(pieces, seed, image, completion);
        options = new SyntheticPuzzle.Options(
                options.rows(), options.columns(), seed, image, completion, scene, cutStyle, megapixels, arrangement,
                boardPieces, referenceStyle, manufacturer);
        return new GenerateArguments(options, white, annotationAlgorithm, boardAlgorithm, boardOutlineAlgorithm,
                artworkProvider);
    }

    static void generateDataset(Path output, GenerateArguments generate, ArtworkDownloader downloader,
            PrintStream log) throws IOException {
        SyntheticPuzzle.Options options = generate.options();
        log.printf("Generation seed: %d%n", options.seed());
        SyntheticPuzzle.Dataset dataset;
        if (!generate.white() && options.image() == null) {
            log.println("Selecting a public-domain painting from " + generate.artworkProvider().displayName() + "...");
            int scale = options.scene() ? SyntheticPuzzle.sceneArtworkScale(options) : 1;
            try (var artwork = downloader.download(generate.artworkProvider(), options.seed(),
                    options.rows(), options.columns(), scale)) {
                var source = artwork.source();
                log.printf("Artwork: %s - %s. %s%n", source.artist(), source.title(), source.objectUrl());
                if (source.provenance() != null) {
                    var provenance = source.provenance();
                    log.printf("Artwork dimensions: %dx%d native, %dx%d downloaded; catalog %s.%n",
                            provenance.nativeWidth(), provenance.nativeHeight(), provenance.width(),
                            provenance.height(), provenance.catalogVersion());
                }
                var downloaded = new SyntheticPuzzle.Options(options.rows(), options.columns(), options.seed(),
                        artwork.image(), options.completionPercentage(), options.scene(), options.cutStyle(),
                        options.sceneMegapixels(), options.sceneArrangement(), options.boardPieces(),
                        options.referenceStyle(), options.manufacturer());
                dataset = SyntheticPuzzle.generate(output, downloaded, source, artwork.originalImage());
            }
        } else {
            dataset = SyntheticPuzzle.generate(output, options);
        }
        int total = dataset.rows() * dataset.columns();
        log.printf("Generated %s %dx%d puzzle with seed %d: %s (%d/%d placed, %d loose pieces)%n",
                dataset.mode(), dataset.rows(), dataset.columns(), dataset.seed(), output,
                total - dataset.placements().size(), total, dataset.placements().size());
        log.println("Cut style: " + dataset.cutStyle().cliName());
        if (options.scene()) {
            log.printf("Packaging: %s %s%n", options.resolvedManufacturer().displayName(),
                    options.resolvedReference().cliName());
        }
    }

    private static void generateAnnotatedScene(ProjectLayout project, GenerateArguments generate,
            ArtworkDownloader downloader) throws IOException {
        Path synthetic = project.generated();
        Path current = synthetic.resolve("annotations.json");
        Path backup = null;
        if (Files.isRegularFile(current)) {
            backup = Files.createTempFile(synthetic, ".previous-annotations-", ".tmp");
            Files.copy(current, backup, StandardCopyOption.REPLACE_EXISTING);
        }
        boolean success = false;
        try {
            generateDataset(synthetic, generate, downloader, System.out);
            Path truth = synthetic.resolve(SyntheticPuzzle.readGenerated(synthetic).annotationArtifacts())
                    .resolve("scene-ground-truth.json");
            var result = SyntheticPuzzle.annotateScene(truth, project.detected(), generate.annotationAlgorithm(),
                    generate.boardAlgorithm(), generate.boardOutlineAlgorithm());
            System.out.printf(
                    "Annotated the scene using known regions; detected %d loose-piece candidates. Review %s%n",
                    result.pieceCandidateCount(), result.previewPath());
            System.out.println("Scene ground truth: " + truth);
            success = true;
        } finally {
            if (backup != null) {
                if (!success) {
                    Files.move(backup, current, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.delete(backup);
                }
            }
        }
    }

    static void deleteRecursively(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }

    @FunctionalInterface
    interface ArtworkDownloader {
        DownloadedArtwork download(ArtworkProvider provider, long seed, int rows, int columns, int artworkScale)
                throws IOException;
    }

    private static int annotate(String[] args, RegionSelector selector) throws IOException {
        if (args.length < 2) {
            throw new IllegalArgumentException(
                    "annotate expects a puzzle photo, an optional output folder, and optional -silent and -force");
        }
        Path photoPath = Path.of(args[1]);
        Path outputDirectory = Path.of("jigsaw-output");
        boolean outputDirectorySpecified = false;
        boolean silent = false;
        boolean force = false;
        AnnotationAlgorithm algorithm = AnnotationAlgorithm.GRABCUT;
        boolean algorithmSpecified = false;
        BoardAnnotationAlgorithm boardAlgorithm = BoardAnnotationAlgorithm.DEFAULT;
        boolean boardAlgorithmSpecified = false;
        BoardOutlineAlgorithm outlineAlgorithm = BoardOutlineAlgorithm.STANDARD;
        boolean outlineAlgorithmSpecified = false;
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
            } else if (args[index].equals("-annotation-algorithm")) {
                if (algorithmSpecified || ++index >= args.length) {
                    throw new IllegalArgumentException("annotate accepts one -annotation-algorithm name");
                }
                algorithm = AnnotationAlgorithm.fromCliName(args[index]);
                algorithmSpecified = true;
            } else if (args[index].equals("-board-annotation-algorithm")) {
                if (boardAlgorithmSpecified || ++index >= args.length) {
                    throw new IllegalArgumentException("annotate accepts one -board-annotation-algorithm name");
                }
                boardAlgorithm = BoardAnnotationAlgorithm.fromCliName(args[index]);
                boardAlgorithmSpecified = true;
            } else if (args[index].equals("-board-outline-algorithm")) {
                if (outlineAlgorithmSpecified || ++index >= args.length) {
                    throw new IllegalArgumentException("annotate accepts one -board-outline-algorithm name");
                }
                outlineAlgorithm = BoardOutlineAlgorithm.fromCliName(args[index]);
                outlineAlgorithmSpecified = true;
            } else if (args[index].startsWith("-")) {
                throw new IllegalArgumentException("Unknown annotate option: " + args[index]);
            } else if (outputDirectorySpecified) {
                throw new IllegalArgumentException("annotate accepts only one output folder");
            } else {
                outputDirectory = Path.of(args[index]);
                outputDirectorySpecified = true;
            }
        }

        outputDirectory = ProjectLayout.openOrCreate(outputDirectory, null).detected();
        CliProgress progress = new CliProgress(System.out);
        JigsawImageService service = new JigsawImageService(System.out::println, progress::start);
        AnnotationResult result;
        boolean success = false;
        try {
            result = silent
                    ? service.annotateSaved(photoPath, outputDirectory, force, algorithm, boardAlgorithm,
                            outlineAlgorithm)
                    : service.annotate(photoPath, outputDirectory, selector, force, algorithm,
                            boardAlgorithm, outlineAlgorithm);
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

    @FunctionalInterface
    interface GridPrompt {
        String choose(String error, Grid grid) throws IOException;
    }

    private static int solve(String[] args, RegionSelector selector, GridPrompt gridPrompt) throws IOException {
        if (args.length < 2) {
            throw new IllegalArgumentException(
                    "solve expects a project or dataset folder, an optional reference-image path or 'choose', "
                            + "and optional -gif, -no-flip, -min-score, -min-margin, -algorithm, -color-check, "
                            + "-puzzle-pieces, -grid, and -force options");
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
                referencePath, gif, allowFlipped, minimumScore, minimumMargin, algorithm, parsed.colorCheck(),
                parsed.gridHint());
        Path input = Path.of(args[1]).toAbsolutePath().normalize();
        boolean image = Files.isRegularFile(input);
        Path photo = image ? input : null;
        if (image) {
            Path fileName = input.getFileName();
            if (fileName == null) {
                throw new IOException("Image path has no file name: " + input);
            }
            Path project = input.resolveSibling(fileName + ".jigsaw");
            ProjectLayout.openOrCreate(project, "photo");
            System.out.println("Image project: " + project);
            Integer count = options.gridHint() == null ? null : options.gridHint().pieceCount();
            RegionSelector imageSelector = count == null ? selector : withKnownCount(selector, count);
            annotate(force
                    ? new String[]{"annotate", input.toString(), project.toString(), "-force"}
                    : new String[]{"annotate", input.toString(), project.toString()}, imageSelector);
            input = project;
        }
        Path dataset = ProjectLayout.solveDirectory(input);
        CliProgress progress = new CliProgress(System.out);
        JigsawImageService service = new JigsawImageService(System.out::println, progress::start);
        if (image) {
            options = prepareImageGrid(service, photo, dataset, options, force, gridPrompt);
        }
        SolveResult result;
        boolean success = false;
        try {
            result = service.solve(dataset, options, force);
            success = true;
        } finally {
            progress.finish(success);
        }
        System.out.printf("Board-slot suggestions: %d. Report: %s%nSuggestion animation: %s%n",
                result.suggestionCount(), result.matchReport(), result.animation());
        return 0;
    }

    private static SolveOptions prepareImageGrid(JigsawImageService service, Path photo, Path dataset,
            SolveOptions options, boolean force, GridPrompt gridPrompt) throws IOException {
        if (options.gridHint() != null && options.gridHint().rows() != null) {
            reannotateWithGridIfNeeded(service, photo, dataset, options, force);
        } else {
            var readiness = new JigsawImageService().inspectReadiness(dataset, options);
            var grid = readiness.grid();
            Integer count = options.gridHint() == null ? null : options.gridHint().pieceCount();
            if (grid != null && grid.provenance() != GridProvenance.EXACT
                    && (count == null || count == grid.totalPieces())
                    && readiness.issues().stream().anyMatch(issue -> issue.code() == IssueCode.UNRELIABLE_GRID)) {
                String error = null;
                GridHint dimensions;
                while (true) {
                    String entered = gridPrompt.choose(error, grid);
                    if (entered.equals("estimate")) {
                        dimensions = new GridHint(count, null, null, true);
                        System.out.printf("Warning: using unverified grid estimate %dx%d; results may be incorrect.%n",
                                grid.rows(), grid.columns());
                        break;
                    }
                    try {
                        dimensions = parseGridDimensions(entered);
                        break;
                    } catch (IllegalArgumentException exception) {
                        error = exception.getMessage();
                    }
                }
                GridHint hint = dimensions.useEstimate()
                        ? dimensions
                        : new GridHint(count, dimensions.rows(), dimensions.columns());
                options = new SolveOptions(options.referenceImage(), options.gif(), options.allowFlipped(),
                        options.minimumScore(), options.minimumMargin(), options.algorithm(), options.colorCheck(),
                        hint);
                if (!hint.useEstimate()) {
                    reannotateWithGridIfNeeded(service, photo, dataset, options, force);
                }
            }
        }
        return options;
    }

    private static void reannotateWithGridIfNeeded(JigsawImageService service, Path photo, Path dataset,
            SolveOptions options, boolean force) throws IOException {
        GridHint hint = options.gridHint();
        var savedGrid = service.inspectReadiness(dataset, options).grid();
        if (savedGrid == null || savedGrid.rows() != hint.rows() || savedGrid.columns() != hint.columns()) {
            System.out.printf("Reprocessing annotation with the supplied %dx%d grid.%n", hint.rows(), hint.columns());
            service.annotateSavedWithGrid(photo, dataset, force, hint.rows(), hint.columns());
        }
    }

    private static RegionSelector withKnownCount(RegionSelector selector, int count) {
        return new RegionSelector() {
            @Override
            public JigsawImageService.AnnotationRegions select(JigsawImageService.AnnotationPreview preview,
                    java.util.Optional<JigsawImageService.AnnotationRegions> previous) throws IOException {
                return selector.select(preview, previous);
            }

            @Override
            public boolean requiresPuzzlePieceCountConfirmation() {
                return true;
            }

            @Override
            public Integer confirmPuzzlePieceCount(Integer previousCount) {
                return count;
            }
        };
    }

    private record SolveArguments(String referenceArgument, boolean gif, boolean allowFlipped, boolean force,
            double minimumScore, double minimumMargin, boolean minimumScoreSpecified,
            boolean minimumMarginSpecified, SolveAlgorithm algorithm, boolean colorCheck, GridHint gridHint) {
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
        boolean colorCheck = false;
        GridHintParser hints = new GridHintParser();
        for (int index = 2; index < args.length; index++) {
            if (args[index].equals("-gif")) {
                gif = enableSolveFlag(gif, "-gif");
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
                force = enableSolveFlag(force, "-force");
                continue;
            }
            if (args[index].equals("-color-check")) {
                colorCheck = enableSolveFlag(colorCheck, "-color-check");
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
                    throw new IllegalArgumentException(
                            "-algorithm requires a solver name; see help for available algorithms");
                }
                algorithm = SolveAlgorithm.fromCliName(args[index]);
                algorithmSpecified = true;
                continue;
            }
            if (args[index].equals("-puzzle-pieces") || args[index].equals("-grid")) {
                index = hints.consume(args, index, "solve");
                continue;
            }
            referenceArgument = parseSolveReference(args[index], referenceArgument);
        }

        return new SolveArguments(referenceArgument, gif, allowFlipped, force, minimumScore, minimumMargin,
                minimumScoreSpecified, minimumMarginSpecified, algorithm, colorCheck, hints.result());
    }

    private static boolean enableSolveFlag(boolean enabled, String option) {
        if (enabled) {
            throw new IllegalArgumentException("solve accepts " + option + " only once");
        }
        return true;
    }

    static final class GridHintParser {
        private Integer pieceCount;
        private GridHint dimensions;

        int consume(String[] args, int index, String command) {
            String option = args[index];
            boolean count = option.equals("-puzzle-pieces");
            if ((count && pieceCount != null) || (!count && dimensions != null)) {
                throw new IllegalArgumentException(command + " accepts " + option + " only once");
            }
            if (++index >= args.length) {
                throw new IllegalArgumentException(
                        option + (count ? " requires a positive integer" : " requires ROWSxCOLUMNS"));
            }
            if (count) {
                pieceCount = parsePuzzleCount(args[index]);
            } else {
                dimensions = parseGridDimensions(args[index]);
            }
            return index;
        }

        GridHint result() {
            return pieceCount == null && dimensions == null
                    ? null
                    : new GridHint(pieceCount, dimensions == null ? null : dimensions.rows(),
                            dimensions == null ? null : dimensions.columns());
        }
    }

    private static int parsePuzzleCount(String value) {
        try {
            int count = Integer.parseInt(value);
            if (count > 0) {
                return count;
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("-puzzle-pieces requires a positive integer", exception);
        }
        throw new IllegalArgumentException("-puzzle-pieces requires a positive integer");
    }

    private static GridHint parseGridDimensions(String value) {
        String[] dimensions = value.split("[xX]", -1);
        if (dimensions.length != 2) {
            throw new IllegalArgumentException("-grid requires ROWSxCOLUMNS");
        }
        try {
            return new GridHint(null, Integer.valueOf(dimensions[0]), Integer.valueOf(dimensions[1]));
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("-grid requires ROWSxCOLUMNS", exception);
        }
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
        System.err.println(
                """
                        Usage:
                          java -jar jigsaw-solver.jar --version
                          java -jar jigsaw-solver.jar help
                          java -jar jigsaw-solver.jar <image>
                            Annotate and solve the image using the default options.
                          java -jar jigsaw-solver.jar annotate <photo> [output-folder] [-silent] [-force]
                            [-annotation-algorithm grabcut|auto|threshold]
                            [-board-annotation-algorithm table|threshold|shadow|reference|none]
                            [-board-outline-algorithm standard|interlock-photo]
                            Select image regions, detect pieces, and save polygons, cutouts, and rectified images.
                            The reference artwork selection can be skipped.
                            -silent reuses saved regions from annotations.json without opening selection windows.
                            -annotation-algorithm selects the detector (default: grabcut).
                            -board-annotation-algorithm finds loose pieces inside the puzzle (default: table).
                            -board-outline-algorithm interlock-photo writes an experimental preview only.
                          java -jar jigsaw-solver.jar solve <image|project|dataset> [reference-image|choose] [-gif] [-no-flip]
                            [-min-score 0..1] [-min-margin 0..1] [-algorithm <name>] [-color-check] [-force]
                            [-puzzle-pieces <count>] [-grid <rows>x<columns>]
                            Assemble pieces and create an MP4 of unconfirmed suggestions.
                            Image input opens annotation selections, saves a project beside the image, then solves.
                            An inferred grid prompts for known dimensions or explicit use of the unverified estimate.
                            -force reprocesses both annotation and solve for image input.
                            -gif creates a GIF instead of an MP4.
                            -no-flip, -min-score, and -min-margin are accepted for compatibility but ignored.
                            -algorithm selects the solver (default: best-buddy); zolver variants require an unstarted puzzle.
                            -color-check measures artwork after solving; it never changes placements.
                            -puzzle-pieces checks the known total; -grid confirms board-image rows and columns.
                            Inferred grids require matching dimensions; neither hint repairs a saved grid.
                            Names: zolver, zolver-elastic, puzzlesolver, best-buddy, best-buddy-elastic, loop-constraints, genetic.
                            The contour assemblers support unstarted and partially assembled puzzles; existing pieces remain fixed.
                          java -jar jigsaw-solver.jar evaluate puzzle|scene|annotation [output-directory]
                            [-algorithm <name>] [-repeat 1..10] [-json]
                            [-white | -image <path>] [-pieces <count>] [-seed <integer>] [-completion 0..100] [-cut <style>]
                            [-megapixels <0.1..48>] (scene or annotation)
                            [-annotation-algorithm grabcut|auto|threshold] (scene or annotation)
                            [-board-annotation-algorithm table|threshold|shadow|reference|none] (scene or annotation)
                            [-board-outline-algorithm standard|interlock-photo] (annotation only)
                            [-puzzle-pieces <count>] [-grid <rows>x<columns>] (scene solver only)
                            [-arrangement spaced|touching|clustered] (scene or annotation)
                            [-board-pieces|-no-board-pieces] (scene or annotation; default: board pieces)
                            [-reference-sheet] (scene or annotation; same as -reference poster)
                            [-reference random|box|poster] [-manufacturer <name>] (scene or annotation)
                            Generate one input and evaluate its solvers or annotations.
                            puzzle solves the clean generated board and pieces.
                            scene renders the photo, annotates it using its known regions, then solves what was detected.
                            Scene grid hints are explicit inputs, not inferred from generated truth.
                            annotation scores scene annotation only; it does not run solvers.
                            -algorithm and -repeat apply only to puzzle and scene.
                            Defaults: -pieces 300 and -completion 80; other options are as for generate.
                            zolver and zolver-elastic need an empty board, so they only run with -completion 0.
                            The output directory keeps the generated files; without it they are deleted.
                          java -jar jigsaw-solver.jar evaluate stages <scene-ground-truth.json> <annotations.json>
                            [-stage <name>]... [-json]
                            Re-score saved scene annotation stages independently; no production outputs are changed.
                          java -jar jigsaw-solver.jar evaluate splitters <scene-ground-truth.json> <annotations.json>
                            [-json]
                            Compare unsplit, color watershed and distance partition on identical oracle components.
                          java -jar jigsaw-solver.jar evaluate annotation-suite <output-directory>
                            [-white | -image <path>] [-pieces <count>] [-seed <integer>] [-completion 0..99]
                            [-megapixels <0.1..48>] [-annotation-algorithm grabcut|auto|threshold]
                            [-board-annotation-algorithm table|threshold|shadow|reference|none]
                            [-board-outline-algorithm standard|interlock-photo]
                            [-board-pieces|-no-board-pieces] [-json]
                            Run 18 scenes: three seeds, three cut styles, spaced/touching; third seed is held out.
                          java -jar jigsaw-solver.jar evaluate annotation-search <new-output-directory>
                            -seed <integer> -count <1..1000> [annotation options] [-json]
                            Rank consecutive synthetic scenes by detection quality and retain every case.
                          java -jar jigsaw-solver.jar evaluate outline-search <new-output-directory>
                            (-seeds <n,n,...> | -seed <n> [-count <1..1000>] | -count <1..1000>)
                            [scene and annotation options] [-json]
                            Compare standard and experimental outlines on the same scenes. With -count alone,
                            generate random seeds; with -seed and -count, use a consecutive range.
                          java -jar jigsaw-solver.jar generate puzzle|scene <output-directory> [-white | -image <path>]
                            [-pieces <count>] [-seed <integer>] [-completion 0..100] [-cut <style>]
                            [-megapixels <0.1..48>]
                            [-annotation-algorithm grabcut|auto|threshold] (scene only)
                            [-board-annotation-algorithm table|threshold|shadow|reference|none] (scene only)
                            [-board-outline-algorithm standard|interlock-photo] (scene only)
                            [-arrangement spaced|touching|clustered] (scene only)
                            [-board-pieces|-no-board-pieces] (scene only; by default some loose pieces lie
                              inside the unfinished puzzle)
                            [-reference-sheet] (scene only; same as -reference poster)
                            [-reference random|box|poster] (scene only; printed box or flat poster)
                            [-manufacturer <name>] (scene only; random (default), ravensburger, clementoni,
                              educa, trefl, schmidt, heye, eurographics, castorland, jumbo, buffalo-games,
                              ceaco, masterpieces, galison, pomegranate, eeboo, cobble-hill, springbok,
                              white-mountain, new-york-puzzle-company)
                            Generate a seeded, solve-ready partial puzzle with transparent pieces and ground truth.
                            The scene form also draws an angled scene and annotates it using its known regions,
                            so the output folder can be solved like any annotate output. The exact puzzle and
                            scene ground truth are kept in <output-directory>/generated; detected results are in
                            <output-directory>/detected. Solve the project or either dataset explicitly.
                            Without -white or -image, use a public-domain painting from Rijksmuseum.
                            -artwork-source rijksmuseum|met selects the provider (default rijksmuseum).
                            No automatic provider fallback or upscaling; cannot combine with -white/-image.
                            -pieces requests an approximate piece count (default: 1000); the grid is near-square,
                              or follows the shape of the -image picture.
                            -completion sets the percent of placed pieces; 0 starts with an empty board.
                            -cut selects random (default), classic, jittered-grid, or rounded. A scene with a
                              random cut uses the cut of its manufacturer.
                            -megapixels sets the scene photo resolution (default: 12; scene only).
                            Random selection is seeded.
                          Annotate and solve reuse unchanged results unless -force is specified.

                        Workflow:
                          annotate photo.jpg puzzle-data
                          solve puzzle-data
                        """);
    }
}
