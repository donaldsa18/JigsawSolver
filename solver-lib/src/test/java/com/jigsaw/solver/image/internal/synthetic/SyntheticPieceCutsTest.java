package com.jigsaw.solver.image.internal.synthetic;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SyntheticPuzzle.CutStyle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SyntheticPieceCutsTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void cutsPartitionTheBoardIntoConnectedPiecesAndRetainTheirCenters() {
        for (CutStyle style : new CutStyle[]{CutStyle.CLASSIC, CutStyle.JITTERED_GRID, CutStyle.ROUNDED}) {
            for (long seed : new long[]{7, 42, 991}) {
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
                    movedJunction |= classic.get(row * 64, column * 64)[0] != jittered.get(row * 64, column * 64)[0];
                }
            }
            assertTrue(movedJunction, "Jitter must move grid junctions, not only change tab sizes");
        } finally {
            classic.release();
            repeat.release();
            jittered.release();
        }
    }

    @Test
    void foregroundMaskMatchesUnionOfAllPlacedLabels() {
        for (CutStyle style : new CutStyle[]{CutStyle.CLASSIC, CutStyle.JITTERED_GRID, CutStyle.ROUNDED}) {
            Mat labels = SyntheticPieceCuts.labels(4, 5, style, new Random(42));
            Mat original = labels.clone();
            try {
                for (List<Integer> missing : List.of(List.<Integer>of(), List.of(1, 5, 6, 12, 20),
                        java.util.stream.IntStream.rangeClosed(1, 20).boxed().toList())) {
                    Mat expected = Mat.zeros(labels.size(), org.opencv.core.CvType.CV_8UC1);
                    Mat piece = new Mat();
                    Mat actual = null;
                    try {
                        for (int id = 1; id <= 20; id++) {
                            if (!missing.contains(id)) {
                                Core.compare(labels, new Scalar(id), piece, Core.CMP_EQ);
                                Core.bitwise_or(expected, piece, expected);
                            }
                        }
                        actual = SyntheticPuzzleGenerator.placedForeground(labels, missing, 20);
                        assertEquals(0, Core.norm(expected, actual, Core.NORM_INF), style + " " + missing);
                        assertEquals(0, Core.norm(labels, original, Core.NORM_INF));
                    } finally {
                        expected.release();
                        piece.release();
                        if (actual != null) {
                            actual.release();
                        }
                    }
                }
            } finally {
                original.release();
                labels.release();
            }
        }
    }

    @Test
    void foregroundMaskIgnoresUnassignedLabelsInNoncontiguousViews() {
        Mat parent = new Mat(2, 7, CvType.CV_32SC1);
        Mat labels = parent.submat(new Rect(1, 0, 5, 2));
        Mat expected = Mat.zeros(2, 5, CvType.CV_8UC1);
        Mat piece = new Mat();
        Mat actual = null;
        try {
            labels.put(0, 0, new int[]{-1, 0, 1, 2, 21});
            labels.put(1, 0, new int[]{1, 2, 0, 21, -1});
            Core.compare(labels, new Scalar(1), piece, Core.CMP_EQ);
            Core.bitwise_or(expected, piece, expected);
            actual = SyntheticPuzzleGenerator.placedForeground(labels, List.of(2), 20);
            assertEquals(0, Core.norm(expected, actual, Core.NORM_INF));
        } finally {
            if (actual != null) {
                actual.release();
            }
            piece.release();
            expected.release();
            labels.release();
            parent.release();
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
