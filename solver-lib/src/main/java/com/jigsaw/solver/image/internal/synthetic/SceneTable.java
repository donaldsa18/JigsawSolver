package com.jigsaw.solver.image.internal.synthetic;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

/** Seeded furniture proportions and projected wooden construction, in centimetres. */
final class SceneTable {
    enum Style {
        COFFEE, DINING, FARMHOUSE, WRITING_DESK, SLATTED_COFFEE, PINE_COFFEE, TRESTLE_DINING, TRADITIONAL_DINING, PANEL_COFFEE, SQUARE_COFFEE, OAK_END_DINING
    }

    record Model(Style style, double widthCm, double depthCm, double heightCm, double thicknessCm,
            double cornerRadiusCm, double legWidthCm, double footWidthCm, double legInsetCm,
            double splayCm, double shelfHeightCm, double apronHeightCm) {
        int pixelWidth(double ppc) {
            return (int) Math.round(Math.round(depthCm * ppc) * widthCm / depthCm);
        }
    }

    private SceneTable() {
    }

    static List<Model> candidates(long seed) {
        List<Style> styles = new ArrayList<>(List.of(Style.values()));
        Collections.shuffle(styles, new Random(seed ^ 0x5441424c45545950L));
        List<Model> models = new ArrayList<>();
        for (Style style : styles) {
            List<SceneDimensions.TableSize> sizes = switch (style) {
                case COFFEE -> List.of(new SceneDimensions.TableSize(90, 55), new SceneDimensions.TableSize(118, 78));
                case DINING -> List.of(new SceneDimensions.TableSize(120, 60), new SceneDimensions.TableSize(140, 70),
                        new SceneDimensions.TableSize(140, 78), new SceneDimensions.TableSize(160, 80),
                        new SceneDimensions.TableSize(180, 80), new SceneDimensions.TableSize(200, 80));
                case FARMHOUSE ->
                    List.of(new SceneDimensions.TableSize(152, 95), new SceneDimensions.TableSize(223, 95));
                case WRITING_DESK -> List.of(new SceneDimensions.TableSize(155, 65));
                case SLATTED_COFFEE -> List.of(new SceneDimensions.TableSize(140, 60));
                case PINE_COFFEE -> List.of(new SceneDimensions.TableSize(100, 75));
                case TRESTLE_DINING -> List.of(new SceneDimensions.TableSize(160, 81),
                        new SceneDimensions.TableSize(235, 100));
                case TRADITIONAL_DINING -> List.of(new SceneDimensions.TableSize(155, 87),
                        new SceneDimensions.TableSize(215, 87));
                case PANEL_COFFEE -> List.of(new SceneDimensions.TableSize(90, 55));
                case SQUARE_COFFEE -> List.of(new SceneDimensions.TableSize(90, 90));
                case OAK_END_DINING -> List.of(new SceneDimensions.TableSize(220, 100));
            };
            for (SceneDimensions.TableSize size : sizes) {
                models.add(model(style, size.width(), size.depth()));
            }
        }
        return List.copyOf(models);
    }

    private static Model model(Style style, double width, double depth) {
        return switch (style) {
            case COFFEE -> new Model(style, width, depth, 45, 5, 0.6, 5, 5, 4, 0, 16, 0);
            case DINING -> new Model(style, width, depth, 74, 2.5, 5, 4.5, 2.5, 7, 4, 0, 0);
            case FARMHOUSE -> new Model(style, width, depth, 75, 3, 1, 7, 7, 6, 0, 0, 9);
            case WRITING_DESK -> new Model(style, width, depth, 74, 3, 0.8, 4.5, 3.5, 5, 0, 0, 6);
            case SLATTED_COFFEE -> new Model(style, width, depth, 37, 3, 8, 4.5, 4.5, 5, 0, 12, 0);
            case PINE_COFFEE -> new Model(style, width, depth, 48, 3, 0.6, 6, 6, 5, 0, 12, 6);
            case TRESTLE_DINING -> new Model(style, width, depth, 74, 3, 0.8, 7, 5, 18,
                    depth / 2 - 18 - 3.5, 0, 0);
            case TRADITIONAL_DINING -> new Model(style, width, depth, 74, 3, 1, 5, 3.5, 6, 0, 0, 8);
            case PANEL_COFFEE -> new Model(style, width, depth, 40, 3, 0.6, 3, 3, 4, 0, 10, 0);
            case SQUARE_COFFEE -> new Model(style, width, depth, 46, 3, 0.6, 4.5, 4.5, 5, 0, 15, 6);
            case OAK_END_DINING -> new Model(style, width, depth, 74, 4, 0.8, 10, 10, 18, 0, 0, 0);
        };
    }

    static Point foot(Point leg, Rect table, double ppc, Model model) {
        double dx = model.style() == Style.TRESTLE_DINING
                ? 0
                : Math.signum(leg.x - table.x - table.width / 2.0) * model.splayCm() * ppc;
        double dy = Math.signum(leg.y - table.y - table.height / 2.0) * model.splayCm() * ppc;
        return new Point(leg.x + dx, leg.y + dy);
    }

    static void drawWoodFrame(Mat photo, SyntheticScene.Camera camera, Rect table, List<Point> legs,
            double ppc, Model model, SyntheticScene.PointLight light) {
        if (model.style() == Style.PANEL_COFFEE) {
            drawPanelFrame(photo, camera, legs, ppc, model, light);
            return;
        }
        for (int i = 0; i < 2; i++) {
            drawWoodLeg(photo, camera, table, legs.get(i), ppc, model, light);
        }
        if (model.apronHeightCm() > 0) {
            drawRails(photo, camera, table, ppc, model, light,
                    -model.thicknessCm() * ppc, model.apronHeightCm() * ppc);
        }
        if (model.shelfHeightCm() > 0) {
            double inset = (model.legInsetCm() + model.legWidthCm() / 2) * ppc;
            double z = -(model.heightCm() - model.shelfHeightCm()) * ppc;
            double width = table.width - 2 * inset;
            double depth = table.height - 2 * inset;
            int slats = model.style() == Style.SLATTED_COFFEE ? 12 : 1;
            for (int i = 0; i < slats; i++) {
                Point centre = new Point(table.x + inset + (i + 0.5) * width / slats,
                        table.y + table.height / 2.0);
                double slatWidth = width / slats * (slats == 1 ? 1 : 0.7);
                drawPrism(photo, camera, centre, centre, slatWidth, depth, slatWidth, depth,
                        z, z - 1.8 * ppc, wood(model), light, ppc);
            }
            if (model.style() == Style.PINE_COFFEE) {
                drawRails(photo, camera, table, ppc, model, light, z + 3 * ppc, 3 * ppc);
            }
        }
        if (model.style() == Style.TRESTLE_DINING || model.style() == Style.OAK_END_DINING) {
            drawTrestleRails(photo, camera, table, ppc, model, light);
        }
        for (int i = 2; i < legs.size(); i++) {
            drawWoodLeg(photo, camera, table, legs.get(i), ppc, model, light);
        }
    }

    private static void drawWoodLeg(Mat photo, SyntheticScene.Camera camera, Rect table, Point leg,
            double ppc, Model model, SyntheticScene.PointLight light) {
        drawPrism(photo, camera, leg, foot(leg, table, ppc, model),
                model.legWidthCm() * ppc, model.legWidthCm() * ppc,
                model.footWidthCm() * ppc, model.footWidthCm() * ppc,
                -model.thicknessCm() * ppc, -model.heightCm() * ppc, wood(model), light, ppc);
    }

    private static Scalar wood(Model model) {
        return switch (model.style()) {
            case COFFEE, SLATTED_COFFEE, PANEL_COFFEE -> new Scalar(65, 88, 108);
            case SQUARE_COFFEE, PINE_COFFEE -> new Scalar(210, 215, 220);
            case TRESTLE_DINING, TRADITIONAL_DINING -> new Scalar(28, 30, 32);
            case FARMHOUSE -> new Scalar(80, 105, 130);
            default -> new Scalar(125, 161, 185);
        };
    }

    private static void drawPanelFrame(Mat photo, SyntheticScene.Camera camera, List<Point> legs,
            double ppc, Model model, SyntheticScene.PointLight light) {
        double left = legs.get(0).x;
        double right = legs.get(1).x;
        double centreY = (legs.get(0).y + legs.get(2).y) / 2;
        double beam = model.legWidthCm() * ppc;
        double depth = legs.get(2).y - legs.get(0).y + beam;
        double topZ = -model.thicknessCm() * ppc;
        double floorZ = -model.heightCm() * ppc;
        double shelfZ = floorZ + model.shelfHeightCm() * ppc;
        for (double x : new double[]{left, right}) {
            Point centre = new Point(x, centreY);
            drawPrism(photo, camera, centre, centre, beam, depth, beam, depth,
                    topZ, floorZ, wood(model), light, ppc);
        }
        Point centre = new Point((left + right) / 2, centreY);
        drawPrism(photo, camera, centre, centre, right - left + beam, depth,
                right - left + beam, depth, shelfZ, shelfZ - 3 * ppc, wood(model), light, ppc);
        drawPrism(photo, camera, centre, centre, beam, depth, beam, depth,
                topZ, shelfZ, wood(model), light, ppc);
    }

    private static void drawRails(Mat photo, SyntheticScene.Camera camera, Rect table,
            double ppc, Model model, SyntheticScene.PointLight light, double topZ, double height) {
        double inset = (model.legInsetCm() + model.legWidthCm() / 2) * ppc;
        double left = table.x + inset;
        double right = table.x + table.width - inset;
        double far = table.y + inset;
        double near = table.y + table.height - inset;
        double centreX = (left + right) / 2;
        double centreY = (far + near) / 2;
        double beam = 2 * ppc;
        double[][] rails = {
                {centreX, far + beam / 2, right - left, beam},
                {left + beam / 2, centreY, beam, near - far},
                {right - beam / 2, centreY, beam, near - far},
                {centreX, near - beam / 2, right - left, beam}
        };
        for (double[] rail : rails) {
            Point centre = new Point(rail[0], rail[1]);
            drawPrism(photo, camera, centre, centre, rail[2], rail[3], rail[2], rail[3],
                    topZ, topZ - height, wood(model), light, ppc);
        }
    }

    private static void drawTrestleRails(Mat photo, SyntheticScene.Camera camera, Rect table,
            double ppc, Model model, SyntheticScene.PointLight light) {
        double inset = model.legInsetCm() * ppc;
        double left = table.x + inset;
        double right = table.x + table.width - inset;
        double centreY = table.y + table.height / 2.0;
        double floor = -model.heightCm() * ppc;
        for (double x : new double[]{left, right}) {
            Point centre = new Point(x, centreY);
            double depth = table.height - 2 * inset + model.footWidthCm() * ppc;
            drawPrism(photo, camera, centre, centre, 8 * ppc, depth, 8 * ppc, depth,
                    floor + 4 * ppc, floor, wood(model), light, ppc);
            drawPrism(photo, camera, centre, centre, 8 * ppc, depth, 8 * ppc, depth,
                    floor + 31 * ppc, floor + 25 * ppc, wood(model), light, ppc);
        }
        Point centre = new Point((left + right) / 2, centreY);
        drawPrism(photo, camera, centre, centre, right - left, 6 * ppc, right - left, 6 * ppc,
                floor + 31 * ppc, floor + 25 * ppc, wood(model), light, ppc);
    }

    private static void drawPrism(Mat photo, SyntheticScene.Camera camera, Point top, Point foot,
            double topWidth, double topDepth, double footWidth, double footDepth,
            double topZ, double footZ, Scalar wood, SyntheticScene.PointLight light, double ppc) {
        List<Point> upper = corners(top, topWidth, topDepth);
        List<Point> lower = corners(foot, footWidth, footDepth);
        Mat topTransform = camera.transform(topZ);
        Mat footTransform = camera.transform(footZ);
        try {
            Point[] a = SyntheticScene.projectPoints(upper, topTransform);
            Point[] b = SyntheticScene.projectPoints(lower, footTransform);
            for (int i = 0; i < 4; i++) {
                int j = (i + 1) % 4;
                double nx = upper.get(j).y - upper.get(i).y;
                double ny = upper.get(i).x - upper.get(j).x;
                double norm = Math.hypot(nx, ny);
                nx /= norm;
                ny /= norm;
                if (nx * (camera.eyeX() - top.x) + ny * (camera.eyeY() - top.y) <= 0) {
                    continue;
                }
                double lighting = 0.58 + 0.35 * light.irradiance(top.x, top.y, topZ, nx, ny, 0);
                // Narrow strips keep the wood grain attached to the projected face.
                for (int strip = 0; strip < 12; strip++) {
                    double t0 = strip / 12.0;
                    double t1 = (strip + 1) / 12.0;
                    double grain = 1 + 0.035 * Math.sin((top.x / ppc + strip * 0.7) * 2.1);
                    fill(photo, List.of(interpolate(a[i], a[j], t0), interpolate(a[i], a[j], t1),
                            interpolate(b[i], b[j], t1), interpolate(b[i], b[j], t0)), wood, lighting * grain);
                }
            }
            fill(photo, List.of(a), wood, 0.85);
        } finally {
            topTransform.release();
            footTransform.release();
        }
    }

    private static List<Point> corners(Point centre, double width, double depth) {
        return List.of(new Point(centre.x - width / 2, centre.y - depth / 2),
                new Point(centre.x + width / 2, centre.y - depth / 2),
                new Point(centre.x + width / 2, centre.y + depth / 2),
                new Point(centre.x - width / 2, centre.y + depth / 2));
    }

    private static Point interpolate(Point a, Point b, double t) {
        return new Point(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t);
    }

    private static void fill(Mat photo, List<Point> points, Scalar wood, double tone) {
        MatOfPoint polygon = new MatOfPoint(points.toArray(Point[]::new));
        try {
            Imgproc.fillConvexPoly(photo, polygon,
                    new Scalar(wood.val[0] * tone, wood.val[1] * tone, wood.val[2] * tone), Imgproc.LINE_AA, 0);
        } finally {
            polygon.release();
        }
    }
}
