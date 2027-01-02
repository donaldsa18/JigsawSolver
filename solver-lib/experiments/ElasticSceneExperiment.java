package com.jigsaw.solver.image.internal.solve.zolver;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

/** Evaluates neighbor retrieval from ordinary generated-scene detections. */
public final class ElasticSceneExperiment {
    private record Cell(int row, int column) {}
    private record Sample(ZolverAssembly.Piece piece, Cell cell) {}
    private record Candidate(int index, double score) {}

    private ElasticSceneExperiment() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 8) {
            throw new IllegalArgumentException("Expected output artwork rows columns seed cut completion megapixels.");
        }
        Path root = Path.of(args[0]);
        Path artwork = Path.of(args[1]).toAbsolutePath();
        int rows = Integer.parseInt(args[2]);
        int columns = Integer.parseInt(args[3]);
        long seed = Long.parseLong(args[4]);
        var cut = SyntheticPuzzle.CutStyle.fromCliName(args[5]);
        int completion = Integer.parseInt(args[6]);
        double megapixels = Double.parseDouble(args[7]);
        Files.createDirectory(root);
        OpenCV.loadLocally();
        ElasticEdgeExperiment.checkWarp();

        Path generated = root.resolve("generated");
        var puzzle = SyntheticPuzzle.generate(generated,
                new SyntheticPuzzle.Options(rows, columns, seed, artwork, completion, true, cut, megapixels));
        ObjectMapper json = new ObjectMapper();
        var generatedAnnotations = json.readTree(generated.resolve("annotations.json").toFile());
        Path truth = generated.resolve(generatedAnnotations.path("artifactDirectory").asText())
                .resolve("scene-ground-truth.json");
        Path detected = root.resolve("detected");
        SyntheticPuzzle.annotateScene(truth, detected, JigsawImageService.AnnotationAlgorithm.GRABCUT,
                JigsawImageService.BoardAnnotationAlgorithm.NONE);
        var detection = SyntheticPuzzle.evaluateSceneDetailed(truth, detected.resolve("annotations.json"));
        var annotations = json.readTree(detected.resolve("annotations.json").toFile());
        Path artifacts = detected.resolve(annotations.path("artifactDirectory").asText());

        Map<String, Cell> cells = new HashMap<>();
        for (var placement : puzzle.placements()) {
            int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
            int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
            int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
            int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
            cells.put(placement.pieceId(), new Cell((minY + maxY) / 128, (minX + maxX) / 128));
        }
        if (cells.size() != puzzle.placements().size() || cells.values().stream().distinct().count() != cells.size()
                || cells.values().stream().anyMatch(c -> c.row() < 0 || c.row() >= rows
                        || c.column() < 0 || c.column() >= columns)) {
            throw new IllegalStateException("Invalid generated piece grid.");
        }
        int expectedNeighbors = 0;
        for (Cell a : cells.values()) {
            for (Cell b : cells.values()) {
                if (neighbor(a, b)) {
                    expectedNeighbors++;
                }
            }
        }

        List<Sample> samples = new ArrayList<>();
        int extractionErrors = 0;
        for (var candidate : annotations.path("pieceCandidates")) {
            String id = candidate.path("id").asText();
            Path file = artifacts.resolve(candidate.path("imageFile").asText());
            Mat image = Imgcodecs.imread(file.toString(), Imgcodecs.IMREAD_UNCHANGED);
            try {
                try {
                    var piece = ZolverPieceExtractor.extract(id, image, true).piece();
                    samples.add(new Sample(piece, cells.get(detection.detectedToExpected().get(id))));
                } catch (IOException error) {
                    extractionErrors++;
                    System.err.println("Extraction failed for " + id + ": " + error.getMessage());
                }
            } finally {
                image.release();
            }
        }
        var metrics = detection.metrics();
        if (metrics.expectedPieces() != cells.size()) {
            throw new IllegalStateException("Scene truth and generated loose-piece inventory differ.");
        }
        report(seed, rows, columns, cut, completion, megapixels, "detected", metrics, samples, extractionErrors,
                expectedNeighbors);

        List<Sample> ideal = new ArrayList<>();
        int idealErrors = 0;
        Path idealPieces = truth.getParent().resolve("pieces");
        for (var placement : puzzle.placements()) {
            Mat image = Imgcodecs.imread(idealPieces.resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            try {
                try {
                    ideal.add(new Sample(ZolverPieceExtractor.extract(placement.pieceId(), image, true).piece(),
                            cells.get(placement.pieceId())));
                } catch (IOException error) {
                    idealErrors++;
                    System.err.println("Ideal extraction failed for " + placement.pieceId() + ": "
                            + error.getMessage());
                }
            } finally {
                image.release();
            }
        }
        report(seed, rows, columns, cut, completion, megapixels, "ideal", metrics, ideal, idealErrors,
                expectedNeighbors);
    }

    private static void report(long seed, int rows, int columns, SyntheticPuzzle.CutStyle cut, int completion,
            double megapixels, String inputs, SyntheticPuzzle.SceneEvaluation metrics, List<Sample> samples,
            int extractionErrors, int expectedNeighbors) {
        int matchedExtracted = (int) samples.stream().filter(s -> s.cell() != null).count();
        for (boolean elastic : new boolean[]{false, true}) {
            int top1 = 0, top1Errors = 0, top5 = 0, covered = 0;
            long start = System.nanoTime();
            for (int i = 0; i < samples.size(); i++) {
                if (samples.get(i).cell() == null) {
                    continue;
                }
                List<Candidate> ranking = new ArrayList<>();
                for (int j = 0; j < samples.size(); j++) {
                    if (i == j) {
                        continue;
                    }
                    double best = Double.POSITIVE_INFINITY;
                    for (var a : samples.get(i).piece().edges()) {
                        for (var b : samples.get(j).piece().edges()) {
                            best = Math.min(best, ElasticEdgeExperiment.score(a, b, elastic));
                        }
                    }
                    if (Double.isFinite(best)) {
                        ranking.add(new Candidate(j, best));
                    }
                }
                ranking.sort(Comparator.comparingDouble(Candidate::score).thenComparingInt(Candidate::index));
                if (!ranking.isEmpty()) {
                    covered++;
                    if (neighbor(samples.get(i).cell(), samples.get(ranking.get(0).index()).cell())) {
                        top1++;
                    } else {
                        top1Errors++;
                    }
                }
                for (Candidate candidate : ranking.stream().limit(5).toList()) {
                    if (neighbor(samples.get(i).cell(), samples.get(candidate.index()).cell())) {
                        top5++;
                    }
                }
            }
            double millis = (System.nanoTime() - start) / 1_000_000.0;
            System.out.printf(Locale.ROOT,
                    "RESULT,%d,%dx%d,%s,%d,%.1f,%s,%s,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%.3f%n",
                    seed, rows, columns, cut.cliName(), completion, megapixels, inputs,
                    elastic ? "elastic" : "baseline",
                    metrics.expectedPieces(), metrics.detectedPieces(), metrics.matchedPieces(), extractionErrors,
                    matchedExtracted, covered, top1, top1Errors, top5, expectedNeighbors, millis);
        }
    }

    private static boolean neighbor(Cell a, Cell b) {
        return a != null && b != null && Math.abs(a.row() - b.row()) + Math.abs(a.column() - b.column()) == 1;
    }
}
