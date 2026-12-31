package com.jigsaw.solver.image.internal.synthetic;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Mat;
import org.opencv.core.Point;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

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

    private static Point project(Mat transform, double x, double y) {
        double[] m = new double[9];
        transform.get(0, 0, m);
        double w = m[6] * x + m[7] * y + m[8];
        return new Point((m[0] * x + m[1] * y + m[2]) / w,
                (m[3] * x + m[4] * y + m[5]) / w);
    }
}
