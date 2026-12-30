package com.jigsaw.solver.cli;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.SlotMatch;
import com.jigsaw.solver.image.JigsawImageService.SolveData;
import com.jigsaw.solver.image.JigsawImageService.SolveOptions;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class SolveEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private SolveEvaluation() {
    }

    static int run(String[] args) throws IOException {
        if (args.length < 3 || args.length > 9) {
            throw new IllegalArgumentException(
                    "evaluate expects an annotation folder, reviewed placements JSON, optional reference image, "
                            + "and optional -no-flip, -min-score, and -min-margin");
        }
        SolveOptions defaults = SolveOptions.defaults();
        Path reference = null;
        boolean allowFlipped = defaults.allowFlipped();
        double minimumScore = defaults.minimumScore();
        double minimumMargin = defaults.minimumMargin();
        boolean scoreSpecified = false;
        boolean marginSpecified = false;
        for (int index = 3; index < args.length; index++) {
            switch (args[index]) {
                case "-no-flip" -> {
                    if (!allowFlipped) {
                        throw new IllegalArgumentException("evaluate accepts -no-flip only once");
                    }
                    allowFlipped = false;
                }
                case "-min-score" -> {
                    if (scoreSpecified || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate requires one value for -min-score");
                    }
                    minimumScore = JigsawSolverCli.parseThreshold(args[index], "-min-score");
                    scoreSpecified = true;
                }
                case "-min-margin" -> {
                    if (marginSpecified || ++index >= args.length) {
                        throw new IllegalArgumentException("evaluate requires one value for -min-margin");
                    }
                    minimumMargin = JigsawSolverCli.parseThreshold(args[index], "-min-margin");
                    marginSpecified = true;
                }
                default -> {
                    if (args[index].startsWith("-")) {
                        throw new IllegalArgumentException("Unknown evaluate option: " + args[index]);
                    }
                    if (reference != null) {
                        throw new IllegalArgumentException("evaluate accepts only one reference image");
                    }
                    reference = Path.of(args[index]);
                }
            }
        }
        ReviewedPlacements expected = readExpected(Path.of(args[2]));
        SolveOptions options = new SolveOptions(reference, false, allowFlipped, minimumScore, minimumMargin);
        var service = new JigsawImageService(System.out::println);
        for (var run : service.compareAlgorithms(Path.of(args[1]), options, expected.annotationArtifacts())) {
            Metrics metrics = evaluate(run.data(), expected.placements());
            System.out.printf("%s: top-1 %d/%d, top-3 %d/%d, assigned correct %d/%d, "
                            + "assigned coverage %d/%d, elapsed %.3fs%n",
                    run.algorithm().cliName(), metrics.top1(), metrics.total(), metrics.top3(), metrics.total(),
                    metrics.correctAssigned(), metrics.total(), metrics.assigned(), metrics.total(),
                    run.elapsedNanos() / 1_000_000_000.0);
            System.out.println(run.data().note());
        }
        return 0;
    }

    static ReviewedPlacements readExpected(Path path) throws IOException {
        JsonNode root = JSON.readTree(path.toFile());
        if (root == null || !root.isObject() || !root.path("placements").isArray()
                || root.path("placements").isEmpty() || !root.path("annotationArtifacts").isTextual()
                || root.path("annotationArtifacts").asText().isBlank()) {
            throw new IOException("Reviewed placements must contain annotationArtifacts and a non-empty "
                    + "placements array: " + path);
        }
        Map<String, String> expected = new LinkedHashMap<>();
        Set<String> pieces = new HashSet<>();
        for (JsonNode placement : root.path("placements")) {
            JsonNode slot = placement.path("slotId");
            JsonNode piece = placement.path("pieceId");
            if (!placement.isObject() || !slot.isTextual() || slot.asText().isBlank()
                    || !piece.isTextual() || piece.asText().isBlank()) {
                throw new IOException("Each reviewed placement must have non-empty slotId and pieceId: " + path);
            }
            if (expected.putIfAbsent(slot.asText(), piece.asText()) != null || !pieces.add(piece.asText())) {
                throw new IOException("Reviewed placements must not repeat a slot or piece: " + path);
            }
        }
        return new ReviewedPlacements(root.path("annotationArtifacts").asText(), Map.copyOf(expected));
    }

    static Metrics evaluate(SolveData data, Map<String, String> expected) throws IOException {
        Set<String> slots = new HashSet<>();
        data.candidates().forEach(match -> slots.add(match.slotId()));
        Set<String> pieces = new HashSet<>();
        data.detectedPieces().forEach(piece -> pieces.add(piece.id()));
        for (var placement : expected.entrySet()) {
            if (!slots.contains(placement.getKey()) || !pieces.contains(placement.getValue())) {
                throw new IOException("Reviewed placement refers to an unknown slot or piece: "
                        + placement.getKey() + ", " + placement.getValue());
            }
        }
        int top1 = 0;
        int top3 = 0;
        int assigned = 0;
        int correctAssigned = 0;
        for (var placement : expected.entrySet()) {
            for (SlotMatch match : data.candidates()) {
                if (match.slotId().equals(placement.getKey()) && match.pieceId().equals(placement.getValue())) {
                    if (match.rank() == 1) {
                        top1++;
                    }
                    if (match.rank() >= 1 && match.rank() <= 3) {
                        top3++;
                    }
                }
            }
            for (SlotMatch suggestion : data.suggestions()) {
                if (suggestion.slotId().equals(placement.getKey())) {
                    assigned++;
                    if (suggestion.pieceId().equals(placement.getValue())) {
                        correctAssigned++;
                    }
                }
            }
        }
        return new Metrics(expected.size(), top1, top3, assigned, correctAssigned);
    }

    record Metrics(int total, int top1, int top3, int assigned, int correctAssigned) {
    }

    record ReviewedPlacements(String annotationArtifacts, Map<String, String> placements) {
    }
}
