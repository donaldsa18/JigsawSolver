package com.jigsaw.solver.image.internal.synthetic;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Point3;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Appearance-only treatment of printed piece faces in tabletop coordinates. */
final class SceneSurface {
    private SceneSurface() {
    }

    static void paint(Mat image, Mat mask, SyntheticScene.PointLight light, Point3 eye,
            int originX, int originY, long seed, String id, int scale, boolean gloss, boolean print) {
        Rect bounds = Imgproc.boundingRect(mask);
        if (bounds.empty()) {
            return;
        }
        Mat colors = image.submat(bounds);
        Mat shape = mask.submat(bounds);
        Mat interior = new Mat();
        Mat kernel = Mat.ones(2 * scale + 1, 2 * scale + 1, CvType.CV_8UC1);
        try {
            Imgproc.erode(shape, interior, kernel, new Point(-1, -1), 1,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            byte[] pixels = new byte[bounds.width * bounds.height * 3];
            byte[] coverage = new byte[bounds.width * bounds.height];
            byte[] inner = new byte[coverage.length];
            colors.get(0, 0, pixels);
            shape.get(0, 0, coverage);
            interior.get(0, 0, inner);
            long piece = mix(seed ^ id.hashCode() * 0x9e3779b97f4a7c15L);
            double tiltX = unit(piece) * 0.13;
            double tiltY = unit(mix(piece)) * 0.13;
            double normal = Math.sqrt(1 + tiltX * tiltX + tiltY * tiltY);
            double shade = unit(mix(piece + 1)) * 0.025;
            for (int y = 0; y < bounds.height; y++) {
                for (int x = 0; x < bounds.width; x++) {
                    int i = y * bounds.width + x;
                    if (coverage[i] == 0) {
                        continue;
                    }
                    double px = originX + bounds.x + x + 0.5;
                    double py = originY + bounds.y + y + 0.5;
                    double shine = gloss ? specular(light, eye, px, py, tiltX, tiltY, normal) : 0;
                    double grain = print
                            ? unit(mix(piece ^ ((long) (bounds.x + x) << 32)
                                    ^ (bounds.y + y))) * 2.2
                            : 0;
                    double bevel = print && inner[i] == 0
                            ? bevel(coverage, bounds.width, bounds.height,
                                    x, y, light.x() - px, light.y() - py, scale)
                            : 0;
                    for (int c = 0; c < 3; c++) {
                        int index = i * 3 + c;
                        double value = Byte.toUnsignedInt(pixels[index]);
                        value = value * (1 + (print ? shade : 0) + bevel) + grain;
                        value += shine * (1 - value / 255.0);
                        pixels[index] = (byte) Math.max(0, Math.min(255, Math.round(value)));
                    }
                }
            }
            colors.put(0, 0, pixels);
        } finally {
            colors.release();
            shape.release();
            interior.release();
            kernel.release();
        }
    }

    private static double specular(SyntheticScene.PointLight light, Point3 eye, double x, double y,
            double nx, double ny, double normal) {
        double response = 0.5 * specularFrom(light, eye, x, y, nx, ny, normal, light.x(), light.y());
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                response += 0.125 * specularFrom(light, eye, x, y, nx, ny, normal,
                        light.x() + sx * light.radius(), light.y() + sy * light.radius());
            }
        }
        return response;
    }

    private static double specularFrom(SyntheticScene.PointLight light, Point3 eye, double x, double y,
            double nx, double ny, double normal, double lightX, double lightY) {
        double lx = lightX - x;
        double ly = lightY - y;
        double lz = light.height();
        double llen = Math.sqrt(lx * lx + ly * ly + lz * lz);
        double vx = eye.x - x;
        double vy = eye.y - y;
        double vz = eye.z;
        double vlen = Math.sqrt(vx * vx + vy * vy + vz * vz);
        double hx = lx / llen + vx / vlen;
        double hy = ly / llen + vy / vlen;
        double hz = lz / llen + vz / vlen;
        double hlen = Math.sqrt(hx * hx + hy * hy + hz * hz);
        double dot = Math.max(0, (nx * hx + ny * hy + hz) / (normal * hlen));
        return 62 * Math.pow(dot, 30);
    }

    private static double bevel(byte[] mask, int width, int height, int x, int y, double lx, double ly, int scale) {
        int left = mask[y * width + Math.max(0, x - scale)] == 0 || x < scale ? 1 : 0;
        int right = mask[y * width + Math.min(width - 1, x + scale)] == 0 || x + scale >= width ? 1 : 0;
        int top = mask[Math.max(0, y - scale) * width + x] == 0 || y < scale ? 1 : 0;
        int bottom = mask[Math.min(height - 1, y + scale) * width + x] == 0 || y + scale >= height ? 1 : 0;
        double length = Math.max(1, Math.hypot(lx, ly));
        return 0.09 * ((left - right) * lx + (top - bottom) * ly) / length - 0.025;
    }

    static void seams(Mat image, Mat foreground, Mat seams, int scale, SyntheticScene.PointLight light) {
        Mat interior = new Mat();
        Mat kernel = Mat.ones(2 * scale + 1, 2 * scale + 1, CvType.CV_8UC1);
        try {
            Imgproc.erode(foreground, interior, kernel, new Point(-1, -1), 1,
                    Core.BORDER_CONSTANT, Scalar.all(0));
            int width = image.cols();
            int height = image.rows();
            byte[] colors = new byte[width * height * 3];
            byte[] lines = new byte[width * height];
            byte[] inside = new byte[lines.length];
            image.get(0, 0, colors);
            seams.get(0, 0, lines);
            interior.get(0, 0, inside);
            double dx = light.x() - width / 2.0;
            double dy = light.y() - height / 2.0;
            int sx = Math.abs(dx) >= Math.abs(dy) ? (dx < 0 ? -scale : scale) : 0;
            int sy = sx == 0 ? (dy < 0 ? -scale : scale) : 0;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int i = y * width + x;
                    if (inside[i] == 0) {
                        continue;
                    }
                    int sourceX = x - sx;
                    int sourceY = y - sy;
                    boolean highlight = sourceX >= 0 && sourceX < width && sourceY >= 0 && sourceY < height
                            && lines[sourceY * width + sourceX] != 0;
                    double factor = lines[i] != 0 ? 0.69 : highlight ? 1.10 : 1;
                    for (int c = 0; c < 3 && factor != 1; c++) {
                        int index = i * 3 + c;
                        colors[index] = (byte) Math.min(255, Math.round(Byte.toUnsignedInt(colors[index]) * factor));
                    }
                }
            }
            image.put(0, 0, colors);
        } finally {
            interior.release();
            kernel.release();
        }
    }

    private static long mix(long value) {
        value = (value ^ (value >>> 30)) * 0xbf58476d1ce4e5b9L;
        value = (value ^ (value >>> 27)) * 0x94d049bb133111ebL;
        return value ^ (value >>> 31);
    }

    private static double unit(long value) {
        return (value >>> 11) * 0x1.0p-52 - 1;
    }
}
