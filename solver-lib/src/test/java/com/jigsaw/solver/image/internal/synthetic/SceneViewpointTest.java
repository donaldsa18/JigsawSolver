package com.jigsaw.solver.image.internal.synthetic;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneViewpointTest {
    @BeforeAll
    static void loadRuntime() {
        OpenCV.loadLocally();
    }

    @Test
    void planeTransformMatchesRolledPinholeAtBothHeights() {
        var camera = new SyntheticScene.Camera(1600, 1200, 900, 600, 400, 900, 1050, 1.1, 0.02);
        for (double height : new double[]{0, 50}) {
            Mat transform = camera.transform(height);
            try {
                double[] view = camera.view(200, 300, height);
                Point actual = project(transform, 200, 300);
                assertEquals(800 + 900 * view[0] / view[2], actual.x, 1e-8);
                assertEquals(600 + 900 * view[1] / view[2], actual.y, 1e-8);
                Point hidden = camera.hiddenPoint(200, 300, height);
                Mat table = camera.transform(0);
                try {
                    Point footprint = project(table, hidden.x, hidden.y);
                    assertEquals(actual.x, footprint.x, 1e-8);
                    assertEquals(actual.y, footprint.y, 1e-8);
                } finally {
                    table.release();
                }
            } finally {
                transform.release();
            }
        }
        assertNotEquals(camera.view(200, 300, 0)[2], camera.view(200, 300, 50)[2]);
    }

    @Test
    void frameKeepsDeskVisibleWithRoomAboveItAcrossSeedsAndResolutions() {
        Rect table = new Rect(320, 320, 240, 120);
        var corners = List.of(new Point(320, 320), new Point(560, 320),
                new Point(560, 440), new Point(320, 440));
        for (int width : new int[]{632, 1264}) {
            int height = width * 3 / 4;
            for (long seed : new long[]{42, 43}) {
                var camera = SyntheticScene.camera(table, width, height, 2, corners,
                        new Rect(480, 330, 60, 40), 8, seed);
                Mat transform = camera.transform(0);
                try {
                    Point farLeft = project(transform, 320, 320);
                    Point farRight = project(transform, 560, 320);
                    double farEdgeY = (farLeft.y + farRight.y) / (2 * height);
                    assertTrue(farEdgeY > 0.31 && farEdgeY < 0.38, "far edge: " + farEdgeY);
                    for (Point corner : corners) {
                        Point photo = project(transform, corner.x, corner.y);
                        assertTrue(photo.x >= 0 && photo.x < width && photo.y >= 0 && photo.y < height);
                    }
                } finally {
                    transform.release();
                }
            }
        }
    }

    @Test
    void frameContainsDeskAndRaisedBoxAcrossSupportedDeskSizes() {
        int[][] sizes = {{120, 60}, {140, 70}, {160, 80}, {180, 80}, {200, 80}};
        for (int[] size : sizes) {
            Rect table = new Rect(320, 320, size[0] * 2, size[1] * 2);
            var corners = List.of(new Point(table.x, table.y),
                    new Point(table.x + table.width, table.y),
                    new Point(table.x + table.width, table.y + table.height),
                    new Point(table.x, table.y + table.height));
            Rect box = new Rect(table.x + table.width - 90, table.y + 8, 86, 60);
            for (long seed : new long[]{-1, 0, 42, 43, 12345}) {
                var camera = SyntheticScene.camera(table, 632, 474, 2, corners, box, 12, seed);
                Mat tableTransform = camera.transform(0);
                Mat topTransform = camera.transform(12);
                try {
                    for (Point corner : corners) {
                        assertInFrame(project(tableTransform, corner.x, corner.y), 632, 474);
                    }
                    for (Point corner : List.of(new Point(box.x, box.y),
                            new Point(box.x + box.width, box.y),
                            new Point(box.x + box.width, box.y + box.height),
                            new Point(box.x, box.y + box.height))) {
                        assertInFrame(project(topTransform, corner.x, corner.y), 632, 474);
                    }
                } finally {
                    tableTransform.release();
                    topTransform.release();
                }
            }
        }
    }

    @Test
    void frameClampsVerticalBiasForHeightLimitedGeometry() {
        Rect table = new Rect(320, 320, 200, 600);
        var corners = List.of(new Point(320, 320), new Point(520, 320),
                new Point(520, 920), new Point(320, 920));
        var camera = SyntheticScene.camera(table, 632, 474, 2, corners,
                new Rect(440, 330, 60, 40), 8, 42);
        Mat transform = camera.transform(0);
        try {
            double nearY = project(transform, 320, 920).y;
            assertTrue(nearY > 0.95 * 474 && nearY < 474, "near edge: " + nearY);
            for (Point corner : corners) {
                assertInFrame(project(transform, corner.x, corner.y), 632, 474);
            }
        } finally {
            transform.release();
        }
    }

    private static void assertInFrame(Point point, int width, int height) {
        assertTrue(point.x >= 0 && point.x < width && point.y >= 0 && point.y < height,
                "outside frame: " + point);
    }

    private static Point project(Mat transform, double x, double y) {
        double[] m = new double[9];
        transform.get(0, 0, m);
        double w = m[6] * x + m[7] * y + m[8];
        return new Point((m[0] * x + m[1] * y + m[2]) / w,
                (m[3] * x + m[4] * y + m[5]) / w);
    }
}
