package com.jigsaw.solver.cli.desktop;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Polygon;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardCornerRefinerTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void movesApproximateCornersTowardTheBoardEdges() {
        BufferedImage image = new BufferedImage(300, 260, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(Color.BLACK);
            graphics.fillPolygon(new Polygon(
                    new int[]{80, 220, 220, 80},
                    new int[]{60, 60, 200, 200},
                    4));
        } finally {
            graphics.dispose();
        }
        List<Point> approximate = List.of(
                new Point(87, 67),
                new Point(213, 67),
                new Point(213, 193),
                new Point(87, 193));

        List<Point> refined = new BoardCornerRefiner().refine(image, approximate);

        assertNear(new Point(80, 60), refined.get(0));
        assertNear(new Point(220, 60), refined.get(1));
        assertNear(new Point(220, 200), refined.get(2));
        assertNear(new Point(80, 200), refined.get(3));
    }

    @Test
    void preservesCornersWhenThereIsNoEdgeEvidence() {
        BufferedImage image = new BufferedImage(300, 260, BufferedImage.TYPE_INT_RGB);
        List<Point> approximate = List.of(
                new Point(50, 40),
                new Point(250, 40),
                new Point(250, 220),
                new Point(50, 220));

        BoardCornerRefiner refiner = new BoardCornerRefiner();
        assertEquals(approximate, refiner.refine(image, approximate));
        assertEquals(approximate, refiner.refineReference(image, approximate));
    }

    @Test
    void refinesReferenceWithIndependentlyMisplacedEdges() {
        BufferedImage image = new BufferedImage(300, 260, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setColor(Color.BLACK);
            graphics.fillRect(80, 60, 140, 140);
        } finally {
            graphics.dispose();
        }
        List<Point> expected = List.of(
                new Point(80, 60), new Point(220, 60), new Point(220, 200), new Point(80, 200));
        List<Point> approximate = List.of(
                new Point(87, 67), new Point(213, 67), new Point(213, 193), new Point(87, 193));

        List<Point> refined = new BoardCornerRefiner().refineReference(image, approximate);

        assertTrue(meanCornerError(expected, refined) < meanCornerError(expected, approximate));
    }

    @Test
    void referenceArtworkAutoFixReducesCornerErrorAcrossGeneratedScenes(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("artwork.png");
        BufferedImage image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, new Color((x + y) % 256, y * 2, x * 2).getRGB());
            }
        }
        assertTrue(ImageIO.write(image, "png", artwork.toFile()));

        long[] seeds = {5235602387639883825L, 42, 123, 2026};
        List<String> measurements = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        BoardCornerRefiner refiner = new BoardCornerRefiner();
        ObjectMapper mapper = new ObjectMapper();
        for (long seed : seeds) {
            Path puzzle = directory.resolve("scene-" + seed);
            SyntheticPuzzle.generate(puzzle,
                    new SyntheticPuzzle.Options(2, 2, seed, artwork, 100, true,
                            SyntheticPuzzle.CutStyle.CLASSIC, 1.0));
            Path truthPath = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                    .resolve("scene-ground-truth.json");
            JsonNode truth = mapper.readTree(truthPath.toFile());
            List<Point> expected = new ArrayList<>();
            truth.path("reference")
                    .forEach(point -> expected.add(new Point(point.path("x").asInt(), point.path("y").asInt())));
            BufferedImage scene = ImageIO.read(truthPath.getParent().resolve("scene.png").toFile());
            for (int shift : new int[]{5, -5, 2}) {
                List<Point> rough = expected.stream()
                        .map(point -> new Point(point.x + shift, point.y + shift)).toList();
                List<Point> refined = refiner.refineReference(scene, rough);
                double before = meanCornerError(expected, rough);
                double after = meanCornerError(expected, refined);
                measurements.add(seed + ":" + shift + "="
                        + String.format(java.util.Locale.ROOT, "%.2f->%.2f", before, after));
                if ((shift == 2 ? after > before : after >= before) || (shift == 5 && after > 2.5)) {
                    failures.add("seed=" + seed + ", shift=" + shift + ", error=" + before + "->" + after
                            + ", expected=" + expected + ", refined=" + refined);
                }
            }
        }
        System.out.println("Reference auto-fix mean corner error: " + String.join(", ", measurements));
        assertTrue(failures.isEmpty(), "reference refinement must improve large offsets without worsening small ones: "
                + String.join("; ", failures));
    }

    @Test
    void referenceRefinementGeneralizesAcrossSceneConfigurations(@TempDir Path directory) throws Exception {
        Path artwork = directory.resolve("artwork.png");
        BufferedImage image = new BufferedImage(128, 128, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, new Color((x * 3 + y) % 256, (x + y * 2) % 256, x * 2).getRGB());
            }
        }
        assertTrue(ImageIO.write(image, "png", artwork.toFile()));
        BoardCornerRefiner refiner = new BoardCornerRefiner();
        ObjectMapper mapper = new ObjectMapper();
        double beforeTotal = 0;
        double afterTotal = 0;
        double shapeBeforeTotal = 0;
        double shapeAfterTotal = 0;
        int cases = 0;
        List<String> measurements = new ArrayList<>();
        long[] seeds = {7, 11, 77, 314, 999, 3001, 17, 81, 200, 445, 1201, 5927};
        for (int index = 0; index < seeds.length; index++) {
            long seed = seeds[index];
            SyntheticPuzzle.ReferenceStyle style = index % 2 == 0
                    ? SyntheticPuzzle.ReferenceStyle.BOX
                    : SyntheticPuzzle.ReferenceStyle.POSTER;
            double megapixels = index % 3 == 0 ? 0.5 : index % 3 == 1 ? 1.0 : 2.0;
            Path puzzle = directory.resolve("scene-" + seed);
            int rows = index < 6 ? 3 : 4;
            int columns = index < 6 ? 4 : 3;
            SyntheticPuzzle.generate(puzzle, new SyntheticPuzzle.Options(
                    rows, columns, seed, artwork, 70, true, SyntheticPuzzle.CutStyle.CLASSIC, megapixels,
                    SyntheticPuzzle.SceneArrangement.SPACED, false, style, SyntheticPuzzle.Manufacturer.RANDOM));
            Path truthPath = puzzle.resolve(SyntheticPuzzle.readGenerated(puzzle).annotationArtifacts())
                    .resolve("scene-ground-truth.json");
            JsonNode truth = mapper.readTree(truthPath.toFile());
            List<Point> expected = new ArrayList<>();
            truth.path("reference")
                    .forEach(point -> expected.add(new Point(point.path("x").asInt(), point.path("y").asInt())));
            BufferedImage scene = ImageIO.read(truthPath.getParent().resolve("scene.png").toFile());
            for (int[] shift : new int[][]{{5, 5}, {-5, -5}, {5, -5}, {-5, 5}}) {
                List<Point> rough = expected.stream()
                        .map(point -> new Point(point.x + shift[0], point.y + shift[1])).toList();
                double before = meanCornerError(expected, rough);
                double after = meanCornerError(expected, refiner.refineReference(scene, rough));
                beforeTotal += before;
                afterTotal += after;
                cases++;
                measurements.add(seed + ":" + shift[0] + "," + shift[1] + "="
                        + String.format(java.util.Locale.ROOT, "%.2f", after));
            }
            int[][] offsets = {{5, 3}, {-4, 4}, {-5, -4}, {4, -5}};
            List<Point> misshapen = new ArrayList<>();
            for (int corner = 0; corner < 4; corner++) {
                misshapen.add(new Point(expected.get(corner).x + offsets[corner][0],
                        expected.get(corner).y + offsets[corner][1]));
            }
            double shapeBefore = meanCornerError(expected, misshapen);
            double shapeAfter = meanCornerError(expected, refiner.refineReference(scene, misshapen));
            shapeBeforeTotal += shapeBefore;
            shapeAfterTotal += shapeAfter;
            measurements.add(seed + ":shape=" + String.format(java.util.Locale.ROOT, "%.2f", shapeAfter));
        }
        System.out.println("Reference evaluation mean corner errors: " + String.join(", ", measurements));
        System.out.printf(java.util.Locale.ROOT,
                "Reference evaluation means: translations %.2f->%.2f; shape %.2f->%.2f%n",
                beforeTotal / cases, afterTotal / cases, shapeBeforeTotal / seeds.length,
                shapeAfterTotal / seeds.length);
        assertTrue(afterTotal <= beforeTotal * 0.6, "evaluation mean error must improve substantially: "
                + beforeTotal / cases + "->" + afterTotal / cases);
        assertTrue(shapeAfterTotal <= shapeBeforeTotal, "misshapen selections must not worsen on average: "
                + shapeBeforeTotal / seeds.length + "->" + shapeAfterTotal / seeds.length);
    }

    @Test
    void referenceArtworkAutoFixFindsItsTexturedEdges() {
        BufferedImage image = new BufferedImage(300, 260, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(Color.GRAY);
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            for (int y = 60; y < 200; y++) {
                for (int x = 80; x < 220; x++) {
                    image.setRGB(x, y, new Color((x * 17 + y * 13) % 256,
                            (x * 7 + y * 19) % 256, (x * 11 + y * 5) % 256).getRGB());
                }
            }
        } finally {
            graphics.dispose();
        }
        List<Point> expected = List.of(
                new Point(80, 60),
                new Point(220, 60),
                new Point(220, 200),
                new Point(80, 200));
        List<Point> approximate = expected.stream()
                .map(point -> new Point(point.x + 5, point.y + 5))
                .toList();

        List<Point> refined = new BoardCornerRefiner().refineReference(image, approximate);

        double before = meanCornerError(expected, approximate);
        double after = meanCornerError(expected, refined);
        assertTrue(after < before && after <= 2.5,
                "reference corner refinement must improve truth agreement; error=" + before + "->" + after);
    }

    private static double meanCornerError(List<Point> expected, List<Point> actual) {
        double total = 0;
        for (int index = 0; index < expected.size(); index++) {
            total += expected.get(index).distance(actual.get(index));
        }
        return total / expected.size();
    }

    private static void assertNear(Point expected, Point actual) {
        assertTrue(expected.distance(actual) <= 1.5, "expected " + expected + " but was " + actual);
    }
}
