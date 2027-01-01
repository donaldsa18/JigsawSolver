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
            List<Point> rough = expected.stream().map(point -> new Point(point.x + 5, point.y + 5)).toList();

            List<Point> refined = refiner.refineReference(scene, rough);

            double before = meanCornerError(expected, rough);
            double after = meanCornerError(expected, refined);
            measurements.add(seed + "=" + String.format(java.util.Locale.ROOT, "%.2f->%.2f", before, after));
            assertTrue(after < before && after <= 2.5,
                    "reference corner refinement must improve truth agreement; seed=" + seed
                            + ", error=" + before + "->" + after + ", refined=" + refined);
        }
        System.out.println("Reference auto-fix mean corner error: " + String.join(", ", measurements));
    }

    private static double meanCornerError(List<Point> expected, List<Point> actual) {
        double total = 0;
        for (int index = 0; index < 4; index++) {
            total += expected.get(index).distance(actual.get(index));
        }
        return total / 4;
    }

    private static void assertNear(Point expected, Point actual) {
        assertTrue(expected.distance(actual) <= 1.5, "expected " + expected + " but was " + actual);
    }
}
