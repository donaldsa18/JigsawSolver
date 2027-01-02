package com.jigsaw.solver.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation;
import com.jigsaw.solver.image.SyntheticPuzzle;

import edu.umd.cs.findbugs.annotations.NonNull;

/** Reproducible, bounded search for low-quality synthetic annotations. */
final class AnnotationSearchEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_COUNT = 1000;
    private static final Set<String> VALUE_OPTIONS = Set.of("-image", "-pieces", "-seed", "-completion", "-cut",
            "-megapixels", "-annotation-algorithm", "-board-annotation-algorithm", "-board-outline-algorithm",
            "-arrangement", "-reference",
            "-manufacturer", "-artwork-source", "-repeat", "-algorithm");

    record Settings(long startSeed, int count, List<String> options) {
    }

    record Metrics(int expectedPieces, int detectedPieces, int matchedPieces, int missedPieces, int extraDetections,
            double objectF1, Double precision, Double recall, Double matchedIoU, Double boundaryF1) {
    }

    record Case(long seed, String cut, String annotationMethod, Metrics metrics, String sceneImage,
            String annotationDirectory, String groundTruth, List<String> replayArguments) {
    }

    record Failure(long seed, String stage, String error, String projectDirectory, List<String> replayArguments) {
    }

    record Report(Settings settings, List<Case> ranked, List<Failure> failures, List<String> limitations) {
    }

    private record SearchArguments(EvaluateCommand.Arguments arguments, Settings settings) {
    }

    private AnnotationSearchEvaluation() {
    }

    private static SearchArguments parse(String[] args) {
        if (args.length < 3 || args[2].startsWith("-")) {
            throw new IllegalArgumentException("annotation-search requires a new output directory");
        }
        List<String> individual = new ArrayList<>(List.of("evaluate", "annotation", args[2]));
        List<String> replayOptions = new ArrayList<>();
        Integer count = null;
        boolean seedSpecified = false;
        for (int i = 3; i < args.length; i++) {
            String option = args[i];
            if ("-count".equals(option)) {
                if (count != null || ++i >= args.length) {
                    throw new IllegalArgumentException("annotation-search accepts one -count value from 1 to 1000");
                }
                try {
                    count = Integer.valueOf(args[i]);
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException("-count must be an integer from 1 to 1000", exception);
                }
            } else {
                individual.add(option);
                if (!"-seed".equals(option) && !"-json".equals(option)) {
                    replayOptions.add(option);
                }
                if (VALUE_OPTIONS.contains(option) && i + 1 < args.length) {
                    String value = args[++i];
                    individual.add(value);
                    if ("-seed".equals(option)) {
                        seedSpecified = true;
                    } else {
                        replayOptions.add("-image".equals(option)
                                ? Path.of(value).toAbsolutePath().normalize().toString()
                                : value);
                    }
                }
            }
        }
        if (!seedSpecified || count == null || count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("annotation-search requires -seed and -count from 1 to 1000");
        }
        var arguments = EvaluateCommand.parse(individual.toArray(String[]::new));
        long start = arguments.generate().options().seed();
        if (start > Long.MAX_VALUE - (count - 1L)) {
            throw new IllegalArgumentException("annotation-search seed range overflows");
        }
        return new SearchArguments(arguments, new Settings(start, count, List.copyOf(replayOptions)));
    }

    static int run(String[] args, JigsawSolverCli.ArtworkDownloader downloader) throws IOException {
        var parsed = parse(args);
        var arguments = parsed.arguments();
        var settings = parsed.settings();
        var replayOptions = settings.options();
        Path output = arguments.folder().toAbsolutePath().normalize();
        if (Files.exists(output)) {
            throw new IOException("annotation-search output already exists: " + output);
        }
        Path parent = output.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.createDirectory(output);
        PrintStream log = arguments.settings().json() ? System.err : System.out;
        List<Case> cases = new ArrayList<>();
        List<Failure> failures = new ArrayList<>();
        var base = arguments.generate().options();
        for (int index = 0; index < settings.count(); index++) {
            long seed = settings.startSeed() + index;
            Path directory = output.resolve("seed-" + seed);
            List<String> replay = new ArrayList<>(List.of("evaluate", "annotation", "<new-output-directory>"));
            replay.addAll(replayOptions);
            replay.add("-seed");
            replay.add(Long.toString(seed));
            replay = List.copyOf(replay);
            var generate = getGenerate(base, seed, arguments);
            String[] stage = {"generation"};
            try {
                ProjectLayout project = ProjectLayout.openOrCreate(directory, "scene");
                JigsawSolverCli.generateDataset(project.generated(), generate, downloader, log);
                var report = AnnotationEvaluation.evaluate(project.generated(), project.detected(), true,
                        arguments.settings().annotationAlgorithm(), arguments.settings().boardAlgorithm(),
                        arguments.generate().boardOutlineAlgorithm(),
                        phase -> stage[0] = phase.name().toLowerCase(Locale.ROOT));
                if (AnnotationEvaluation.failed(report)) {
                    String errors = report.pipeline().stages().stream()
                            .filter(item -> item.status() == AnnotationPipelineEvaluation.Status.FAILED)
                            .map(item -> item.stage() + ": " + item.error()).toList().toString();
                    failures.add(new Failure(seed, "scoring", errors, directory.toString(), replay));
                    log.println("Failed seed " + seed + " during scoring: " + errors);
                } else {
                    var detection = report.detection();
                    var m = detection.metrics();
                    Metrics metrics = metrics(m.expectedPieces(), m.detectedPieces(), m.matchedPieces(),
                            m.precision(), m.recall(), m.meanMatchedIntersectionOverUnion(), detection.boundaryF1());
                    cases.add(new Case(seed, report.cutStyle().cliName(), report.annotationMethod(), metrics,
                            report.sceneImage(), report.annotationDirectory(), report.groundTruth(), replay));
                }
            } catch (IOException | IllegalArgumentException | IllegalStateException exception) {
                failures.add(new Failure(seed, stage[0], exception.toString(), directory.toString(), replay));
                log.println("Failed seed " + seed + " during " + stage[0] + ": " + exception);
            }
            JSON.writerWithDefaultPrettyPrinter().writeValue(output.resolve("annotation-search.json").toFile(),
                    report(settings, cases, failures));
        }
        Report report = report(settings, cases, failures);
        if (arguments.settings().json()) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            log.println("Scene options: " + settings.options() + " (unspecified options use annotation defaults)");
            for (Case item : report.ranked()) {
                log.printf(Locale.ROOT,
                        "Seed %d (%s, %s): object F1 %.3f, missed %d, extra %d, precision %s, recall %s, "
                                + "matched IoU %s, boundary F1 %s%n",
                        item.seed(), item.cut(), item.annotationMethod(), item.metrics().objectF1(),
                        item.metrics().missedPieces(), item.metrics().extraDetections(), item.metrics().precision(),
                        item.metrics().recall(), item.metrics().matchedIoU(), item.metrics().boundaryF1());
            }
            log.println("Ranked " + cases.size() + " cases; " + failures.size() + " failures. Report: "
                    + output.resolve("annotation-search.json"));
        }
        return failures.isEmpty() ? 0 : 1;
    }

    @NonNull
    private static JigsawSolverCli.GenerateArguments getGenerate(SyntheticPuzzle.Options base, long seed,
            EvaluateCommand.Arguments arguments) {
        var options = new SyntheticPuzzle.Options(base.rows(), base.columns(), seed, base.image(),
                base.completionPercentage(), true, base.cutStyle(), base.sceneMegapixels(),
                base.sceneArrangement(), base.boardPieces(), base.referenceStyle(), base.manufacturer());
        var generate = new JigsawSolverCli.GenerateArguments(options, arguments.generate().white(),
                arguments.settings().annotationAlgorithm(), arguments.settings().boardAlgorithm(),
                arguments.generate().artworkProvider());
        return generate;
    }

    static Metrics metrics(int expected, int detected, int matched, Double precision, Double recall,
            Double matchedIoU, Double boundaryF1) {
        long total = (long) expected + detected;
        double objectF1 = total == 0 ? 1.0 : 2.0 * matched / total;
        return new Metrics(expected, detected, matched, expected - matched, detected - matched, objectF1,
                precision, recall, matchedIoU, boundaryF1);
    }

    static Report report(Settings settings, List<Case> cases, List<Failure> failures) {
        List<Case> ranked = cases.stream().sorted(Comparator.comparingDouble((Case item) -> item.metrics().objectF1())
                .thenComparingLong(Case::seed)).toList();
        return new Report(settings, ranked, List.copyOf(failures), List.of(
                "Object F1 ranks detection matches (IoU >= 0.5); both empty sets score 1.",
                "Matched IoU and boundary F1 describe matched pieces only; misses and extras are separate.",
                "Known scene regions are supplied; region selection is not evaluated.",
                "Synthetic scenes have limited camera, lighting, texture and occlusion models and do not establish "
                        + "real-photo accuracy."));
    }
}
