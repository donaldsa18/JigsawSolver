package com.jigsaw.solver.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

/** Fixed scene matrix, with the third seed reserved for checking a tuning change. */
final class AnnotationSuiteEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();

    private AnnotationSuiteEvaluation() {
    }

    record Case(long seed, String partition, SyntheticPuzzle.CutStyle cut, SyntheticPuzzle.SceneArrangement arrangement,
            AnnotationEvaluation.Report report, String error) {
    }

    record Report(List<Case> cases, List<String> limitations) {
        Report {
            cases = List.copyOf(cases);
            limitations = List.copyOf(limitations);
        }
    }

    static int run(String[] args, JigsawSolverCli.ArtworkDownloader downloader) throws IOException {
        String[] individual = args.clone();
        individual[1] = "annotation";
        var arguments = EvaluateCommand.parse(individual);
        if (arguments.folder() == null) {
            throw new IllegalArgumentException("evaluate annotation-suite requires an output directory");
        }
        if (arguments.generate().options().sceneArrangement() != SyntheticPuzzle.SceneArrangement.SPACED
                || arguments.generate().options().cutStyle() != SyntheticPuzzle.CutStyle.RANDOM) {
            throw new IllegalArgumentException(
                    "annotation-suite varies cut and arrangement itself; omit -cut and -arrangement");
        }
        Path output = arguments.folder().toAbsolutePath().normalize();
        if (Files.exists(output) && !Files.isRegularFile(output.resolve("annotation-suite.json"))) {
            throw new IOException("Existing output is not an annotation suite: " + output);
        }
        Files.createDirectories(output);
        PrintStream log = arguments.settings().json() ? System.err : System.out;
        List<Case> cases = new ArrayList<>();
        var base = arguments.generate().options();
        for (int seedIndex = 0; seedIndex < 3; seedIndex++) {
            long seed = Math.addExact(base.seed(), seedIndex);
            String partition = seedIndex == 2 ? "holdout" : "tuning";
            for (var cut : List.of(SyntheticPuzzle.CutStyle.CLASSIC, SyntheticPuzzle.CutStyle.JITTERED_GRID,
                    SyntheticPuzzle.CutStyle.ROUNDED)) {
                for (var arrangement : List.of(SyntheticPuzzle.SceneArrangement.SPACED,
                        SyntheticPuzzle.SceneArrangement.TOUCHING)) {
                    Path directory = output.resolve(seedIndex + "-" + cut.cliName() + "-" + arrangement.cliName());
                    var options = new SyntheticPuzzle.Options(base.rows(), base.columns(), seed, base.image(),
                            base.completionPercentage(), true, cut, base.sceneMegapixels(), arrangement,
                            base.boardPieces(), base.referenceStyle(), base.manufacturer());
                    var generate = new JigsawSolverCli.GenerateArguments(options, arguments.generate().white(),
                            arguments.settings().annotationAlgorithm(), arguments.settings().boardAlgorithm(),
                            arguments.generate().artworkProvider());
                    AnnotationEvaluation.Report report = null;
                    String error = null;
                    try {
                        ProjectLayout project = ProjectLayout.openOrCreate(directory, "scene");
                        JigsawSolverCli.generateDataset(project.generated(), generate, downloader, log);
                        report = AnnotationEvaluation.evaluate(project.generated(), project.detected(), true,
                                arguments.settings().annotationAlgorithm(), arguments.settings().boardAlgorithm(),
                                arguments.generate().boardOutlineAlgorithm(), phase -> {
                                });
                    } catch (IOException exception) {
                        error = exception.toString();
                        log.println("Failed suite case " + directory.getFileName() + ": " + error);
                    }
                    cases.add(new Case(seed, partition, cut, arrangement, report, error));
                    // Persist completed cases so a later interrupted run remains inspectable.
                    JSON.writerWithDefaultPrettyPrinter().writeValue(output.resolve("annotation-suite.json").toFile(),
                            new Report(cases, limitations()));
                }
            }
        }
        var report = new Report(cases, limitations());
        if (arguments.settings().json()) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            for (Case item : cases) {
                log.println(item.seed() + " " + item.partition() + " " + item.cut().cliName() + " "
                        + item.arrangement().cliName() + ": " + (item.error() != null
                                ? item.error()
                                : "precision=" + item.report().detection().metrics().precision()
                                        + " recall=" + item.report().detection().metrics().recall()));
            }
            log.println("Suite report: " + output.resolve("annotation-suite.json"));
        }
        return cases.stream().anyMatch(item -> item.error() != null || AnnotationEvaluation.failed(item.report()))
                ? 1
                : 0;
    }

    private static List<String> limitations() {
        return List.of("Three consecutive seeds, three cut styles and both spaced and touching layouts.",
                "First two seeds are tuning cases; the third is a held-out check, not a representative real-photo set.",
                "Repeat at different piece counts, completion percentages, resolutions and supplied artworks.",
                "No combined success score or unmeasured real-world accuracy is claimed.");
    }
}
