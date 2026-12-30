package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;
import com.jigsaw.solver.image.SyntheticPuzzle.SceneVariant;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Deterministic evaluator-side lighting and scale fixtures for the synthetic photographed-scene path. */
final class SceneScenarioSuite {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario("baseline", SceneVariant.ORIGINAL),
            new Scenario("lighting-brighter", SceneVariant.BRIGHTER),
            new Scenario("scale-080", SceneVariant.SCALE_080));

    record ScenarioResult(String name, double scale, double brightnessMultiplier, double brightnessOffset,
            int exitCode, JsonNode evaluation) {
    }

    record Report(String sourceGroundTruth, List<ScenarioResult> scenarios,
            List<String> coverageLimits) {
    }

    private SceneScenarioSuite() {
    }

    static int run(String[] args) throws IOException {
        if (args.length < 3) {
            throw new IllegalArgumentException(
                    "evaluate scene-suite expects scene-ground-truth.json and a suite output folder");
        }
        Path sourceTruth = Path.of(args[1]).toAbsolutePath().normalize();
        Path output = Path.of(args[2]).toAbsolutePath().normalize();
        int repetitions = 1;
        boolean repeatSpecified = false;
        boolean json = false;
        String algorithm = null;
        for (int index = 3; index < args.length; index++) {
            switch (args[index]) {
                case "-repeat" -> {
                    if (repeatSpecified || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate scene-suite accepts one -repeat value from 1 to 10");
                    }
                    repeatSpecified = true;
                    try {
                        repetitions = Integer.parseInt(args[index]);
                    } catch (NumberFormatException exception) {
                        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10", exception);
                    }
                    if (repetitions < 1 || repetitions > 10) {
                        throw new IllegalArgumentException("-repeat must be an integer from 1 to 10");
                    }
                }
                case "-algorithm" -> {
                    if (algorithm != null || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate scene-suite accepts one -algorithm name");
                    }
                    algorithm = args[index];
                    com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm.fromCliName(algorithm);
                }
                case "-json" -> {
                    if (json) {
                        throw new IllegalArgumentException("evaluate scene-suite accepts -json only once");
                    }
                    json = true;
                }
                default -> throw new IllegalArgumentException("Unknown scene suite option: " + args[index]);
            }
        }

        SceneSolveEvaluation.SceneContext context = SceneSolveEvaluation.sceneContext(sourceTruth);
        List<ScenarioResult> results = new ArrayList<>();
        for (Scenario scenario : SCENARIOS) {
            Path scenarioDirectory = output.resolve(scenario.name());
            Files.createDirectories(scenarioDirectory);
            Path scenarioTruth = scenario.name().equals("baseline")
                    ? sourceTruth : SyntheticPuzzle.writeSceneVariant(sourceTruth, scenarioDirectory, scenario.variant());
            List<String> evaluationArgs = new ArrayList<>(List.of(
                    "evaluate", scenarioTruth.toString(), scenarioDirectory.resolve("annotations").toString(),
                    "-repeat", Integer.toString(repetitions), "-json"));
            if (algorithm != null) {
                evaluationArgs.add("-algorithm");
                evaluationArgs.add(algorithm);
            }
            ByteArrayOutputStream captured = new ByteArrayOutputStream();
            PrintStream original = System.out;
            int exitCode;
            try {
                System.setOut(new PrintStream(captured, true));
                exitCode = SceneSolveEvaluation.run(evaluationArgs.toArray(String[]::new), context);
            } finally {
                System.setOut(original);
            }
            JsonNode evaluation = JSON.readTree(captured.toByteArray());
            results.add(new ScenarioResult(scenario.name(), scenario.variant().scale(),
                    scenario.variant().brightnessMultiplier(), scenario.variant().brightnessOffset(), exitCode, evaluation));
        }
        Report report = new Report(sourceTruth.toString(), List.copyOf(results), List.of(
                "Lighting variant is a global brightness/contrast proxy, not localized illumination or shadow variation.",
                "Scale variant uniformly resizes the complete photograph; it does not vary camera distance or perspective.",
                "The suite does not vary table material/color or deliberately make pieces touch.",
                "These synthetic fixture results do not validate real photographs."));
        if (json) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            print(report);
        }
        return results.stream().anyMatch(result -> result.exitCode() != 0) ? 1 : 0;
    }

    private static void print(Report report) {
        for (ScenarioResult result : report.scenarios()) {
            JsonNode eval = result.evaluation();
            JsonNode segmentation = eval.path("segmentation");
            System.out.printf(Locale.ROOT, "%s (scale %.2f, brightness %.2f* + %.0f): "
                            + "exit=%d, pieces %s/%s detected/matched%n",
                    result.name(), result.scale(), result.brightnessMultiplier(), result.brightnessOffset(),
                    result.exitCode(), segmentation.path("detectedPieces").asText("n/a"),
                    segmentation.path("matchedPieces").asText("n/a"));
        }
        for (String limit : report.coverageLimits()) {
            System.out.println("Limit: " + limit);
        }
    }

    private record Scenario(String name, SceneVariant variant) {
    }
}
