package com.jigsaw.solver.image.internal.synthetic;

import org.opencv.core.Core;
import org.opencv.core.Mat;

/** Room finishes sampled in floor coordinates, before furniture and shadows are composited. */
final class SceneRoom {
    private SceneRoom() {
    }

    static void render(Mat photo, Mat floor, double ppc, long seed, double wallBottom, double baseboardTop) {
        Mat inverse = new Mat();
        try {
            Core.invert(floor, inverse);
            double[] m = new double[9];
            inverse.get(0, 0, m);
            byte[] row = new byte[photo.cols() * 3];
            for (int y = 0; y < photo.rows(); y++) {
                for (int x = 0; x < photo.cols(); x++) {
                    double b;
                    double g;
                    double r;
                    if (y < baseboardTop) {
                        double texture = 2 * Math.sin(x * 0.027 + seed) * Math.sin(y * 0.031);
                        b = 187 + texture;
                        g = 202 + texture;
                        r = 211 + texture;
                    } else if (y < wallBottom) {
                        double moulding = y < baseboardTop + 2 ? -13 : y > wallBottom - 2 ? -20 : 0;
                        b = 212 + moulding;
                        g = 221 + moulding;
                        r = 224 + moulding;
                    } else {
                        double w = m[6] * x + m[7] * y + m[8];
                        double px = w > 1e-9 ? (m[0] * x + m[1] * y + m[2]) / w / ppc : 0;
                        double py = w > 1e-9 ? (m[3] * x + m[4] * y + m[5]) / w / ppc : 0;
                        double plank = Math.floor(px / 18);
                        double edge = px / 18 - plank;
                        double joint = py / 95 + (Math.floorMod((long) plank, 2) * 0.5);
                        double seam = edge < 0.012 || joint - Math.floor(joint) < 0.006 ? -24 : 0;
                        double grain = 3 * Math.sin(px * 2.2 + Math.sin(py * 0.05))
                                + 2 * Math.sin(px * 5.3 + py * 0.025);
                        double tone = 8 * Math.sin(plank * 2.37 + seed * 0.17) + grain + seam;
                        b = 115 + tone;
                        g = 151 + tone;
                        r = 179 + tone;
                    }
                    row[3 * x] = (byte) Math.max(0, Math.min(255, Math.round(b)));
                    row[3 * x + 1] = (byte) Math.max(0, Math.min(255, Math.round(g)));
                    row[3 * x + 2] = (byte) Math.max(0, Math.min(255, Math.round(r)));
                }
                photo.put(y, 0, row);
            }
        } finally {
            inverse.release();
        }
    }
}
