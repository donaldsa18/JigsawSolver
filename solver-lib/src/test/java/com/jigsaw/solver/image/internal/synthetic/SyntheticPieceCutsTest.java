package com.jigsaw.solver.image.internal.synthetic;

import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;
import nu.pattern.OpenCV;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyntheticPieceCutsTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void cutsPartitionTheBoardIntoConnectedPiecesAndRetainTheirCenters() {
        for (CutStyle style : new CutStyle[] {CutStyle.CLASSIC, CutStyle.JITTERED_GRID, CutStyle.ROUNDED}) {
            for (long seed : new long[] {7, 42, 991}) {
                Mat labels = SyntheticPieceCuts.labels(6, 8, style, new Random(seed));
                Mat mask = new Mat();
                Mat components = new Mat();
                try {
                    assertTrue(Core.minMaxLoc(labels).minVal >= 1, style + " must leave no unowned pixels");
                    assertEquals(48, Core.minMaxLoc(labels).maxVal);
                    for (int id = 1; id <= 48; id++) {
                        assertEquals(id, labels.get((id - 1) / 8 * 64 + 32, (id - 1) % 8 * 64 + 32)[0]);
                        Core.compare(labels, new Scalar(id), mask, Core.CMP_EQ);
                        assertEquals(2, Imgproc.connectedComponents(mask, components),
                                style + " must not split piece " + id);
                        assertTrue(Core.countNonZero(mask) > 64 * 64 * 0.35);
                    }
                    for (int x = 0; x < labels.cols(); x++) {
                        assertTrue(labels.get(0, x)[0] <= 8);
                        assertTrue(labels.get(labels.rows() - 1, x)[0] > 40);
                    }
                    for (int y = 0; y < labels.rows(); y++) {
                        assertEquals(0, ((int) labels.get(y, 0)[0] - 1) % 8);
                        assertEquals(7, ((int) labels.get(y, labels.cols() - 1)[0] - 1) % 8);
                    }
                } finally {
                    labels.release();
                    mask.release();
                    components.release();
                }
            }
        }
    }

    @Test
    void classicTabsHaveNarrowNecksAndDistinctProfiles() {
        var profiles = new HashSet<String>();
        for (int seed = 0; seed < 32; seed++) {
            var edge = SyntheticPieceCuts.tabbedEdge(new Point(0, 0), new Point(64, 0),
                    new Random(seed), false);
            double top = edge.stream().mapToDouble(point -> Math.abs(point.y)).max().orElseThrow();
            double sign = edge.stream().max(java.util.Comparator.comparingDouble(point -> Math.abs(point.y)))
                    .orElseThrow().y > 0 ? 1 : -1;
            double neck = sectionWidth(edge, sign * top * 0.2);
            double head = sectionWidth(edge, sign * top * 0.7);
            assertTrue(head > neck * 1.2, "The head must be wider than the neck");
            profiles.add(edge.stream().map(point -> Math.round(point.x) + "," + Math.round(point.y))
                    .collect(java.util.stream.Collectors.joining(";")));
        }
        assertTrue(profiles.size() >= 28, "Cuts must vary beyond the old few circular profiles");
    }

    @Test
    void stylesAreRepeatableAndJitteredCutsChangeThePieceBodies() {
        Mat classic = SyntheticPieceCuts.labels(4, 5, CutStyle.CLASSIC, new Random(42));
        Mat repeat = SyntheticPieceCuts.labels(4, 5, CutStyle.CLASSIC, new Random(42));
        Mat jittered = SyntheticPieceCuts.labels(4, 5, CutStyle.JITTERED_GRID, new Random(42));
        try {
            assertEquals(0, Core.norm(classic, repeat, Core.NORM_INF));
            assertTrue(Core.norm(classic, jittered, Core.NORM_L1) > 0);
            boolean movedJunction = false;
            for (int row = 1; row < 4; row++) {
                for (int column = 1; column < 5; column++) {
                    movedJunction |= classic.get(row * 64, column * 64)[0]
                            != jittered.get(row * 64, column * 64)[0];
                }
            }
            assertTrue(movedJunction, "Jitter must move grid junctions, not only change tab sizes");
        } finally {
            classic.release();
            repeat.release();
            jittered.release();
        }
    }

    private static double sectionWidth(java.util.List<Point> edge, double y) {
        var intersections = new ArrayList<Double>();
        for (int index = 1; index < edge.size(); index++) {
            Point a = edge.get(index - 1);
            Point b = edge.get(index);
            if ((a.y < y && b.y >= y) || (b.y < y && a.y >= y)) {
                intersections.add(a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y));
            }
        }
        assertEquals(2, intersections.size(), "The tab cross-section must be a single interval");
        return Math.abs(intersections.get(1) - intersections.get(0));
    }
}
