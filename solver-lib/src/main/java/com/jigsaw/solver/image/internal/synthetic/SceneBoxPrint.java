package com.jigsaw.solver.image.internal.synthetic;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/** Brand packaging around a reference picture. Print stays in the margins, never over the picture. */
final class SceneBoxPrint {
    private static final Scalar KEYLINE = new Scalar(25, 30, 30);

    private SceneBoxPrint() {
    }

    static void lid(Mat lid, Mat artwork, Rect image, int pieces, SceneBrand brand) {
        lid.setTo(brand.base()).release();
        int width = lid.cols();
        int height = lid.rows();
        Rect top = new Rect(0, 0, width, Math.max(1, image.y - 3));
        int below = Math.min(image.y + image.height + 3, height - 1);
        Rect bottom = new Rect(0, below, width, Math.max(1, height - below));
        switch (brand.layout()) {
            case TOP_BAND -> banner(lid, top, pieces, brand);
            case BOTTOM_BAND -> banner(lid, bottom, pieces, brand);
            case LEFT_BAND -> spine(lid, new Rect(0, 0, Math.max(1, image.x - 3), height), pieces, brand);
            case FRAME -> frame(lid, image, top, bottom, pieces, brand);
            default -> split(lid, top, bottom, pieces, brand);
        }
        picture(lid, artwork, image, Math.max(2, (int) Math.ceil(width * 0.004)), KEYLINE);
    }

    /** Prints the picture and a brand footer; the caller supplies the paper. */
    static void poster(Mat paper, Mat artwork, Rect image, int pieces, SceneBrand brand) {
        picture(paper, artwork, image, 1, new Scalar(105, 110, 112));
        int below = image.y + image.height + 2;
        if (paper.rows() - below < 4) {
            return;
        }
        Rect strip = inset(new Rect(image.x, below, image.width, paper.rows() - below), 0, 0.15);
        Imgproc.rectangle(paper, strip, brand.base(), Imgproc.FILLED);
        int split = strip.width * 3 / 5;
        text(paper, brand.manufacturer().displayName(),
                inset(new Rect(strip.x, strip.y, split, strip.height), 0.03, 0.15), brand.ink(), brand.font(), false);
        text(paper, pieces + " PIECES - POSTER",
                inset(new Rect(strip.x + split, strip.y, strip.width - split, strip.height), 0.05, 0.25),
                brand.ink(), Imgproc.FONT_HERSHEY_SIMPLEX, true);
    }

    static void side(Mat photo, Point[] corners, Size size, Mat artwork, int pieces, double shade,
            SceneBrand brand) {
        int w = Math.max(40, (int) size.width);
        int h = Math.max(16, (int) size.height);
        Mat face = new Mat(h, w, photo.type(), brand.base());
        Mat mask = new Mat(h, w, CvType.CV_8UC1, Scalar.all(255));
        Mat warped = new Mat();
        Mat warpedMask = new Mat();
        MatOfPoint2f source = new MatOfPoint2f(new Point(0, 0), new Point(w - 1, 0),
                new Point(w - 1, h - 1), new Point(0, h - 1));
        Point[] ordered = corners[0].x <= corners[1].x
                ? corners
                : new Point[]{corners[1], corners[0], corners[3], corners[2]};
        MatOfPoint2f destination = new MatOfPoint2f(ordered);
        Mat transform = Imgproc.getPerspectiveTransform(source, destination);
        try {
            int margin = h / 10;
            int thumbnail = Math.max(1, Math.min(w / 4,
                    (int) Math.round((h - 2.0 * margin) * artwork.cols() / artwork.rows())));
            picture(face, artwork, new Rect(margin + 1, margin, thumbnail, h - 2 * margin), 1, brand.accent());
            int left = thumbnail + 2 * margin + 2;
            int name = (w - left) * 2 / 3;
            text(face, brand.manufacturer().displayName(), inset(new Rect(left, 0, name, h), 0.04, 0.2),
                    brand.ink(), brand.font(), true);
            text(face, pieces + " PIECES", inset(new Rect(left + name, 0, w - left - name, h), 0.05, 0.3),
                    brand.ink(), Imgproc.FONT_HERSHEY_SIMPLEX, true);
            face.convertTo(face, -1, shade);
            Imgproc.warpPerspective(face, warped, transform, photo.size(), Imgproc.INTER_LINEAR);
            Imgproc.warpPerspective(mask, warpedMask, transform, photo.size(), Imgproc.INTER_NEAREST);
            warped.copyTo(photo, warpedMask);
        } finally {
            face.release();
            mask.release();
            warped.release();
            warpedMask.release();
            source.release();
            destination.release();
            transform.release();
        }
    }

    private static void picture(Mat paper, Mat artwork, Rect image, int border, Scalar keyline) {
        Imgproc.rectangle(paper, new Point(image.x - border, image.y - border),
                new Point(image.x + image.width + border - 1, image.y + image.height + border - 1),
                keyline, Imgproc.FILLED);
        Mat resized = new Mat();
        Mat area = paper.submat(image);
        try {
            Imgproc.resize(artwork, resized, image.size(), 0, 0, Imgproc.INTER_AREA);
            resized.copyTo(area);
        } finally {
            resized.release();
            area.release();
        }
    }

    /** A horizontal title band: brand name on the left, piece count on the right, accent stripe inside. */
    private static void banner(Mat lid, Rect band, int pieces, SceneBrand brand) {
        double stripe = Math.max(2, band.height * 0.08);
        double y = band.y == 0 ? band.height - stripe : band.y;
        Imgproc.rectangle(lid, new Point(0, y), new Point(lid.cols(), y + stripe), brand.accent(), Imgproc.FILLED);
        int split = band.width * 2 / 3;
        text(lid, brand.manufacturer().displayName(),
                inset(new Rect(band.x, band.y, split, band.height), 0.05, 0.22), brand.ink(), brand.font(), false);
        count(lid, inset(new Rect(band.x + split, band.y, band.width - split, band.height), 0.08, 0.12), pieces,
                brand);
    }

    /** A vertical spine on the left with the name reading upwards and the piece count below it. */
    private static void spine(Mat lid, Rect band, int pieces, SceneBrand brand) {
        int stripe = Math.max(2, (int) (band.width * 0.07));
        Imgproc.rectangle(lid, new Rect(band.width - stripe, 0, stripe, band.height), brand.accent(),
                Imgproc.FILLED);
        int width = Math.max(1, band.width - stripe);
        int countHeight = Math.min(band.height / 3, band.width);
        int length = Math.max(1, band.height - countHeight);
        Mat name = new Mat(width, length, lid.type(), brand.base());
        Mat rotated = new Mat();
        Mat area = lid.submat(new Rect(0, 0, width, length));
        try {
            text(name, brand.manufacturer().displayName(), inset(new Rect(0, 0, length, width), 0.05, 0.22),
                    brand.ink(), brand.font(), true);
            Core.rotate(name, rotated, Core.ROTATE_90_COUNTERCLOCKWISE);
            rotated.copyTo(area);
        } finally {
            name.release();
            rotated.release();
            area.release();
        }
        count(lid, inset(new Rect(0, length, width, countHeight), 0.08, 0.08), pieces, brand);
    }

    private static void frame(Mat lid, Rect image, Rect top, Rect bottom, int pieces, SceneBrand brand) {
        Imgproc.rectangle(lid, new Point(image.x / 3.0, lid.rows() * 0.02),
                new Point(lid.cols() - 1 - image.x / 3.0, lid.rows() * 0.98), brand.accent(),
                Math.max(1, lid.cols() / 300));
        text(lid, brand.manufacturer().displayName(), inset(top, 0.15, 0.2), brand.ink(), brand.font(), true);
        // Keep the count clear of the bottom frame line.
        Rect footer = new Rect(bottom.x, bottom.y, bottom.width, Math.max(1, bottom.height - lid.rows() / 20));
        count(lid, inset(footer, 0.3, 0.06), pieces, brand);
    }

    /** Name above the picture and piece count below it, separated by an accent rule. */
    private static void split(Mat lid, Rect top, Rect bottom, int pieces, SceneBrand brand) {
        int rule = Math.max(2, lid.rows() / 100);
        Imgproc.rectangle(lid, new Rect(0, Math.max(0, top.height - rule), lid.cols(), rule), brand.accent(),
                Imgproc.FILLED);
        text(lid, brand.manufacturer().displayName(), inset(top, 0.05, 0.2), brand.ink(), brand.font(), false);
        int half = bottom.width / 2;
        count(lid, inset(new Rect(half, bottom.y, bottom.width - half, bottom.height), 0.15, 0.08), pieces, brand);
    }

    private static void count(Mat lid, Rect area, int pieces, SceneBrand brand) {
        Rect content = area;
        Scalar ink = brand.ink();
        if (brand.badge() == SceneBrand.Badge.CIRCLE) {
            int radius = Math.max(1, Math.min(area.width, area.height) / 2);
            Point centre = new Point(area.x + area.width / 2.0, area.y + area.height / 2.0);
            Imgproc.circle(lid, centre, radius, brand.accent(), Imgproc.FILLED, Imgproc.LINE_AA);
            content = new Rect((int) centre.x - radius * 3 / 4, (int) centre.y - radius * 3 / 5,
                    Math.max(1, radius * 3 / 2), Math.max(1, radius * 6 / 5));
            ink = brand.base();
        } else if (brand.badge() == SceneBrand.Badge.BLOCK) {
            MatOfPoint block = new MatOfPoint(new Point(area.x, area.y), new Point(area.x + area.width, area.y),
                    new Point(area.x + area.width, area.y + area.height), new Point(area.x, area.y + area.height));
            try {
                Imgproc.fillConvexPoly(lid, block, brand.accent(), Imgproc.LINE_AA);
            } finally {
                block.release();
            }
            content = inset(area, 0.05, 0.05);
            ink = brand.base();
        }
        int number = Math.max(1, content.height * 2 / 3);
        text(lid, Integer.toString(pieces), new Rect(content.x, content.y, content.width, number), ink,
                Imgproc.FONT_HERSHEY_TRIPLEX, true);
        text(lid, "PIECES", new Rect(content.x, content.y + number, content.width, content.height - number), ink,
                Imgproc.FONT_HERSHEY_SIMPLEX, true);
    }

    private static Rect inset(Rect area, double horizontal, double vertical) {
        int x = (int) (area.width * horizontal);
        int y = (int) (area.height * vertical);
        return new Rect(area.x + x, area.y + y, Math.max(1, area.width - 2 * x), Math.max(1, area.height - 2 * y));
    }

    /** Fits one line of text inside the area; drawing on a submatrix clips any descenders. */
    private static void text(Mat image, String value, Rect area, Scalar ink, int font, boolean centred) {
        int x = Math.max(0, area.x);
        int y = Math.max(0, area.y);
        Rect bounds = new Rect(x, y, Math.min(area.width, image.cols() - x), Math.min(area.height, image.rows() - y));
        if (bounds.width < 2 || bounds.height < 2) {
            return;
        }
        int[] baseline = new int[1];
        Size unit = Imgproc.getTextSize(value, font, 1, 1, baseline);
        double scale = Math.min(bounds.height / (unit.height + baseline[0]), bounds.width / unit.width);
        int thickness = Math.max(1, (int) Math.round(scale * 1.4));
        Size size = Imgproc.getTextSize(value, font, scale, thickness, baseline);
        Mat target = image.submat(bounds);
        try {
            double left = centred ? Math.max(0, (bounds.width - size.width) / 2) : 0;
            Imgproc.putText(target, value, new Point(left, (bounds.height + size.height) / 2), font, scale, ink,
                    thickness, Imgproc.LINE_AA);
        } finally {
            target.release();
        }
    }
}
