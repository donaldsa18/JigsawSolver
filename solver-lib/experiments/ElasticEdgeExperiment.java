package com.jigsaw.solver.image.internal.solve.zolver;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import javax.imageio.ImageIO;

import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

/** Offline neighbor retrieval comparison on generated ground-truth cutouts. */
public final class ElasticEdgeExperiment {
    private record Sample(ZolverAssembly.Piece piece, int row, int column) {}
    private record Candidate(int index, double score) {}

    private ElasticEdgeExperiment() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) {
            throw new IllegalArgumentException("Provide a new output directory.");
        }
        Path root = Path.of(args[0]);
        Files.createDirectory(root);
        OpenCV.loadLocally();
        checkWarp();
        for (int group = 0; group < 2; group++) {
            int[] seeds = group == 0 ? new int[]{11, 22, 37, 40} : new int[]{101, 108, 127, 148, 163, 178};
            for (int seed : seeds) {
                for (var style : new SyntheticPuzzle.CutStyle[]{SyntheticPuzzle.CutStyle.CLASSIC,
                        SyntheticPuzzle.CutStyle.ROUNDED, SyntheticPuzzle.CutStyle.JITTERED_GRID}) {
                    run(root, group == 0 ? "tune" : "holdout", seed, style);
                }
            }
        }
    }

    private static void run(Path root, String group, int seed, SyntheticPuzzle.CutStyle style) throws Exception {
        String name = group + "-" + seed + "-" + style.cliName();
        Path artwork = root.resolve(name + ".png");
        createArtwork(artwork, seed);
        int rows = seed % 2 == 0 ? 3 : 4;
        int columns = 4;
        Path puzzleRoot = root.resolve(name);
        var puzzle = SyntheticPuzzle.generate(puzzleRoot,
                new SyntheticPuzzle.Options(rows, columns, seed, artwork, 0, false, style));
        var annotations = new ObjectMapper().readTree(puzzleRoot.resolve("annotations.json").toFile());
        Path pieces = puzzleRoot.resolve(annotations.path("artifactDirectory").asText()).resolve("pieces");
        List<Sample> samples = new ArrayList<>();
        for (var placement : puzzle.placements()) {
            Mat image = Imgcodecs.imread(pieces.resolve(placement.pieceId() + ".png").toString(),
                    Imgcodecs.IMREAD_UNCHANGED);
            try {
                var piece = ZolverPieceExtractor.extract(placement.pieceId(), image, true).piece();
                int minX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).min().orElseThrow();
                int maxX = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::x).max().orElseThrow();
                int minY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).min().orElseThrow();
                int maxY = placement.slotContour().stream().mapToInt(SyntheticPuzzle.Pixel::y).max().orElseThrow();
                samples.add(new Sample(piece, (minY + maxY) / 128, (minX + maxX) / 128));
            } finally {
                image.release();
            }
        }
        if (samples.size() != rows * columns || samples.stream().map(s -> s.row() + ":" + s.column()).distinct()
                .count() != rows * columns || samples.stream().anyMatch(s -> s.row() < 0 || s.row() >= rows
                        || s.column() < 0 || s.column() >= columns)) {
            throw new IllegalStateException("Ground truth does not describe the expected grid.");
        }
        for (boolean elastic : new boolean[]{false, true}) {
            long start = System.nanoTime();
            int top1 = 0, top5 = 0, truePairs = 0, covered = 0, errors = 0;
            for (int i = 0; i < samples.size(); i++) {
                List<Candidate> ranking = new ArrayList<>();
                for (int j = 0; j < samples.size(); j++) {
                    if (i == j) {
                        continue;
                    }
                    double best = Double.POSITIVE_INFINITY;
                    for (var a : samples.get(i).piece().edges()) {
                        for (var b : samples.get(j).piece().edges()) {
                            best = Math.min(best, score(a, b, elastic));
                        }
                    }
                    if (Double.isFinite(best)) {
                        ranking.add(new Candidate(j, best));
                    }
                }
                ranking.sort(Comparator.comparingDouble(Candidate::score).thenComparingInt(Candidate::index));
                if (!ranking.isEmpty()) {
                    covered++;
                    if (neighbor(samples.get(i), samples.get(ranking.get(0).index()))) {
                        top1++;
                    } else {
                        errors++;
                    }
                }
                for (int j = 0; j < samples.size(); j++) {
                    if (i != j && neighbor(samples.get(i), samples.get(j))) {
                        truePairs++;
                        int target = j;
                        if (ranking.stream().limit(5).anyMatch(candidate -> candidate.index() == target)) {
                            top5++;
                        }
                    }
                }
            }
            double millis = (System.nanoTime() - start) / 1_000_000.0;
            System.out.printf("%s,%d,%s,%dx%d,%s,%d,%d,%d,%d,%d,%.3f%n", group, seed,
                    style.cliName(), rows, columns, elastic ? "elastic" : "baseline",
                    top1, covered, top5, truePairs, errors, millis);
        }
    }

    private static boolean neighbor(Sample a, Sample b) {
        return Math.abs(a.row() - b.row()) + Math.abs(a.column() - b.column()) == 1;
    }

    static double score(ZolverAssembly.Edge a, ZolverAssembly.Edge b, boolean elastic) {
        double baseline = ZolverAssembly.edgeDistance(a, b);
        if (!elastic || !Double.isFinite(baseline) || a.colors() == null || b.colors() == null) {
            return baseline;
        }
        int n = a.colors().length;
        if (n != b.colors().length) {
            throw new IllegalArgumentException("Experiment requires equal sample counts.");
        }
        double pointwise = 0;
        for (int i = 0; i < n; i++) {
            pointwise += colorDistance(a.colors()[i], b.colors()[n - 1 - i]);
        }
        return baseline - pointwise / n + warp(a.colors(), b.colors(), 2);
    }

    private static double warp(double[][] a, double[][] b, int radius) {
        int n = a.length;
        double[][] cost = new double[n + 1][n + 1];
        int[][] count = new int[n + 1][n + 1];
        for (double[] row : cost) {
            Arrays.fill(row, Double.POSITIVE_INFINITY);
        }
        cost[0][0] = 0;
        for (int i = 1; i <= n; i++) {
            for (int j = Math.max(1, i - radius); j <= Math.min(n, i + radius); j++) {
                int pi = i - 1, pj = j - 1;
                if (cost[i - 1][j] < cost[pi][pj]) {
                    pi = i - 1;
                    pj = j;
                }
                if (cost[i][j - 1] < cost[pi][pj]) {
                    pi = i;
                    pj = j - 1;
                }
                cost[i][j] = cost[pi][pj] + colorDistance(a[i - 1], b[n - j]);
                count[i][j] = count[pi][pj] + 1;
            }
        }
        return cost[n][n] / count[n][n];
    }

    private static double colorDistance(double[] a, double[] b) {
        return Math.hypot(a[1] - b[1], a[2] - b[2]) / 255;
    }

    static void checkWarp() {
        double[][] a = {{0, 0, 0}, {0, 0, 0}, {0, 100, 0}, {0, 100, 0}};
        double[][] b = {{0, 100, 0}, {0, 100, 0}, {0, 100, 0}, {0, 0, 0}};
        if (warp(a, b, 0) <= 0 || warp(a, b, 1) != 0 || warp(a, a, 1) <= 0) {
            throw new AssertionError("Warp alignment or reversed edge ordering is incorrect.");
        }
    }

    private static void createArtwork(Path path, int seed) throws Exception {
        BufferedImage image = new BufferedImage(512, 512, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(seed);
        int[][] palette = new int[8][3];
        for (int[] color : palette) {
            for (int c = 0; c < color.length; c++) {
                color[c] = random.nextInt(256);
            }
        }
        for (int y = 0; y < 512; y++) {
            for (int x = 0; x < 512; x++) {
                int band = Math.floorMod((x / 48) + (y / 55) * 3 + seed, palette.length);
                int[] color = palette[band];
                int light = (x + 2 * y + seed) % 40;
                int r = Math.min(255, color[0] + light);
                int g = Math.min(255, color[1] + light);
                int b = Math.min(255, color[2] + light);
                image.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        if (!ImageIO.write(image, "png", path.toFile())) {
            throw new IllegalStateException("PNG writer unavailable.");
        }
    }
}
