package com.jigsaw.solver.image.internal.synthetic;

import java.util.EnumSet;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.SyntheticPuzzle;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneTableTest {
    @BeforeAll
    static void loadRuntime() {
        OpenCV.loadLocally();
    }

    @Test
    void catalogueIncludesAdditionalDistinctWoodenConstructions() {
        var styles = SceneTable.candidates(42).stream().map(model -> model.style().name()).toList();
        assertTrue(styles.containsAll(List.of("FARMHOUSE", "WRITING_DESK", "SLATTED_COFFEE",
                "PINE_COFFEE", "TRESTLE_DINING", "TRADITIONAL_DINING",
                "PANEL_COFFEE", "SQUARE_COFFEE", "OAK_END_DINING")),
                "the catalogue must offer additional coffee and dining constructions");
        assertFalse(styles.contains("CONSOLE"), "the unwanted narrow console must not be generated");
    }

    @Test
    void additionalConstructionsRenderApronsAndReplayExactly() {
        for (String style : List.of("FARMHOUSE", "WRITING_DESK", "PINE_COFFEE", "TRADITIONAL_DINING",
                "SQUARE_COFFEE")) {
            var model = SceneTable.candidates(42).stream().filter(value -> value.style().name().equals(style))
                    .findFirst().orElseThrow();
            var withoutApron = new SceneTable.Model(model.style(), model.widthCm(), model.depthCm(),
                    model.heightCm(), model.thicknessCm(), model.cornerRadiusCm(), model.legWidthCm(),
                    model.footWidthCm(), model.legInsetCm(), model.splayCm(), model.shelfHeightCm(), 0);
            Rect table = new Rect(320, 320, (int) (model.widthCm() * 2), (int) (model.depthCm() * 2));
            var outline = List.of(new Point(table.x, table.y), new Point(table.x + table.width, table.y),
                    new Point(table.x + table.width, table.y + table.height),
                    new Point(table.x, table.y + table.height));
            var camera = SyntheticScene.camera(table, 800, 600, 2, outline,
                    new Rect(table.x + table.width - 50, table.y + 10, 40, 30), 8, 42, model);
            var legs = SyntheticScene.legs(table, 2, model);
            var light = new SyntheticScene.PointLight(280, 200, 250);
            Mat first = new Mat(600, 800, CvType.CV_8UC3, Scalar.all(220));
            Mat repeat = first.clone();
            Mat plain = first.clone();
            try {
                SceneTable.drawWoodFrame(first, camera, table, legs, 2, model, light);
                SceneTable.drawWoodFrame(repeat, camera, table, legs, 2, model, light);
                SceneTable.drawWoodFrame(plain, camera, table, legs, 2, withoutApron, light);
                assertEquals(0, Core.norm(first, repeat, Core.NORM_INF), style);
                assertTrue(Core.norm(first, plain, Core.NORM_L1) > 10_000,
                        style + " must render its apron, not merely describe it in metadata");
            } finally {
                first.release();
                repeat.release();
                plain.release();
            }
        }
    }

    @Test
    void panelCoffeeAndOakEndFramesRenderTheirDistinctConstructionAndReplay() {
        for (String style : List.of("PANEL_COFFEE", "OAK_END_DINING")) {
            var model = SceneTable.candidates(42).stream()
                    .filter(value -> value.style().name().equals(style)).findFirst().orElseThrow();
            var plainModel = new SceneTable.Model(style.equals("PANEL_COFFEE")
                    ? SceneTable.Style.COFFEE
                    : SceneTable.Style.DINING, model.widthCm(), model.depthCm(),
                    model.heightCm(), model.thicknessCm(), model.cornerRadiusCm(), model.legWidthCm(),
                    model.footWidthCm(), model.legInsetCm(), model.splayCm(), model.shelfHeightCm(),
                    model.apronHeightCm());
            Rect table = new Rect(320, 320, (int) (model.widthCm() * 2), (int) (model.depthCm() * 2));
            var camera = camera(table, model);
            var legs = SyntheticScene.legs(table, 2, model);
            var light = new SyntheticScene.PointLight(280, 200, 250);
            Mat first = new Mat(600, 800, CvType.CV_8UC3, Scalar.all(220));
            Mat repeat = first.clone();
            Mat plain = first.clone();
            try {
                SceneTable.drawWoodFrame(first, camera, table, legs, 2, model, light);
                SceneTable.drawWoodFrame(repeat, camera, table, legs, 2, model, light);
                SceneTable.drawWoodFrame(plain, camera, table, legs, 2, plainModel, light);
                assertEquals(0, Core.norm(first, repeat, Core.NORM_INF), style);
                assertTrue(Core.norm(first, plain, Core.NORM_L1) > 10_000,
                        style + " must render panels or end-frame beams, not just four ordinary legs");
            } finally {
                first.release();
                repeat.release();
                plain.release();
            }
        }
    }

    @Test
    void slattedCoffeeShelfHasVisibleOpenings() {
        var model = SceneTable.candidates(42).stream()
                .filter(value -> value.style().name().equals("SLATTED_COFFEE")).findFirst().orElseThrow();
        var solidShelf = new SceneTable.Model(SceneTable.Style.COFFEE, model.widthCm(), model.depthCm(),
                model.heightCm(), model.thicknessCm(), model.cornerRadiusCm(), model.legWidthCm(),
                model.footWidthCm(), model.legInsetCm(), model.splayCm(), model.shelfHeightCm(), model.apronHeightCm());
        Rect table = new Rect(320, 320, 280, 120);
        var camera = camera(table, model);
        var legs = SyntheticScene.legs(table, 2, model);
        var light = new SyntheticScene.PointLight(280, 200, 250);
        Mat slatted = new Mat(600, 800, CvType.CV_8UC3, Scalar.all(220));
        Mat solid = slatted.clone();
        try {
            SceneTable.drawWoodFrame(slatted, camera, table, legs, 2, model, light);
            SceneTable.drawWoodFrame(solid, camera, table, legs, 2, solidShelf, light);
            assertTrue(Core.norm(slatted, solid, Core.NORM_L1) > 10_000,
                    "the shelf must render gaps between slats, not a solid panel");
        } finally {
            slatted.release();
            solid.release();
        }
    }

    @Test
    void trestleSupportsSpreadAcrossDepthAndRenderCentralStretcher() {
        for (var model : SceneTable.candidates(42).stream()
                .filter(value -> value.style().name().equals("TRESTLE_DINING")).toList()) {
            Rect table = new Rect(320, 320, (int) (model.widthCm() * 2), (int) (model.depthCm() * 2));
            var legs = SyntheticScene.legs(table, 2, model);
            double centreY = table.y + table.height / 2.0;
            for (Point leg : legs) {
                Point foot = SceneTable.foot(leg, table, 2, model);
                assertEquals(leg.x, foot.x, 1e-8, "trestles must not splay along the table length");
                assertEquals(model.legWidthCm(), Math.abs(leg.y - centreY), 1e-8);
                assertEquals(table.height / 2.0 - model.legInsetCm() * 2,
                        Math.abs(foot.y - centreY), 1e-8);
            }
            var camera = camera(table, model);
            Mat frame = new Mat(600, 800, CvType.CV_8UC3, Scalar.all(220));
            Mat stretcherPlane = camera.transform(-(model.heightCm() - 31) * 2);
            try {
                SceneTable.drawWoodFrame(frame, camera, table, legs, 2, model,
                        new SyntheticScene.PointLight(280, 200, 250));
                Point centre = SyntheticScene.projectPoints(
                        List.of(new Point(table.x + table.width / 2.0, centreY)), stretcherPlane)[0];
                assertInFrame(centre);
                double[] colour = frame.get((int) Math.round(centre.y), (int) Math.round(centre.x));
                assertTrue(java.util.Arrays.stream(colour).allMatch(channel -> channel < 180),
                        "the trestle must render its dark central stretcher");
                for (double x : new double[]{table.x + model.legInsetCm() * 2,
                        table.x + table.width - model.legInsetCm() * 2}) {
                    Point tie = SyntheticScene.projectPoints(
                            List.of(new Point(x, centreY + 12)), stretcherPlane)[0];
                    assertInFrame(tie);
                    double[] tieColour = frame.get((int) Math.round(tie.y), (int) Math.round(tie.x));
                    assertTrue(java.util.Arrays.stream(tieColour).allMatch(channel -> channel < 180),
                            "cross-ties must connect the stretcher to both A-shaped supports");
                }
            } finally {
                frame.release();
                stretcherPlane.release();
            }
        }
        assertTrue(SceneTable.candidates(42).stream()
                .anyMatch(value -> value.style().name().equals("TRESTLE_DINING")));
    }

    @Test
    void artworkBoundsCoverTheSmallestSupportedTable() {
        var options = new SyntheticPuzzle.Options(3, 3, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 6);
        int photoWidth = SceneDimensions.photoWidth(options.sceneMegapixels());
        double ppc = 64 / SceneDimensions.piecePitch(options.rows() * options.columns());
        int minimumWidth = SceneTable.candidates(options.seed()).stream()
                .mapToInt(model -> (int) Math.floor(model.widthCm() * ppc)).min().orElseThrow();
        assertTrue((long) SyntheticPuzzle.sceneArtworkScale(options) * minimumWidth >= photoWidth,
                "artwork selection must cover coffee tables, not only the old 120 cm desktop");
        var rounded = new SyntheticPuzzle.Options(12, 12, 42, null, 50, true,
                SyntheticPuzzle.CutStyle.CLASSIC, 2.7648);
        assertEquals(2, SyntheticPuzzle.sceneArtworkScale(rounded),
                "the 1920-pixel photo exceeds the 1919-pixel rounded coffee tabletop");
    }

    @Test
    void seededPreferenceCoversEveryConstructionAndRetainsLargerFallbacks() {
        var selected = EnumSet.noneOf(SceneTable.Style.class);
        for (long seed = -64; seed < 64; seed++) {
            var candidates = SceneTable.candidates(seed);
            assertEquals(candidates, SceneTable.candidates(seed));
            selected.add(candidates.get(0).style());
            assertTrue(candidates.stream().noneMatch(model -> model.style().name().equals("DESK")),
                    "the original desk must not be generated");
            assertTrue(candidates.stream().anyMatch(model -> model.style() == SceneTable.Style.DINING
                    && model.widthCm() == 200 && model.depthCm() == 80), "retain a large wooden table fallback");
            for (var style : SceneTable.Style.values()) {
                var sizes = candidates.stream().filter(model -> model.style() == style).toList();
                for (int i = 1; i < sizes.size(); i++) {
                    assertTrue(sizes.get(i).widthCm() * sizes.get(i).depthCm() > sizes.get(i - 1).widthCm()
                            * sizes.get(i - 1).depthCm());
                }
            }
        }
        assertEquals(EnumSet.allOf(SceneTable.Style.class), selected);
    }

    @Test
    void projectedFeetUseTheSelectedFloorHeightAndOutwardSplay() {
        for (var model : SceneTable.candidates(42)) {
            Rect table = new Rect(320, 320, (int) (model.widthCm() * 2), (int) (model.depthCm() * 2));
            var camera = camera(table, model);
            Mat floor = camera.transform(-model.heightCm() * 2);
            try {
                for (Point leg : SyntheticScene.legs(table, 2, model)) {
                    Point foot = SceneTable.foot(leg, table, 2, model);
                    var shape = SyntheticScene.legShape(camera, table, leg, 2, model);
                    Point expected = SyntheticScene.projectPoints(List.of(foot), floor)[0];
                    assertEquals(expected.x, shape.foot().x, 1e-8);
                    assertEquals(expected.y, shape.foot().y, 1e-8);
                    assertTrue(shape.halfWidth() > 0 && shape.capHeight() > 0);
                    assertTrue(Math.abs(foot.x - table.x - table.width / 2.0) >= Math
                            .abs(leg.x - table.x - table.width / 2.0));
                    assertTrue(Math.abs(foot.y - table.y - table.height / 2.0) >= Math
                            .abs(leg.y - table.y - table.height / 2.0));
                }
            } finally {
                floor.release();
            }
        }
    }

    @Test
    void tableFramingIncludesConstructionFeetAndRaisedReference() {
        for (var model : SceneTable.candidates(42)) {
            Rect table = new Rect(320, 320, (int) (model.widthCm() * 2), (int) (model.depthCm() * 2));
            var outline = List.of(new Point(table.x, table.y), new Point(table.x + table.width, table.y),
                    new Point(table.x + table.width, table.y + table.height),
                    new Point(table.x, table.y + table.height));
            Rect box = new Rect(table.x + table.width - 90, table.y + 10, 80, 50);
            var camera = SyntheticScene.camera(table, 800, 600, 2, outline, box, 12, 42, model);
            Mat top = camera.transform(0);
            Mat raised = camera.transform(12);
            try {
                for (Point point : SyntheticScene.projectPoints(outline, top)) {
                    assertInFrame(point);
                }
                for (Point leg : SyntheticScene.legs(table, 2, model)) {
                    assertInFrame(SyntheticScene.legShape(camera, table, leg, 2, model).foot());
                }
                for (Point point : SyntheticScene.projectPoints(List.of(new Point(box.x, box.y),
                        new Point(box.x + box.width, box.y), new Point(box.x + box.width, box.y + box.height),
                        new Point(box.x, box.y + box.height)), raised)) {
                    assertInFrame(point);
                }
            } finally {
                top.release();
                raised.release();
            }
        }
    }

    private static void assertInFrame(Point point) {
        assertTrue(point.x >= 0 && point.x < 800 && point.y >= 0 && point.y < 600, "outside frame: " + point);
    }

    @Test
    void coffeeShelfIsVisibleAndWoodFrameReplaysExactly() {
        var model = SceneTable.candidates(42).stream()
                .filter(candidate -> candidate.style() == SceneTable.Style.COFFEE).findFirst().orElseThrow();
        var withoutShelf = new SceneTable.Model(model.style(), model.widthCm(), model.depthCm(), model.heightCm(),
                model.thicknessCm(), model.cornerRadiusCm(), model.legWidthCm(), model.footWidthCm(),
                model.legInsetCm(), model.splayCm(), 0, model.apronHeightCm());
        Rect table = new Rect(320, 320, 180, 110);
        var camera = camera(table, model);
        var legs = SyntheticScene.legs(table, 2, model);
        var light = new SyntheticScene.PointLight(280, 200, 250);
        Mat first = new Mat(600, 800, CvType.CV_8UC3, Scalar.all(220));
        Mat repeat = first.clone();
        Mat plain = first.clone();
        try {
            SceneTable.drawWoodFrame(first, camera, table, legs, 2, model, light);
            SceneTable.drawWoodFrame(repeat, camera, table, legs, 2, model, light);
            SceneTable.drawWoodFrame(plain, camera, table, legs, 2, withoutShelf, light);
            assertEquals(0, Core.norm(first, repeat, Core.NORM_INF));
            assertTrue(Core.norm(first, plain, Core.NORM_L1) > 10_000,
                    "a low shelf must be projected into the image, not merely recorded in metadata");
        } finally {
            first.release();
            repeat.release();
            plain.release();
        }
    }

    private static SyntheticScene.Camera camera(Rect table, SceneTable.Model model) {
        return SyntheticScene.camera(table, 800, 600, 2,
                List.of(new Point(table.x, table.y), new Point(table.x + table.width, table.y),
                        new Point(table.x + table.width, table.y + table.height),
                        new Point(table.x, table.y + table.height)),
                new Rect(table.x + table.width - 50, table.y + 10, 40, 30), 8, 42, model);
    }
}
