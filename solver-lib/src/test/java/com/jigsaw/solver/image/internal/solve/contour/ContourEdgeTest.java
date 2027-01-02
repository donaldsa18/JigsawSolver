package com.jigsaw.solver.image.internal.solve.contour;

import java.util.List;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ContourEdgeTest {
    @Test
    void matchesComplementaryContoursAcrossTranslationAndRotation() {
        var tab = profile(40, true);
        var hole = profile(40, false).stream()
                .map(point -> new ContourEdge.Sample(500 - point.y(), 700 + point.x())).toList();
        assertEquals(0, new ContourEdge(tab).distance(new ContourEdge(hole)), 1e-10);
        assertTrue(new ContourEdge(tab).distance(new ContourEdge(profile(55, false))) > 0);
        assertEquals(Double.POSITIVE_INFINITY, new ContourEdge(tab).distance(new ContourEdge(tab)));
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 100)));
        assertEquals(Double.POSITIVE_INFINITY, flat.distance(new ContourEdge(hole)));
    }

    @Test
    void distinguishesShallowGeneratedTabsFromRasterizedFlatEdges() {
        assertEquals(0, new ContourEdge(profile(15, true)).distance(new ContourEdge(profile(15, false))), 1e-12);
        var flat = new ContourEdge(List.of(new ContourEdge.Sample(0, 0),
                new ContourEdge.Sample(1, 50), new ContourEdge.Sample(0, 100)));
        assertEquals(Double.POSITIVE_INFINITY, flat.distance(new ContourEdge(profile(15, true))));
    }

    @Test
    void preservesTheOriginalDirectionalAllPointsDistance() {
        var first = profile(40, true);
        var second = List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(45, 50),
                new ContourEdge.Sample(0, 100));
        double sum = 0;
        for (var point : first) {
            sum += second.stream()
                    .mapToDouble(other -> Math.hypot(point.x() + other.x(), point.y() - (100 - other.y()))).min()
                    .orElseThrow();
        }
        assertEquals(sum / (length(first) + length(second)),
                new ContourEdge(first).distance(new ContourEdge(second)), 1e-12);
        assertTrue(Math.abs(new ContourEdge(first).distance(new ContourEdge(second))
                - new ContourEdge(second).distance(new ContourEdge(first))) > 0.001);
        assertThrows(IllegalArgumentException.class, () -> new ContourEdge(List.of(
                new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 0))));
    }

    @Test
    void colorAwareEdgesPreferMatchingArtworkWithoutChangingShapeOnlyEdges() {
        var tab = profile(40, true);
        var hole = profile(40, false);
        double[][] red = new double[6][3];
        double[][] blue = new double[6][3];
        for (int i = 0; i < red.length; i++) {
            red[i][1] = 180;
            blue[i][1] = 40;
        }
        var coloredTab = new ContourEdge(tab, red);
        var matching = new ContourEdge(hole, red);
        var different = new ContourEdge(hole, blue);
        assertTrue(coloredTab.distance(matching) < coloredTab.distance(different));
        assertEquals(new ContourEdge(tab).distance(new ContourEdge(hole)),
                coloredTab.distance(new ContourEdge(hole)), 1e-12);
    }

    public static List<ContourEdge.Sample> profile(double amplitude, boolean tab) {
        double x = tab ? -amplitude : amplitude;
        return List.of(new ContourEdge.Sample(0, 0), new ContourEdge.Sample(0, 30),
                new ContourEdge.Sample(x, 40), new ContourEdge.Sample(x, 60),
                new ContourEdge.Sample(0, 70), new ContourEdge.Sample(0, 100));
    }

    private static double length(List<ContourEdge.Sample> points) {
        double result = 0;
        for (int index = 1; index < points.size(); index++) {
            result += Math.hypot(points.get(index).x() - points.get(index - 1).x(),
                    points.get(index).y() - points.get(index - 1).y());
        }
        return result;
    }
}
