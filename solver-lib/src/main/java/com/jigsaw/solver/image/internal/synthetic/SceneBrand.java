package com.jigsaw.solver.image.internal.synthetic;

import java.util.Map;

import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;

/**
 * Colour scheme, layout and approximate 1000-piece box size (cm) imitating a brand's packaging. Names are set in
 * stock fonts; no logos or artwork are copied. Colours are BGR.
 */
record SceneBrand(Manufacturer manufacturer, Layout layout, Badge badge, Scalar base, Scalar accent, Scalar ink,
        int font, SceneDimensions.Box box) {
    enum Layout {
        TOP_BAND(0.03, 0.2, 0.03, 0.04), BOTTOM_BAND(0.03, 0.04, 0.03, 0.2), LEFT_BAND(0.2, 0.05, 0.03,
                0.05), FRAME(0.06, 0.13, 0.06, 0.13), SPLIT(0.04, 0.14, 0.04, 0.12), POSTER(0.05, 0.05, 0.05, 0.12);

        final double left;
        final double top;
        final double right;
        final double bottom;

        Layout(double left, double top, double right, double bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }
    }

    enum Badge {
        CIRCLE, BLOCK, PLAIN
    }

    private static final int SANS = Imgproc.FONT_HERSHEY_DUPLEX;
    private static final int BOLD = Imgproc.FONT_HERSHEY_TRIPLEX;
    private static final int SERIF = Imgproc.FONT_HERSHEY_COMPLEX;
    private static final int SCRIPT = Imgproc.FONT_HERSHEY_SCRIPT_COMPLEX;
    private static final int ITALIC = Imgproc.FONT_HERSHEY_COMPLEX | Imgproc.FONT_ITALIC;

    private static final Map<Manufacturer, SceneBrand> BRANDS = Map.ofEntries(
            brand(Manufacturer.RAVENSBURGER, Layout.BOTTOM_BAND, Badge.CIRCLE, rgb(10, 80, 150),
                    rgb(245, 245, 245), rgb(255, 255, 255), BOLD, 37, 27, 5.5),
            brand(Manufacturer.CLEMENTONI, Layout.TOP_BAND, Badge.BLOCK, rgb(245, 245, 242), rgb(0, 60, 140),
                    rgb(0, 45, 110), SANS, 37, 28, 5),
            brand(Manufacturer.EDUCA, Layout.BOTTOM_BAND, Badge.BLOCK, rgb(200, 30, 40), rgb(255, 255, 255),
                    rgb(255, 255, 255), BOLD, 37, 27, 5.5),
            brand(Manufacturer.TREFL, Layout.FRAME, Badge.CIRCLE, rgb(215, 25, 30), rgb(255, 215, 0),
                    rgb(255, 255, 255), BOLD, 40, 27, 6),
            brand(Manufacturer.SCHMIDT, Layout.TOP_BAND, Badge.BLOCK, rgb(190, 35, 30), rgb(255, 205, 20),
                    rgb(255, 255, 255), SANS, 37, 27, 5.7),
            brand(Manufacturer.HEYE, Layout.LEFT_BAND, Badge.PLAIN, rgb(20, 20, 20), rgb(230, 60, 40),
                    rgb(250, 250, 250), SANS, 37, 27, 5),
            brand(Manufacturer.EUROGRAPHICS, Layout.FRAME, Badge.PLAIN, rgb(12, 12, 12), rgb(205, 170, 90),
                    rgb(240, 240, 240), SERIF, 35.5, 25.5, 6),
            brand(Manufacturer.CASTORLAND, Layout.SPLIT, Badge.CIRCLE, rgb(20, 55, 120), rgb(245, 140, 20),
                    rgb(255, 255, 255), BOLD, 35, 25, 5),
            brand(Manufacturer.JUMBO, Layout.TOP_BAND, Badge.CIRCLE, rgb(255, 205, 0), rgb(215, 35, 35),
                    rgb(30, 30, 30), BOLD, 37, 27, 5.5),
            brand(Manufacturer.BUFFALO_GAMES, Layout.TOP_BAND, Badge.BLOCK, rgb(35, 45, 65), rgb(240, 125, 30),
                    rgb(255, 255, 255), BOLD, 35.5, 26.5, 5),
            brand(Manufacturer.CEACO, Layout.LEFT_BAND, Badge.CIRCLE, rgb(0, 130, 195), rgb(255, 255, 255),
                    rgb(255, 255, 255), SANS, 30, 24, 5),
            brand(Manufacturer.MASTERPIECES, Layout.SPLIT, Badge.BLOCK, rgb(75, 45, 30), rgb(225, 180, 60),
                    rgb(245, 235, 210), SERIF, 35, 25, 5),
            brand(Manufacturer.GALISON, Layout.FRAME, Badge.PLAIN, rgb(242, 222, 215), rgb(40, 60, 120),
                    rgb(40, 40, 60), SERIF, 28, 28, 5),
            brand(Manufacturer.POMEGRANATE, Layout.BOTTOM_BAND, Badge.PLAIN, rgb(250, 246, 236),
                    rgb(150, 30, 45), rgb(60, 30, 30), ITALIC, 35, 26, 5),
            brand(Manufacturer.EEBOO, Layout.FRAME, Badge.CIRCLE, rgb(115, 190, 175), rgb(250, 235, 120),
                    rgb(40, 50, 50), SCRIPT, 28, 28, 6),
            brand(Manufacturer.COBBLE_HILL, Layout.BOTTOM_BAND, Badge.BLOCK, rgb(45, 85, 55),
                    rgb(235, 225, 190), rgb(245, 240, 220), SERIF, 35, 27, 6),
            brand(Manufacturer.SPRINGBOK, Layout.SPLIT, Badge.CIRCLE, rgb(125, 25, 45), rgb(240, 200, 80),
                    rgb(255, 250, 240), SCRIPT, 32, 27, 6),
            brand(Manufacturer.WHITE_MOUNTAIN, Layout.TOP_BAND, Badge.PLAIN, rgb(55, 85, 125),
                    rgb(255, 255, 255), rgb(255, 255, 255), SERIF, 31, 24, 6),
            brand(Manufacturer.NEW_YORK_PUZZLE_COMPANY, Layout.SPLIT, Badge.PLAIN, rgb(236, 234, 228),
                    rgb(25, 25, 25), rgb(25, 25, 25), ITALIC, 33, 25, 6));

    static SceneBrand of(Manufacturer manufacturer) {
        SceneBrand brand = BRANDS.get(manufacturer);
        if (brand == null) {
            throw new IllegalArgumentException("Resolve the manufacturer before drawing its packaging.");
        }
        return brand;
    }

    /** This brand's box for a piece count, scaled from its 1000-piece size relative to the standard box. */
    SceneDimensions.Box box(int pieces) {
        SceneDimensions.Box standard = SceneDimensions.box(pieces);
        SceneDimensions.Box reference = SceneDimensions.box(1000);
        return new SceneDimensions.Box(standard.length() * box.length() / reference.length(),
                standard.width() * box.width() / reference.width(),
                standard.height() * box.height() / reference.height());
    }

    /** The part of the lid or poster that is free of print, where the picture goes. */
    Rect pictureArea(Rect paper, int minimumMargin, boolean poster) {
        Layout margins = poster ? Layout.POSTER : layout;
        int left = margin(paper.width, margins.left, minimumMargin);
        int right = margin(paper.width, margins.right, minimumMargin);
        int top = margin(paper.height, margins.top, minimumMargin);
        int bottom = margin(paper.height, margins.bottom, minimumMargin);
        return new Rect(paper.x + left, paper.y + top, paper.width - left - right, paper.height - top - bottom);
    }

    /** The largest picture of a columns by rows puzzle that fits the paper, always smaller than the puzzle. */
    Rect imageBounds(Rect paper, int columns, int rows, int minimumMargin, boolean poster) {
        Rect area = pictureArea(paper, minimumMargin, poster);
        double scale = Math.min(0.65, Math.min((double) area.width / columns, (double) area.height / rows));
        return centred(area, Math.max(1, (int) Math.round(columns * scale)),
                Math.max(1, (int) Math.round(rows * scale)));
    }

    /** The smallest paper whose picture area holds an image of the given size. */
    Rect paperAround(int imageWidth, int imageHeight, int minimumMargin, boolean poster) {
        Rect paper = new Rect(0, 0, imageWidth + 2 * minimumMargin, imageHeight + 2 * minimumMargin);
        while (pictureArea(paper, minimumMargin, poster).width < imageWidth) {
            paper.width++;
        }
        while (pictureArea(paper, minimumMargin, poster).height < imageHeight) {
            paper.height++;
        }
        return paper;
    }

    static Rect centred(Rect area, int width, int height) {
        return new Rect(area.x + (area.width - width) / 2, area.y + (area.height - height) / 2, width, height);
    }

    private static int margin(int size, double fraction, int minimum) {
        return Math.max(minimum, (int) Math.round(size * fraction));
    }

    private static Map.Entry<Manufacturer, SceneBrand> brand(Manufacturer manufacturer, Layout layout, Badge badge,
            Scalar base, Scalar accent, Scalar ink, int font, double length, double width, double depth) {
        return Map.entry(manufacturer, new SceneBrand(manufacturer, layout, badge, base, accent, ink, font,
                new SceneDimensions.Box(length, width, depth)));
    }

    private static Scalar rgb(int red, int green, int blue) {
        return new Scalar(blue, green, red);
    }
}
