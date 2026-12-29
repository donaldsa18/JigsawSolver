package com.jigsaw.solver.cli;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Uses the corrected reference as the expected appearance of the board to find leftover table, loose pieces and
 * wrongly removed pieces in the background-removed board, then snaps the outlines to image edges.
 */
@EnabledIfSystemProperty(named = "runForegroundRefinementExperiment", matches = "true")
class BoardForegroundRefinementExperimentTest {
    private static final int WORK_WIDTH = 2600;
    private static final int PIECE_COUNT = Integer.getInteger("puzzlePieceCount", 1000);
    private static final int ITERATIONS = 2;

    @Test
    void refinesForegroundUsingCorrectedReference() throws IOException {
        OpenCV.loadLocally();
        Path sample = Path.of("target/reference-dewarp-sample");
        Path boardPath = path("refinementBoardImage", sample.resolve("board-region.jpg"));
        Path foregroundPath = path("refinementForegroundImage",
                sample.resolve("board-region-background-removed.png"));
        Path referencePath = path("refinementReferenceImage", sample.resolve("reference-image.jpg"));
        Path output = path("refinementOutputDirectory", Path.of("target/foreground-refinement"));
        Files.createDirectories(output);

        Mat board = Imgcodecs.imread(boardPath.toString());
        Mat foreground = Imgcodecs.imread(foregroundPath.toString(), Imgcodecs.IMREAD_UNCHANGED);
        Mat reference = Imgcodecs.imread(referencePath.toString());
        assertTrue(!board.empty() && !foreground.empty() && !reference.empty(), "Missing experiment inputs.");

        Mat original = new Mat();
        Core.extractChannel(foreground, original, 3);
        Imgproc.threshold(original, original, 199, 255, Imgproc.THRESH_BINARY);

        Size work = new Size(WORK_WIDTH, Math.round((double) board.rows() * WORK_WIDTH / board.cols()));
        Mat boardWork = resize(board, work, Imgproc.INTER_AREA);
        Mat originalWork = resize(original, work, Imgproc.INTER_NEAREST);
        double pieceArea = work.area() / PIECE_COUNT;

        Mat mask = originalWork.clone();
        Mat corrected = null;
        Mat difference = null;
        for (int iteration = 1; iteration <= ITERATIONS; iteration++) {
            Mat rgba = withAlpha(board, resize(mask, board.size(), Imgproc.INTER_NEAREST));
            BoardReferenceCalibration.Result result = BoardReferenceCalibration.correct(board, rgba, reference);
            assertTrue(result.reliable(), result.note());
            corrected = result.correctedReference();
            difference = referenceDifference(boardWork, resize(corrected, work, Imgproc.INTER_AREA));
            mask = classify(boardWork, originalWork, difference, pieceArea);
            System.out.printf(Locale.ROOT, "Iteration %d: removed %.2f%%, restored %.2f%% of the image%n",
                    iteration, percent(minus(originalWork, mask)), percent(minus(mask, originalWork)));
        }

        Mat refined = snapToEdges(board, resize(mask, board.size(), Imgproc.INTER_NEAREST),
                (int) Math.round(Math.sqrt(board.size().area() / PIECE_COUNT) / 8));
        write(output.resolve("board-region-background-removed-refined.png"), withAlpha(board, refined));
        write(output.resolve("corrected-reference.jpg"), corrected);

        Size preview = new Size(1200, Math.round(1200.0 * board.rows() / board.cols()));
        Mat refinedWork = resize(refined, work, Imgproc.INTER_NEAREST);
        write(output.resolve("changes.jpg"), changes(boardWork, originalWork, refinedWork, preview));
        write(output.resolve("before-after.jpg"), sideBySide(List.of(
                resize(onWhite(board, original), preview, Imgproc.INTER_AREA),
                resize(onWhite(board, refined), preview, Imgproc.INTER_AREA))));
        write(output.resolve("zoomed-changes.jpg"), zoomedChanges(board, original, refined, difference));
    }

    /** Blurred Lab distance to the reference, tolerating a few pixels of remaining misalignment. */
    private static Mat referenceDifference(Mat board, Mat reference) {
        Mat boardLab = blurredLab(board);
        Mat referenceLab = blurredLab(reference);
        Mat best = null;
        for (int dy = -3; dy <= 3; dy += 3) {
            for (int dx = -3; dx <= 3; dx += 3) {
                Mat translation = Mat.eye(2, 3, CvType.CV_64F);
                translation.put(0, 2, dx);
                translation.put(1, 2, dy);
                Mat shifted = new Mat();
                Imgproc.warpAffine(referenceLab, shifted, translation, referenceLab.size(),
                        Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
                Mat distance = distance(boardLab, shifted);
                if (best == null) {
                    best = distance;
                } else {
                    Core.min(best, distance, best);
                }
            }
        }
        return best;
    }

    private static Mat classify(Mat board, Mat original, Mat difference, double pieceArea) {
        Mat background = new Mat();
        Core.bitwise_not(original, background);

        // Local table color: the lit wood varies across the photo, so average the known background nearby.
        Mat tableSamples = new Mat();
        Imgproc.erode(background, tableSamples, disk(9));
        Mat boardLab = blurredLab(board);
        Mat table = normalizedBlur(boardLab, tableSamples, board.cols() / 20.0);
        Mat tableDistance = distance(boardLab, table);

        // Positive where a pixel looks more like the table than like the artwork expected there.
        Mat evidence = new Mat();
        Core.subtract(difference, tableDistance, evidence);
        Imgproc.GaussianBlur(evidence, evidence, new Size(), Math.sqrt(pieceArea) / 14);
        Mat smoothDifference = new Mat();
        Imgproc.GaussianBlur(difference, smoothDifference, new Size(), Math.sqrt(pieceArea) / 10);

        Mat tableLike = and(original, above(evidence, 4), above(difference, 12));
        Mat leftoverTable = largeComponents(open(tableLike, 5), 0.08 * pieceArea);
        Mat loosePieces = largeComponents(
                open(and(original, above(smoothDifference, 28)), 9), 0.5 * pieceArea);
        Mat restored = largeComponents(open(and(background,
                below(smoothDifference, 10), below(evidence, -10)), 9), 0.3 * pieceArea);

        Mat mask = minus(minus(original, leftoverTable), loosePieces);
        Core.bitwise_or(mask, restored, mask);
        // Lightly blurred so that narrow table gaps around loose pieces survive.
        Mat tableGaps = and(below(tableDistance, 14), above(difference, 14));
        mask = minus(mask, largeComponents(tableGaps, 0.02 * pieceArea));

        // Floating pieces are at most joined to the puzzle by narrow bridges; assembled islands span several pieces.
        int bridge = (int) Math.round(Math.sqrt(pieceArea) * 0.16) | 1;
        Mat assembled = largeComponents(open(mask, bridge), 4 * pieceArea);
        Imgproc.dilate(assembled, assembled, disk(bridge));
        mask = and(mask, assembled);
        Mat holes = new Mat();
        Core.bitwise_not(mask, holes);
        Core.bitwise_or(mask, minus(holes, largeComponents(holes, 0.25 * pieceArea)), mask);

        // A thin rim of table often survives along the photo border, where reference alignment is weakest.
        int rim = (int) Math.round(Math.sqrt(pieceArea) * 0.25);
        Mat frame = new Mat(mask.size(), CvType.CV_8U, new Scalar(255));
        frame.submat(rim, mask.rows() - rim, rim, mask.cols() - rim).setTo(new Scalar(0));
        return minus(mask, and(frame, below(tableDistance, 22), above(difference, 20)));
    }

    /** Watershed moves the outline onto the strongest nearby image edge. */
    private static Mat snapToEdges(Mat board, Mat mask, int band) {
        Mat foreground = new Mat();
        Imgproc.erode(mask, foreground, disk(2 * band + 1));
        Mat background = new Mat();
        Core.bitwise_not(mask, background);
        Imgproc.erode(background, background, disk(2 * band + 1));
        Mat markers = Mat.zeros(mask.size(), CvType.CV_32S);
        markers.setTo(new Scalar(1), background);
        markers.setTo(new Scalar(2), foreground);
        Mat smoothed = new Mat();
        Imgproc.GaussianBlur(board, smoothed, new Size(), 1.5);
        Imgproc.watershed(smoothed, markers);
        Mat result = new Mat();
        Core.compare(markers, new Scalar(2), result, Core.CMP_EQ);
        // Watershed leaves its ridge lines and the image frame unlabeled.
        Imgproc.dilate(result, result, disk(3));
        Imgproc.medianBlur(result, result, (band / 2) * 2 + 1);
        // The photo frame is itself a strong edge; do not let outlines snap out to it.
        Mat interior = Mat.zeros(mask.size(), CvType.CV_8U);
        int margin = 2 * band;
        interior.submat(margin, mask.rows() - margin, margin, mask.cols() - margin).setTo(new Scalar(255));
        Core.bitwise_or(interior, mask, interior);
        Core.bitwise_and(result, interior, result);
        return result;
    }

    private static Mat changes(Mat board, Mat before, Mat after, Size size) {
        Mat image = board.clone();
        tint(image, minus(before, after), new Scalar(255, 0, 255));
        tint(image, minus(after, before), new Scalar(0, 255, 0));
        return resize(image, new Size(size.width * 2, size.height * 2), Imgproc.INTER_AREA);
    }

    private static void tint(Mat image, Mat mask, Scalar color) {
        Mat solid = new Mat(image.size(), image.type(), color);
        Mat blended = new Mat();
        Core.addWeighted(image, 0.3, solid, 0.7, 0, blended);
        blended.copyTo(image, mask);
    }

    /** Full-resolution crops around the largest changes: before, after and reference difference. */
    private static Mat zoomedChanges(Mat board, Mat before, Mat after, Mat difference) {
        Mat changed = new Mat();
        Core.bitwise_xor(before, after, changed);
        changed = open(changed, 15);
        int side = (int) Math.round(Math.sqrt(board.size().area() / PIECE_COUNT) * 5);
        List<Point> centers = new ArrayList<>();
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        int count = Imgproc.connectedComponentsWithStats(changed, labels, stats, centroids);
        List<Integer> order = new ArrayList<>();
        for (int label = 1; label < count; label++) {
            order.add(label);
        }
        order.sort(Comparator.comparingDouble((Integer label) -> -stats.get(label, Imgproc.CC_STAT_AREA)[0]));
        for (int label : order) {
            Point center = new Point(centroids.get(label, 0)[0], centroids.get(label, 1)[0]);
            if (centers.size() < 8 && centers.stream()
                    .allMatch(other -> Math.hypot(other.x - center.x, other.y - center.y) > side)) {
                centers.add(center);
            }
        }

        Mat heat = new Mat();
        difference.convertTo(heat, CvType.CV_8U, 6);
        Imgproc.applyColorMap(heat, heat, Imgproc.COLORMAP_INFERNO);
        heat = resize(heat, board.size(), Imgproc.INTER_LINEAR);
        Mat beforeImage = onWhite(board, before);
        Mat afterImage = onWhite(board, after);
        List<Mat> rows = new ArrayList<>();
        for (Point center : centers) {
            Rect crop = new Rect(
                    (int) Math.max(0, Math.min(board.cols() - side, center.x - side / 2.0)),
                    (int) Math.max(0, Math.min(board.rows() - side, center.y - side / 2.0)),
                    side, side);
            rows.add(sideBySide(List.of(
                    resize(board.submat(crop), new Size(400, 400), Imgproc.INTER_AREA),
                    resize(beforeImage.submat(crop), new Size(400, 400), Imgproc.INTER_AREA),
                    resize(afterImage.submat(crop), new Size(400, 400), Imgproc.INTER_AREA),
                    resize(heat.submat(crop), new Size(400, 400), Imgproc.INTER_AREA))));
        }
        Mat header = new Mat(40, rows.get(0).cols(), CvType.CV_8UC3, new Scalar(255, 255, 255));
        String[] titles = {"photo", "current cutout", "refined cutout", "difference from reference"};
        for (int index = 0; index < titles.length; index++) {
            Imgproc.putText(header, titles[index], new Point(index * 410 + 8, 28),
                    Imgproc.FONT_HERSHEY_SIMPLEX, 0.8, new Scalar(0, 0, 0), 1, Imgproc.LINE_AA);
        }
        rows.add(0, header);
        Mat sheet = new Mat();
        Core.vconcat(rows, sheet);
        return sheet;
    }

    private static Mat sideBySide(List<Mat> images) {
        List<Mat> padded = new ArrayList<>();
        for (Mat image : images) {
            Mat cell = new Mat();
            Core.copyMakeBorder(image, cell, 0, 10, 0, 10, Core.BORDER_CONSTANT, new Scalar(60, 60, 60));
            padded.add(cell);
        }
        Mat result = new Mat();
        Core.hconcat(padded, result);
        return result;
    }

    private static Mat blurredLab(Mat bgr) {
        Mat floating = new Mat();
        bgr.convertTo(floating, CvType.CV_32FC3, 1.0 / 255);
        Imgproc.cvtColor(floating, floating, Imgproc.COLOR_BGR2Lab);
        Imgproc.GaussianBlur(floating, floating, new Size(), 2);
        return floating;
    }

    private static Mat distance(Mat first, Mat second) {
        Mat delta = new Mat();
        Core.subtract(first, second, delta);
        Core.multiply(delta, delta, delta);
        Mat sum = new Mat();
        Core.transform(delta, sum, Mat.ones(1, 3, CvType.CV_32F));
        Core.sqrt(sum, sum);
        return sum;
    }

    private static Mat normalizedBlur(Mat image, Mat mask, double sigma) {
        Mat weight = new Mat();
        mask.convertTo(weight, CvType.CV_32F, 1.0 / 255);
        Mat weights = new Mat();
        Core.merge(List.of(weight, weight, weight), weights);
        Mat values = new Mat();
        Core.multiply(image, weights, values);
        Imgproc.GaussianBlur(values, values, new Size(), sigma);
        Imgproc.GaussianBlur(weights, weights, new Size(), sigma);
        Core.add(weights, new Scalar(1e-6, 1e-6, 1e-6), weights);
        Core.divide(values, weights, values);
        return values;
    }

    private static Mat largeComponents(Mat mask, double minimumArea) {
        Mat labels = new Mat();
        Mat stats = new Mat();
        int count = Imgproc.connectedComponentsWithStats(mask, labels, stats, new Mat());
        Mat result = Mat.zeros(mask.size(), CvType.CV_8U);
        for (int label = 1; label < count; label++) {
            if (stats.get(label, Imgproc.CC_STAT_AREA)[0] >= minimumArea) {
                Mat component = new Mat();
                Core.compare(labels, new Scalar(label), component, Core.CMP_EQ);
                Core.bitwise_or(result, component, result);
            }
        }
        return result;
    }

    private static Mat above(Mat values, double threshold) {
        Mat result = new Mat();
        Core.compare(values, new Scalar(threshold), result, Core.CMP_GT);
        return result;
    }

    private static Mat below(Mat values, double threshold) {
        Mat result = new Mat();
        Core.compare(values, new Scalar(threshold), result, Core.CMP_LT);
        return result;
    }

    private static Mat and(Mat first, Mat... others) {
        Mat result = first.clone();
        for (Mat other : others) {
            Core.bitwise_and(result, other, result);
        }
        return result;
    }

    private static Mat minus(Mat first, Mat second) {
        Mat result = new Mat();
        Core.bitwise_not(second, result);
        Core.bitwise_and(first, result, result);
        return result;
    }

    private static Mat open(Mat mask, int size) {
        Mat result = new Mat();
        Imgproc.morphologyEx(mask, result, Imgproc.MORPH_OPEN, disk(size));
        return result;
    }

    private static Mat disk(int size) {
        return Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(size, size));
    }

    private static Mat resize(Mat image, Size size, int interpolation) {
        Mat result = new Mat();
        Imgproc.resize(image, result, size, 0, 0, interpolation);
        return result;
    }

    private static Mat withAlpha(Mat bgr, Mat alpha) {
        Mat result = new Mat();
        Imgproc.cvtColor(bgr, result, Imgproc.COLOR_BGR2BGRA);
        Core.insertChannel(alpha, result, 3);
        return result;
    }

    private static Mat onWhite(Mat bgr, Mat mask) {
        Mat result = new Mat(bgr.size(), bgr.type(), new Scalar(255, 255, 255));
        bgr.copyTo(result, mask);
        return result;
    }

    private static double percent(Mat mask) {
        return 100.0 * Core.countNonZero(mask) / mask.total();
    }

    private static void write(Path file, Mat image) {
        assertTrue(Imgcodecs.imwrite(file.toString(), image), "Could not write " + file);
    }

    private static Path path(String property, Path fallback) {
        String value = System.getProperty(property);
        return (value == null ? fallback : Path.of(value)).toAbsolutePath().normalize();
    }
}
