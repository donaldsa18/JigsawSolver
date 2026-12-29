package com.jigsaw.solver.cli;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Uses the corrected reference as the expected appearance of the board to find leftover table, loose pieces and
 * wrongly removed pieces in the background-removed board, then snaps the outlines to image edges.
 */
final class BoardForegroundRefiner {
    private static final int WORK_WIDTH = 2600;
    private static final int ASSUMED_PIECE_COUNT = 1000;
    private static final int ITERATIONS = 2;
    private static final int GAP_GROWTH_STEPS = 4;

    private BoardForegroundRefiner() {
    }

    /**
     * Refines the alpha channel of the background-removed board. The result holds the corrected reference, or the
     * reason it was unreliable, in which case the mask is null.
     */
    static Result refine(Mat board, Mat foregroundRgba, Mat reference) {
        Mat original = new Mat();
        Core.extractChannel(foregroundRgba, original, 3);
        Imgproc.threshold(original, original, 199, 255, Imgproc.THRESH_BINARY);

        Mat mask = original;
        BoardReferenceCalibration.Result calibration = null;
        for (int iteration = 0; iteration < ITERATIONS; iteration++) {
            Mat rgba = new Mat();
            Imgproc.cvtColor(board, rgba, Imgproc.COLOR_BGR2BGRA);
            Core.insertChannel(resize(mask, board.size(), Imgproc.INTER_NEAREST), rgba, 3);
            BoardReferenceCalibration.Result next = BoardReferenceCalibration.correct(board, rgba, reference);
            if (!next.reliable()) {
                if (calibration == null) {
                    return new Result(null, null, next.note());
                }
                break;
            }
            if (calibration != null) {
                calibration.correctedReference().release();
            }
            calibration = next;
            mask = classify(board, original, calibration.correctedReference(), ASSUMED_PIECE_COUNT);
        }
        return new Result(snapToEdges(board, mask, ASSUMED_PIECE_COUNT),
                calibration.correctedReference(), calibration.note());
    }

    /** Returns the cleaned mask at the working resolution. */
    static Mat classify(Mat fullBoard, Mat fullOriginal, Mat correctedReference, int pieceCount) {
        double workScale = Math.min(1, (double) WORK_WIDTH / fullBoard.cols());
        Size work = new Size(
                Math.round(fullBoard.cols() * workScale), Math.round(fullBoard.rows() * workScale));
        Mat board = resize(fullBoard, work, Imgproc.INTER_AREA);
        Mat original = resize(fullOriginal, work, Imgproc.INTER_NEAREST);
        double pieceArea = work.area() / pieceCount;
        Mat difference = referenceDifference(board, resize(correctedReference, work, Imgproc.INTER_AREA));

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
        // A near-exact table color needs less disagreement with the reference; such slivers bridge loose pieces.
        Core.bitwise_or(tableGaps, and(below(tableDistance, 6), above(difference, 8)), tableGaps);
        mask = minus(mask, largeComponents(tableGaps, 0.02 * pieceArea));
        // Floating pieces are at most joined to the puzzle by narrow bridges; assembled islands span several pieces.
        double pieceSize = Math.sqrt(pieceArea);
        mask = attached(mask, (int) Math.round(pieceSize * 0.16) | 1, pieceArea);
        // A wider cut frees more floating pieces, but what it detaches below piece size is usually real puzzle.
        Mat detached = minus(mask, attached(mask, (int) Math.round(pieceSize * 0.34) | 1, pieceArea));
        mask = minus(mask, largeComponents(detached, 0.6 * pieceArea));
        Mat holes = new Mat();
        Core.bitwise_not(mask, holes);
        Core.bitwise_or(mask, minus(holes, largeComponents(holes, 0.25 * pieceArea)), mask);

        // A thin rim of table often survives along the photo border, where reference alignment is weakest.
        int rim = (int) Math.round(Math.sqrt(pieceArea) * 0.25);
        Mat frame = new Mat(mask.size(), CvType.CV_8U, new Scalar(255));
        frame.submat(rim, mask.rows() - rim, rim, mask.cols() - rim).setTo(new Scalar(0));
        mask = minus(mask, and(frame, below(tableDistance, 22), above(difference, 20)));
        return growGaps(boardLab, mask, pieceArea);
    }

    /** Keeps what stays joined to a large assembled area once bridges narrower than {@code bridge} are cut. */
    private static Mat attached(Mat mask, int bridge, double pieceArea) {
        Mat assembled = largeComponents(open(mask, bridge), 4 * pieceArea);
        Imgproc.dilate(assembled, assembled, disk(bridge));
        return and(mask, assembled);
    }

    /**
     * Removes pixels next to a detected gap that have the gap's color. Needed where the artwork expected there
     * resembles the table, so the reference cannot tell them apart.
     */
    private static Mat growGaps(Mat boardLab, Mat mask, double pieceArea) {
        double pieceSize = Math.sqrt(pieceArea);
        int step = (int) Math.round(pieceSize * 0.4) | 1;
        for (int iteration = 0; iteration < GAP_GROWTH_STEPS; iteration++) {
            Mat gaps = new Mat();
            Core.bitwise_not(mask, gaps);
            Mat samples = new Mat();
            Imgproc.erode(gaps, samples, disk(3));
            Mat gapDistance = distance(boardLab, normalizedBlur(boardLab, samples, pieceSize / 4));
            Mat reach = new Mat();
            Imgproc.dilate(gaps, reach, disk(step));
            mask = minus(mask, open(and(mask, reach, below(gapDistance, 6)), 5));
        }
        return mask;
    }

    /** Watershed moves the outline onto the strongest nearby image edge; returns a full-resolution mask. */
    static Mat snapToEdges(Mat board, Mat workMask, int pieceCount) {
        Mat mask = resize(workMask, board.size(), Imgproc.INTER_NEAREST);
        int band = (int) Math.round(Math.sqrt(board.size().area() / pieceCount) / 8);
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
        CompletableFuture<Void> valuesBlur = CompletableFuture.runAsync(
                () -> Imgproc.GaussianBlur(values, values, new Size(), sigma));
        try {
            Imgproc.GaussianBlur(weights, weights, new Size(), sigma);
        } finally {
            valuesBlur.join();
        }
        Core.add(weights, new Scalar(1e-6, 1e-6, 1e-6), weights);
        Core.divide(values, weights, values);
        return values;
    }

    private static Mat largeComponents(Mat mask, double minimumArea) {
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            int count = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids);
            byte[] keep = new byte[count];
            for (int label = 1; label < count; label++) {
                if (stats.get(label, Imgproc.CC_STAT_AREA)[0] >= minimumArea) {
                    keep[label] = (byte) 255;
                }
            }
            Mat result = new Mat(mask.size(), CvType.CV_8U);
            int[] labelRow = new int[labels.cols()];
            byte[] resultRow = new byte[labels.cols()];
            for (int row = 0; row < labels.rows(); row++) {
                labels.get(row, 0, labelRow);
                for (int col = 0; col < labelRow.length; col++) {
                    resultRow[col] = keep[labelRow[col]];
                }
                result.put(row, 0, resultRow);
            }
            return result;
        } finally {
            labels.release();
            stats.release();
            centroids.release();
        }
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

    record Result(Mat mask, Mat correctedReference, String note) {
    }
}
