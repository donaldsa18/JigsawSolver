package com.jigsaw.solver.cli;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import org.opencv.core.Core;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService.BoardOutlineAlgorithm;
import com.jigsaw.solver.image.SyntheticPuzzle;

/** Compares saved board-outline predictions on identical generated scenes. */
final class OutlineSearchEvaluation {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_COUNT = 1000;
    private static final Set<String> VALUE_OPTIONS = Set.of("-image", "-pieces", "-completion", "-cut",
            "-megapixels", "-annotation-algorithm", "-board-annotation-algorithm", "-board-outline-algorithm",
            "-arrangement", "-reference", "-manufacturer", "-artwork-source", "-repeat", "-algorithm");

    record SeedSelection(List<Long> seeds, List<String> options) {
        SeedSelection {
            seeds = List.copyOf(seeds);
            options = List.copyOf(options);
        }
    }

    record AlgorithmSummary(String algorithm, Double pieceF1, Double seamF1, Double piecePrecision, Double pieceRecall,
            Integer matchedPieces, Integer missedPieces, Integer extraPieces) {
    }

    record Case(long seed, SceneSolveEvaluation.GridInference gridInference,
            SyntheticPuzzle.BoardOutlineEvaluation outlines, List<AlgorithmSummary> algorithms,
            Double bestPieceF1, Double bestSeamF1, String sceneImage, String annotationDirectory, String groundTruth,
            String standardPreview, String experimentalPreview, String foregroundPreview, List<String> replayArguments,
            double annotationSeconds) {
    }

    record Failure(long seed, String stage, String error, String projectDirectory, List<String> replayArguments) {
    }

    record AlgorithmAggregate(String algorithm, int scenes, int pieceScored, Double meanPieceF1,
            int seamScored, Double meanSeamF1, long matchedPieces, long missedPieces, long extraPieces) {
    }

    record GridSummary(long correct, long incorrect, long unavailable) {
    }

    record Report(List<Long> seeds, List<Case> cases, List<AlgorithmAggregate> summaries, GridSummary gridSummary,
            List<Long> rankedByPieces, List<Long> rankedBySeams, List<Failure> failures, List<String> limitations) {
    }

    private OutlineSearchEvaluation() {
    }

    static SeedSelection parseSeeds(List<String> arguments) {
        List<String> options = new ArrayList<>();
        Long first = null;
        Integer count = null;
        List<Long> explicit = null;
        for (int i = 0; i < arguments.size(); i++) {
            String option = arguments.get(i);
            if (option.equals("-seed") || option.equals("-seeds") || option.equals("-count")) {
                if (++i >= arguments.size()) {
                    throw new IllegalArgumentException(option + " requires a value");
                }
                String value = arguments.get(i);
                try {
                    if (option.equals("-seed") && first == null) {
                        first = Long.valueOf(value);
                    } else if (option.equals("-count") && count == null) {
                        count = Integer.valueOf(value);
                    } else if (option.equals("-seeds") && explicit == null) {
                        explicit = parseExplicitSeeds(value);
                    } else {
                        throw new IllegalArgumentException("outline-search accepts " + option + " only once");
                    }
                } catch (NumberFormatException exception) {
                    throw new IllegalArgumentException(option + " requires valid integer seeds or count", exception);
                }
            } else {
                options.add(option);
                if (VALUE_OPTIONS.contains(option) && i + 1 < arguments.size()) {
                    options.add(arguments.get(++i));
                }
            }
        }
        return chooseSeeds(first, count, explicit, options);
    }

    private static SeedSelection chooseSeeds(Long first, Integer count, List<Long> explicit, List<String> options) {
        if (explicit != null && (first != null || count != null)) {
            throw new IllegalArgumentException("Choose -seeds or -seed/-count, not both");
        }
        if (count != null && (count < 1 || count > MAX_COUNT)) {
            throw new IllegalArgumentException("-count must be from 1 to 1000");
        }
        if (explicit != null) {
            return new SeedSelection(explicit, options);
        }
        if (first == null && count == null) {
            throw new IllegalArgumentException("outline-search requires -seeds, -seed, or -count");
        }
        int size = count == null ? 1 : count;
        if (first != null) {
            if (first > Long.MAX_VALUE - (size - 1L)) {
                throw new IllegalArgumentException("outline-search seed range overflows");
            }
            List<Long> seeds = new ArrayList<>();
            for (int i = 0; i < size; i++) {
                seeds.add(first + i);
            }
            return new SeedSelection(seeds, options);
        }
        Set<Long> seeds = new LinkedHashSet<>();
        while (seeds.size() < size) {
            seeds.add(ThreadLocalRandom.current().nextLong());
        }
        return new SeedSelection(new ArrayList<>(seeds), options);
    }

    private static List<Long> parseExplicitSeeds(String value) {
        String[] parts = value.split(",", -1);
        if (parts.length > MAX_COUNT) {
            throw new IllegalArgumentException("outline-search accepts at most 1000 seeds");
        }
        Set<Long> seeds = new LinkedHashSet<>();
        for (String part : parts) {
            long seed = Long.parseLong(part.trim());
            if (!seeds.add(seed)) {
                throw new IllegalArgumentException("outline-search seeds must be unique");
            }
        }
        return new ArrayList<>(seeds);
    }

    static int run(String[] args, JigsawSolverCli.ArtworkDownloader downloader) throws IOException {
        if (args.length < 3 || args[2].startsWith("-")) {
            throw new IllegalArgumentException("evaluate outline-search requires a new output directory");
        }
        SeedSelection selection = parseSeeds(List.of(args).subList(3, args.length));
        if (selection.options().contains("-board-outline-algorithm")) {
            throw new IllegalArgumentException("outline-search compares both board outline algorithms");
        }
        List<String> evaluation = new ArrayList<>(List.of("evaluate", "annotation", args[2]));
        evaluation.addAll(selection.options());
        var parsed = EvaluateCommand.parse(evaluation.toArray(String[]::new));
        Path output = parsed.folder().toAbsolutePath().normalize();
        if (Files.exists(output)) {
            throw new IOException("outline-search output already exists: " + output);
        }
        Files.createDirectories(output);
        PrintStream log = parsed.settings().json() ? System.err : System.out;
        List<Case> cases = new ArrayList<>();
        List<Failure> failures = new ArrayList<>();
        writeReport(output, report(selection.seeds(), cases, failures));
        for (long seed : selection.seeds()) {
            Path directory = output.resolve("seed-" + seed);
            List<String> replay = replay(selection.options(), seed);
            String stage = "generation";
            try {
                var base = parsed.generate().options();
                var options = new SyntheticPuzzle.Options(base.rows(), base.columns(), seed, base.image(),
                        base.completionPercentage(), true, base.cutStyle(), base.sceneMegapixels(),
                        base.sceneArrangement(), base.boardPieces(), base.referenceStyle(), base.manufacturer());
                var generate = new JigsawSolverCli.GenerateArguments(options, parsed.generate().white(),
                        parsed.settings().annotationAlgorithm(), parsed.settings().boardAlgorithm(),
                        parsed.generate().artworkProvider());
                ProjectLayout project = ProjectLayout.openOrCreate(directory, "scene");
                JigsawSolverCli.generateDataset(project.generated(), generate, downloader, log);
                var generated = SyntheticPuzzle.readGenerated(project.generated());
                Path truth = project.generated().resolve(generated.annotationArtifacts()).toAbsolutePath().normalize()
                        .resolve("scene-ground-truth.json");
                stage = "annotation";
                long start = System.nanoTime();
                Core.setRNGSeed((int) (seed ^ (seed >>> 32)));
                SyntheticPuzzle.annotateScene(truth, project.detected(), parsed.settings().annotationAlgorithm(),
                        parsed.settings().boardAlgorithm(), BoardOutlineAlgorithm.INTERLOCK_PHOTO);
                double seconds = (System.nanoTime() - start) / 1e9;
                stage = "scoring";
                Path annotation = project.detected().resolve("annotations.json");
                var outlines = SyntheticPuzzle.evaluateBoardOutlines(truth, annotation);
                var saved = JSON.readTree(annotation.toFile());
                var grid = SceneSolveEvaluation.gridInference(saved,
                        generated.dataset().rows(), generated.dataset().columns());
                Path artifacts = project.detected().resolve(saved.path("artifactDirectory").asText()).normalize();
                Path standardPreview = artifacts.resolve("board-gap-outline.png");
                Path experimentalPreview = artifacts.resolve("board-interlock-preview.png");
                Path foregroundPreview = artifacts.resolve("board-region-background-removed.png");
                if (!Files.isRegularFile(standardPreview) || !Files.isRegularFile(experimentalPreview)
                        || !Files.isRegularFile(foregroundPreview)) {
                    throw new IOException("Missing saved board preview in " + artifacts);
                }
                cases.add(new Case(seed, grid, outlines, List.of(summary("standard", outlines.standard()),
                        summary("interlock-photo", outlines.experimental())), bestPiece(outlines), bestSeam(outlines),
                        truth.resolveSibling("scene.png").toString(), project.detected().toAbsolutePath().toString(),
                        truth.toString(), standardPreview.toAbsolutePath().toString(),
                        experimentalPreview.toAbsolutePath().toString(), foregroundPreview.toAbsolutePath().toString(),
                        replay, seconds));
            } catch (IOException | IllegalArgumentException | IllegalStateException exception) {
                failures.add(new Failure(seed, stage, exception.toString(), directory.toString(), replay));
                log.println("Failed seed " + seed + " during " + stage + ": " + exception);
            }
            writeReport(output, report(selection.seeds(), cases, failures));
        }
        Report report = report(selection.seeds(), cases, failures);
        if (parsed.settings().json()) {
            System.out.println(JSON.writeValueAsString(report));
        } else {
            for (Case item : report.cases()) {
                log.printf(Locale.ROOT, "Seed %d: grid %s, best piece F1 %s, best seam F1 %s%n",
                        item.seed(), item.gridInference().correct(), item.bestPieceF1(), item.bestSeamF1());
                for (AlgorithmSummary algorithm : item.algorithms()) {
                    log.printf(Locale.ROOT, "  %s: piece F1 %s, seam F1 %s, missed %s, extra %s%n",
                            algorithm.algorithm(), algorithm.pieceF1(), algorithm.seamF1(), algorithm.missedPieces(),
                            algorithm.extraPieces());
                }
            }
            for (AlgorithmAggregate summary : report.summaries()) {
                log.printf(Locale.ROOT, "%s mean piece F1 %s (%d scenes), seam F1 %s (%d scenes); "
                        + "matched %d, missed %d, extra %d%n", summary.algorithm(), summary.meanPieceF1(),
                        summary.pieceScored(), summary.meanSeamF1(), summary.seamScored(), summary.matchedPieces(),
                        summary.missedPieces(), summary.extraPieces());
            }
            log.println("Weakest piece seeds: " + report.rankedByPieces());
            log.println("Weakest seam seeds: " + report.rankedBySeams());
            log.println("Report: " + output.resolve("outline-search.json"));
        }
        return failures.isEmpty() ? 0 : 1;
    }

    private static List<String> replay(List<String> options, long seed) {
        List<String> replay = new ArrayList<>(List.of("evaluate", "outline-search", "<new-output-directory>"));
        for (int i = 0; i < options.size(); i++) {
            String option = options.get(i);
            if (option.equals("-json")) {
                continue;
            }
            replay.add(option);
            if (option.equals("-image") && i + 1 < options.size()) {
                replay.add(Path.of(options.get(++i)).toAbsolutePath().normalize().toString());
            }
        }
        replay.addAll(List.of("-seeds", Long.toString(seed)));
        return List.copyOf(replay);
    }

    private static Double pieceF1(SyntheticPuzzle.BoardOutlineScore score) {
        if (score == null) {
            return null;
        }
        var pieces = score.pieces().metrics();
        long total = (long) pieces.expectedPieces() + pieces.detectedPieces();
        return total == 0 ? 1.0 : 2.0 * pieces.matchedPieces() / total;
    }

    private static AlgorithmSummary summary(String name, SyntheticPuzzle.BoardOutlineScore score) {
        if (score == null) {
            return new AlgorithmSummary(name, null, null, null, null, null, null, null);
        }
        var pieces = score.pieces().metrics();
        return new AlgorithmSummary(name, pieceF1(score), score.seams().get("f1"), pieces.precision(), pieces.recall(),
                pieces.matchedPieces(), pieces.expectedPieces() - pieces.matchedPieces(),
                pieces.detectedPieces() - pieces.matchedPieces());
    }

    private static Double bestPiece(SyntheticPuzzle.BoardOutlineEvaluation scores) {
        return max(pieceF1(scores.standard()), pieceF1(scores.experimental()));
    }

    private static Double bestSeam(SyntheticPuzzle.BoardOutlineEvaluation scores) {
        return max(scores.standard() == null ? null : scores.standard().seams().get("f1"),
                scores.experimental() == null ? null : scores.experimental().seams().get("f1"));
    }

    private static Double max(Double first, Double second) {
        return first == null ? second : second == null ? first : Math.max(first, second);
    }

    static Report report(List<Long> seeds, List<Case> cases, List<Failure> failures) {
        var pieces = cases.stream().sorted(Comparator.comparing(Case::bestPieceF1,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(Case::seed))
                .map(Case::seed).toList();
        var seams = cases.stream().sorted(Comparator.comparing(Case::bestSeamF1,
                Comparator.nullsLast(Comparator.naturalOrder())).thenComparingLong(Case::seed))
                .map(Case::seed).toList();
        var summaries = List.of(aggregate(cases, "standard"), aggregate(cases, "interlock-photo"));
        long correct = cases.stream().filter(item -> Boolean.TRUE.equals(item.gridInference().correct())).count();
        long incorrect = cases.stream().filter(item -> Boolean.FALSE.equals(item.gridInference().correct())).count();
        var grid = new GridSummary(correct, incorrect, cases.size() - correct - incorrect);
        return new Report(List.copyOf(seeds), List.copyOf(cases), summaries, grid, pieces, seams,
                List.copyOf(failures), List.of(
                        "Both algorithms use the same scene, production foreground mask and grid inference.",
                        "Rankings use the best available piece F1 or seam F1 separately; unavailable scores sort last.",
                        "Piece F1 is 2 * matched / (expected + detected); both empty sets score 1.",
                        "Per-algorithm means weight each scored scene equally; unavailable values are excluded.",
                        "The best piece and seam scores may come from different algorithms and do not guarantee a good result.",
                        "Standard pieces are watershed traces while standard seams are inferred grid seams.",
                        "Synthetic scenes and approximate seam truth do not establish real-photo accuracy."));
    }

    private static AlgorithmAggregate aggregate(List<Case> cases, String algorithm) {
        List<AlgorithmSummary> scores = cases.stream().flatMap(item -> item.algorithms().stream())
                .filter(item -> item.algorithm().equals(algorithm)).toList();
        var pieces = scores.stream().map(AlgorithmSummary::pieceF1).filter(java.util.Objects::nonNull)
                .mapToDouble(Double::doubleValue).summaryStatistics();
        var seams = scores.stream().map(AlgorithmSummary::seamF1).filter(java.util.Objects::nonNull)
                .mapToDouble(Double::doubleValue).summaryStatistics();
        return new AlgorithmAggregate(algorithm, scores.size(), (int) pieces.getCount(),
                pieces.getCount() == 0 ? null : pieces.getAverage(), (int) seams.getCount(),
                seams.getCount() == 0 ? null : seams.getAverage(),
                scores.stream().map(AlgorithmSummary::matchedPieces).filter(java.util.Objects::nonNull)
                        .mapToLong(Integer::longValue).sum(),
                scores.stream().map(AlgorithmSummary::missedPieces).filter(java.util.Objects::nonNull)
                        .mapToLong(Integer::longValue).sum(),
                scores.stream().map(AlgorithmSummary::extraPieces).filter(java.util.Objects::nonNull)
                        .mapToLong(Integer::longValue).sum());
    }

    private static void writeReport(Path output, Report report) throws IOException {
        Path temporary = Files.createTempFile(output, ".outline-search-", ".tmp");
        try {
            JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), report);
            Files.move(temporary, output.resolve("outline-search.json"),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
