package com.jigsaw.solver.cli;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation.Stage;
import com.jigsaw.solver.image.AnnotationPipelineEvaluation.Status;
import com.jigsaw.solver.image.SyntheticPuzzle;

/** Re-scores saved scene inputs without regenerating or changing annotation results. */
final class AnnotationStageEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();

    private AnnotationStageEvaluation() {
    }

    static int run(String[] args) throws IOException {
        if (args.length < 4) {
            throw new IllegalArgumentException("evaluate stages expects scene-ground-truth.json and annotations.json");
        }
        Path truth = Path.of(args[2]);
        Path annotations = Path.of(args[3]);
        Path outputDirectory = annotations.toAbsolutePath().normalize().getParent();
        if (outputDirectory == null) {
            throw new IOException("Stage evaluation requires an annotation file with a parent directory.");
        }
        boolean json = false;
        List<Stage> stages = new ArrayList<>();
        for (int index = 4; index < args.length; index++) {
            switch (args[index]) {
                case "-json" -> {
                    if (json) {
                        throw new IllegalArgumentException("evaluate stages accepts -json only once");
                    }
                    json = true;
                }
                case "-stage" -> {
                    if (++index >= args.length) {
                        throw new IllegalArgumentException("-stage requires a stage name");
                    }
                    Stage stage = parseStage(args[index]);
                    if (stages.contains(stage)) {
                        throw new IllegalArgumentException("Duplicate stage: " + args[index]);
                    }
                    stages.add(stage);
                }
                default -> throw new IllegalArgumentException("Unknown evaluate stages option: " + args[index]);
            }
        }
        var report = SyntheticPuzzle.evaluateAnnotationStages(truth, annotations,
                stages.isEmpty() ? List.of(Stage.values()) : stages);
        Path output = outputDirectory.resolve("annotation-stage-evaluation.json");
        JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), report);
        if (json) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            print(report);
            System.out.println("Detailed stage report: " + output);
        }
        return report.stages().stream().anyMatch(stage -> stage.status() == Status.FAILED) ? 1 : 0;
    }

    static Stage parseStage(String name) {
        for (Stage stage : Stage.values()) {
            if (stage.name().toLowerCase(Locale.ROOT).replace('_', '-').equals(name)) {
                return stage;
            }
        }
        throw new IllegalArgumentException("Unknown annotation stage: " + name);
    }

    static void print(AnnotationPipelineEvaluation report) {
        for (var stage : report.stages()) {
            System.out.printf(Locale.ROOT, "%s [%s] %s %.3fs%n", stage.stage(), stage.inputs(), stage.status(),
                    stage.seconds());
            stage.metrics().entrySet().stream().sorted(java.util.Map.Entry.comparingByKey())
                    .forEach(metric -> System.out.printf(Locale.ROOT, "  %s: %.4f%n", metric.getKey(),
                            metric.getValue()));
            stage.notes().forEach(note -> System.out.println("  " + note));
            if (stage.error() != null) {
                System.out.println("  Error: " + stage.error());
            }
        }
    }
}
