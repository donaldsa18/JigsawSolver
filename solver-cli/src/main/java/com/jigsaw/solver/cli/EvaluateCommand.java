package com.jigsaw.solver.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.jigsaw.solver.image.JigsawImageService.AnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.BoardAnnotationAlgorithm;
import com.jigsaw.solver.image.JigsawImageService.GridHint;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;

/** Generates an input and evaluates either its annotation or its solvers. */
final class EvaluateCommand {
    static final int DEFAULT_PIECES = 300;
    static final int DEFAULT_COMPLETION = 80;

    record Settings(int repetitions, boolean json, SolveAlgorithm only, AnnotationAlgorithm annotationAlgorithm,
            BoardAnnotationAlgorithm boardAlgorithm, GridHint gridHint) {
        Settings(int repetitions, boolean json, SolveAlgorithm only) {
            this(repetitions, json, only, AnnotationAlgorithm.GRABCUT, BoardAnnotationAlgorithm.DEFAULT, null);
        }
    }

    record Arguments(boolean scene, boolean annotation, Path folder, Settings settings,
            JigsawSolverCli.GenerateArguments generate) {
    }

    private EvaluateCommand() {
    }

    static int run(String[] args, JigsawSolverCli.ArtworkDownloader downloader) throws IOException {
        if (args.length >= 2 && ("stages".equals(args[1]) || "splitters".equals(args[1]))) {
            return AnnotationStageEvaluation.run(args);
        }
        if (args.length >= 2 && "annotation-suite".equals(args[1])) {
            return AnnotationSuiteEvaluation.run(args, downloader);
        }
        if (args.length >= 2 && "annotation-search".equals(args[1])) {
            return AnnotationSearchEvaluation.run(args, downloader);
        }
        if (args.length >= 2 && "outline-search".equals(args[1])) {
            return OutlineSearchEvaluation.run(args, downloader);
        }
        Arguments arguments = parse(args);
        boolean keep = arguments.folder() != null;
        Path temporary = keep ? null : Files.createTempDirectory("jigsaw-evaluate");
        // The generator only writes to a new directory or an earlier puzzle.
        Path folder = keep ? arguments.folder() : temporary.resolve("puzzle");
        // Progress must not corrupt the JSON report on standard output.
        PrintStream log = arguments.settings().json() ? System.err : System.out;
        try {
            if (keep) {
                log.println("Keeping the generated files in " + folder.toAbsolutePath());
            }
            ProjectLayout project = ProjectLayout.openOrCreate(folder, arguments.scene() ? "scene" : "puzzle");
            if (!arguments.scene()) {
                JigsawSolverCli.generateDataset(project.generated(), arguments.generate(), downloader, log);
                return GeneratedSolveEvaluation.run(project.generated(), arguments.settings());
            }
            JigsawSolverCli.generateDataset(project.generated(), arguments.generate(), downloader, log);
            if (arguments.annotation()) {
                return AnnotationEvaluation.run(project.generated(), project.detected(), arguments.settings().json(),
                        keep,
                        arguments.settings().annotationAlgorithm(), arguments.settings().boardAlgorithm(),
                        arguments.generate().boardOutlineAlgorithm());
            }
            return SceneSolveEvaluation.run(project.generated(), project.detected(), arguments.settings());
        } finally {
            if (!keep) {
                JigsawSolverCli.deleteRecursively(temporary);
            }
        }
    }

    static Arguments parse(String[] args) {
        if (args.length < 2 || !(args[1].equals("puzzle") || args[1].equals("scene")
                || args[1].equals("annotation"))) {
            throw new IllegalArgumentException("evaluate expects puzzle, scene, or annotation");
        }
        boolean annotation = args[1].equals("annotation");
        boolean scene = !args[1].equals("puzzle");
        int index = 2;
        Path folder = null;
        if (args.length > index && !args[index].startsWith("-")) {
            folder = Path.of(args[index++]);
        }
        int repetitions = 0;
        boolean json = false;
        SolveAlgorithm only = null;
        var hints = new JigsawSolverCli.GridHintParser();
        List<String> generateOptions = new ArrayList<>();
        for (; index < args.length; index++) {
            switch (args[index]) {
                case "-repeat" -> {
                    if (annotation) {
                        throw new IllegalArgumentException("-repeat applies only to solver evaluation");
                    }
                    if (repetitions != 0 || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate accepts one -repeat value from 1 to 10");
                    }
                    repetitions = parseRepetitions(args[index]);
                }
                case "-json" -> {
                    if (json) {
                        throw new IllegalArgumentException("evaluate accepts -json only once");
                    }
                    json = true;
                }
                case "-algorithm" -> {
                    if (annotation) {
                        throw new IllegalArgumentException("-algorithm applies only to solver evaluation");
                    }
                    if (only != null || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate accepts one -algorithm name");
                    }
                    only = SolveAlgorithm.fromCliName(args[index]);
                }
                case "-grid", "-puzzle-pieces" -> {
                    if (!scene || annotation) {
                        throw new IllegalArgumentException(args[index] + " applies only to scene solver evaluation");
                    }
                    index = hints.consume(args, index, "evaluate");
                }
                default -> generateOptions.add(args[index]);
            }
        }
        var generate = JigsawSolverCli.parseGenerateOptions("evaluate",
                generateOptions.toArray(String[]::new), DEFAULT_PIECES, DEFAULT_COMPLETION, scene);
        if (!annotation && generateOptions.contains("-board-outline-algorithm")) {
            throw new IllegalArgumentException("-board-outline-algorithm applies only to annotation evaluation");
        }
        if (generate.options().completionPercentage() == 100) {
            throw new IllegalArgumentException("evaluate needs loose pieces; use a -completion below 100");
        }
        return new Arguments(scene, annotation, folder,
                new Settings(Math.max(1, repetitions), json, only, generate.annotationAlgorithm(),
                        generate.boardAlgorithm(), hints.result()),
                generate);
    }

    private static int parseRepetitions(String value) {
        try {
            int repetitions = Integer.parseInt(value);
            if (repetitions >= 1 && repetitions <= 10) {
                return repetitions;
            }
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("-repeat must be an integer from 1 to 10", exception);
        }
        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10");
    }
}
