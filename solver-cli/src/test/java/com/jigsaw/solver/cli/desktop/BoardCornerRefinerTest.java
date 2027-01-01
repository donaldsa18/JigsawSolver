package com.jigsaw.solver.cli.desktop;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Polygon;
import java.awt.image.BufferedImage;
import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoardCornerRefinerTest {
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
