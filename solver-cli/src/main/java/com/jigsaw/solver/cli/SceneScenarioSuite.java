package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Deterministic evaluator-side lighting and scale fixtures for the synthetic photographed-scene path. */
final class SceneScenarioSuite {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<Scenario> SCENARIOS = List.of(
            new Scenario("baseline", 1, 1, 0),
            new Scenario("lighting-brighter", 1, 1.08, 18),
            new Scenario("scale-080", 0.8, 1, 0));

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
                    ? sourceTruth : materialize(sourceTruth, context.sceneImage(), scenarioDirectory, scenario);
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
            results.add(new ScenarioResult(scenario.name(), scenario.scale(),
                    scenario.brightnessMultiplier(), scenario.brightnessOffset(), exitCode, evaluation));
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

    private static Path materialize(Path sourceTruth, Path sourceImage, Path directory, Scenario scenario)
            throws IOException {
        Path outputImage = directory.resolve("scene.png");
        ObjectNode truth = (ObjectNode) JSON.readTree(sourceTruth.toFile());
        if (scenario.scale() == 1 && scenario.brightnessMultiplier() == 1
                && scenario.brightnessOffset() == 0) {
            Files.copy(sourceImage, outputImage, StandardCopyOption.REPLACE_EXISTING);
        } else {
            Mat source = OpenCvImages.readColor(sourceImage);
            Mat transformed = new Mat();
            try {
                if (scenario.scale() != 1) {
                    int width = Math.max(1, (int) Math.round(source.cols() * scenario.scale()));
                    int height = Math.max(1, (int) Math.round(source.rows() * scenario.scale()));
                    Imgproc.resize(source, transformed, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
                } else {
                    source.convertTo(transformed, -1,
                            scenario.brightnessMultiplier(), scenario.brightnessOffset());
                }
                OpenCvImages.writeImage(outputImage, transformed);
            } finally {
                source.release();
                transformed.release();
            }
        }
        if (scenario.scale() != 1) {
            int sourceWidth = truth.path("width").asInt();
            int sourceHeight = truth.path("height").asInt();
            int width = Math.max(1, (int) Math.round(sourceWidth * scenario.scale()));
            int height = Math.max(1, (int) Math.round(sourceHeight * scenario.scale()));
            double scaleX = (double) width / sourceWidth;
            double scaleY = (double) height / sourceHeight;
            for (String name : List.of("board", "reference", "loosePieceRegion")) {
                scalePoints(truth.withArray(name), scaleX, scaleY, width, height);
            }
            for (String group : List.of("loosePieces", "placedPieces")) {
                for (JsonNode outline : truth.path(group)) {
                    scalePoints((ArrayNode) outline.path("polygon"), scaleX, scaleY, width, height);
                }
            }
            JsonNode planeToPhoto = truth.path("planeToPhoto");
            for (int column = 0; column < 3; column++) {
                ArrayNode rowX = (ArrayNode) planeToPhoto.path(0);
                ArrayNode rowY = (ArrayNode) planeToPhoto.path(1);
                rowX.set(column, JSON.getNodeFactory().numberNode(rowX.get(column).asDouble() * scaleX));
                rowY.set(column, JSON.getNodeFactory().numberNode(rowY.get(column).asDouble() * scaleY));
            }
            truth.put("width", width);
            truth.put("height", height);
        }
        truth.put("photoFingerprint", RunCache.fileFingerprint(outputImage));
        Path outputTruth = directory.resolve("scene-ground-truth.json");
        JSON.writeValue(outputTruth.toFile(), truth);
        return outputTruth;
    }

    private static void scalePoints(ArrayNode points, double scaleX, double scaleY, int width, int height) {
        for (JsonNode value : points) {
            ObjectNode point = (ObjectNode) value;
            int x = Math.max(0, Math.min(width - 1, (int) Math.round(point.path("x").asDouble() * scaleX)));
            int y = Math.max(0, Math.min(height - 1, (int) Math.round(point.path("y").asDouble() * scaleY)));
            point.put("x", x);
            point.put("y", y);
        }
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

    private record Scenario(String name, double scale, double brightnessMultiplier, double brightnessOffset) {
    }
}
