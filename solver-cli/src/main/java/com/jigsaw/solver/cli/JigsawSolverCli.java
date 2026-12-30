package com.jigsaw.solver.cli;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationResult;
import com.jigsaw.solver.image.JigsawImageService.PieceSize;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;
import com.jigsaw.solver.image.JigsawImageService.SolveResult;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;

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
            case "annotate" -> annotate(args);
            default -> throw new IllegalArgumentException("Unknown command: " + args[0]);
        };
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

        long[] started = {0};
        JigsawImageService service = new JigsawImageService(message -> {
            if (message.startsWith("Using saved selections;")
                    || message.startsWith("Selections submitted;")) {
                started[0] = System.nanoTime();
            }
            System.out.println(message);
            System.out.flush();
        });
        AnnotationResult result = silent
                ? service.annotateSaved(photoPath, outputDirectory, force)
                : service.annotate(photoPath, outputDirectory, new DesktopRegionSelector(), force);
        String estimate = result.estimatedPieceSize()
                .map(JigsawSolverCli::formatPieceSize)
                .orElse("unknown");
        System.out.printf("Detected %d loose-piece candidates (estimated size: %s). Review %s%n",
                result.pieceCandidateCount(), estimate, result.previewPath());
        printElapsed(started[0]);
        return 0;
    }

    private static String formatPieceSize(PieceSize size) {
        return size.width() + "x" + size.height() + " rectified pixels";
    }

    private static int solve(String[] args) throws IOException {
        if (args.length < 2 || args.length > 10) {
            throw new IllegalArgumentException(
                    "solve expects an annotation folder, an optional reference-image path or 'choose', "
                            + "and optional -gif, -no-flip, -min-score, -min-margin, and -force options");
        }
        String referenceArgument = null;
        boolean gif = false;
        boolean allowFlipped = true;
        boolean force = false;
        double minimumScore = SolveOptions.DEFAULT_MINIMUM_SCORE;
        double minimumMargin = SolveOptions.DEFAULT_MINIMUM_MARGIN;
        boolean minimumScoreSpecified = false;
        boolean minimumMarginSpecified = false;
        for (int index = 2; index < args.length; index++) {
            if (args[index].equals("-gif")) {
                if (gif) {
                    throw new IllegalArgumentException("solve accepts -gif only once");
                }
                gif = true;
            } else if (args[index].equals("-no-flip")) {
                if (!allowFlipped) {
                    throw new IllegalArgumentException("solve accepts -no-flip only once");
                }
                allowFlipped = false;
            } else if (args[index].equals("-force")) {
                if (force) {
                    throw new IllegalArgumentException("solve accepts -force only once");
                }
                force = true;
            } else if (args[index].equals("-min-score")) {
                if (minimumScoreSpecified) {
                    throw new IllegalArgumentException("solve accepts -min-score only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-min-score requires a value between 0 and 1");
                }
                minimumScore = parseThreshold(args[index], "-min-score");
                minimumScoreSpecified = true;
            } else if (args[index].equals("-min-margin")) {
                if (minimumMarginSpecified) {
                    throw new IllegalArgumentException("solve accepts -min-margin only once");
                }
                if (++index >= args.length) {
                    throw new IllegalArgumentException("-min-margin requires a value between 0 and 1");
                }
                minimumMargin = parseThreshold(args[index], "-min-margin");
                minimumMarginSpecified = true;
            } else if (args[index].startsWith("-")) {
                throw new IllegalArgumentException("Unknown solve option: " + args[index]);
            } else if (referenceArgument != null) {
                throw new IllegalArgumentException("solve accepts only one reference image");
            } else {
                referenceArgument = args[index];
            }
        }

        Path referencePath = referenceArgument == null
                ? null
                : "choose".equalsIgnoreCase(referenceArgument)
                        ? ReferenceImageChooser.choose()
                        : Path.of(referenceArgument);
        SolveOptions options = new SolveOptions(
                referencePath, gif, allowFlipped, minimumScore, minimumMargin);
        long started = System.nanoTime();
        SolveResult result = new JigsawImageService(System.out::println)
                .solve(Path.of(args[1]), options, force);
        System.out.printf("Board-slot suggestions: %d. Report: %s%nSuggestion animation: %s%n",
                result.suggestionCount(), result.matchReport(), result.animation());
        printElapsed(started);
        return 0;
    }

    private static double parseThreshold(String value, String optionName) {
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

    private static void printElapsed(long startedNanos) {
        double seconds = (System.nanoTime() - startedNanos) / 1e9;
        long minutes = (long) seconds / 60;
        System.out.println("Finished in " + (minutes > 0 ? minutes + "m " : "")
                + String.format(Locale.ROOT, "%.1fs", seconds - minutes * 60));
    }

    private static void printUsage() {
        System.err.println("""
                Usage:
                  java -jar jigsaw-solver.jar help
                  java -jar jigsaw-solver.jar annotate <photo> [output-folder] [-silent] [-force]
                    Select image regions, detect pieces, and save polygons, cutouts, and rectified images.
                    -silent reuses saved regions from annotations.json without opening selection windows.
                  java -jar jigsaw-solver.jar solve <annotation-folder> [reference-image|choose] [-gif] [-no-flip]
                    [-min-score 0..1] [-min-margin 0..1] [-force]
                    Rank board-slot candidates and create an MP4 of unconfirmed suggestions.
                    -gif creates a GIF instead of an MP4.
                    -no-flip disables face-down piece matching.
                    -min-score and -min-margin set provisional abstention thresholds (defaults: 0.55 and 0.01).
                  Both commands reuse unchanged results unless -force is specified.

                Workflow:
                  annotate photo.jpg puzzle-data
                  solve puzzle-data
                """);
    }
}
