package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.ImmutableJsonValues;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.opencv.ParallelBlur;
import com.jigsaw.solver.image.internal.reference.BoardReferenceCalibration;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/**
 * Uses the corrected reference as the expected appearance of the board to find leftover table, loose pieces and
 * wrongly removed pieces in the background-removed board, then snaps the outlines to image edges.
 */
public final class BoardForegroundRefiner {
    private static final int WORK_WIDTH = 2600;
    private static final int ITERATIONS = 2;
    private static final int GAP_GROWTH_STEPS = 4;
    private static final double MAXIMUM_CHANGED_AREA_FRACTION = 0.35;
    private static final double MAXIMUM_RESTORATION_LAB_ERROR = 8;
    private static final double MAXIMUM_RESTORATION_TEXTURE_DIFFERENCE = 0.7;

    private BoardForegroundRefiner() {
    }

    /**
     * Refines the alpha channel of the background-removed board. The result holds the corrected reference, or the
     * reason it was unreliable. The mask can be null even when reference correction succeeds, if the piece
     * scale is unavailable. The caller owns all non-null result Mats, including a rejected proposal.
     */
    public static Result refine(Mat board, Mat foregroundRgba, Mat reference,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize) {
        return refine(board, foregroundRgba, reference, pieceSize, null);
    }

    @SuppressWarnings("PMD.CompareObjectsWithEquals") // Identity decides which native Mat to release.
    public static Result refine(Mat board, Mat foregroundRgba, Mat reference,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Mat occlusionMask) {
        if (occlusionMask != null && (occlusionMask.empty() || occlusionMask.type() != CvType.CV_8UC1
                || occlusionMask.rows() != board.rows() || occlusionMask.cols() != board.cols())) {
            throw new IllegalArgumentException("Reference refinement requires a board-sized 8-bit occlusion mask.");
        }
        int pieceCount = estimatedPieceCount(board, pieceSize);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("estimatedPieceCount", pieceCount);
        if (pieceSize != null) {
            report.put("pieceWidth", pieceSize.width());
            report.put("pieceHeight", pieceSize.height());
        }
        List<Map<String, Object>> attempts = new ArrayList<>();
        report.put("calibrationAttempts", attempts);
        if (pieceCount == 0) {
            BoardReferenceCalibration.Result calibration = BoardReferenceCalibration.correct(
                    board, foregroundRgba, reference, occlusionMask);
            attempts.add(calibrationReport(calibration));
            report.put("outcome", "original-mask-no-piece-scale");
            return new Result(null, calibration.correctedReference(),
                    "A usable loose-piece size estimate is unavailable; review the original board cutout. "
                            + calibration.note(),
                    report);
        }
        try (MatScope scope = new MatScope()) {
            Mat original = scope.add(new Mat());
            Core.extractChannel(foregroundRgba, original, 3);
            Imgproc.threshold(original, original, 199, 255, Imgproc.THRESH_BINARY);

            Mat mask = original;
            ClassificationContext classification = null;
            BoardReferenceCalibration.Result calibration = null;
            boolean restorationOnly = false;
            String rejectedIteration = "";
            for (int iteration = 0; iteration < ITERATIONS; iteration++) {
                BoardReferenceCalibration.Result next;
                try (MatScope iterationScope = new MatScope()) {
                    Mat rgba = iterationScope.add(new Mat());
                    Imgproc.cvtColor(board, rgba, Imgproc.COLOR_BGR2BGRA);
                    Core.insertChannel(resize(iterationScope, mask, board.size(), Imgproc.INTER_NEAREST), rgba, 3);
                    next = BoardReferenceCalibration.correct(board, rgba, reference, occlusionMask);
                }
                attempts.add(calibrationReport(next));
                if (!next.reliable()) {
                    if (calibration == null) {
                        report.put("outcome", "original-mask-calibration-rejected");
                        return new Result(null, null, next.note(), report);
                    }
                    rejectedIteration = " Later calibration rejected; retained the previous iteration. " + next.note();
                    break;
                }
                scope.add(next.correctedReference());
                if (calibration != null) {
                    scope.release(calibration.correctedReference());
                }
                calibration = next;
                if (requiresRestorationOnly(calibration.metrics())) {
                    restorationOnly = true;
                    if (mask != original) {
                        scope.release(mask);
                    }
                    mask = scope.add(restoreReferenceMatchedArtwork(
                            board, original, calibration.correctedReference(), pieceCount));
                    preserveUncertain(mask, original, foregroundRgba, calibration.correctedReference());
                    break;
                }
                if (classification == null) {
                    classification = classificationContext(scope, board, original, pieceCount);
                }
                Mat nextMask = scope.add(classify(classification, calibration.correctedReference()));
                preserveUncertain(nextMask, original, foregroundRgba, calibration.correctedReference());
                if (mask != original) {
                    scope.release(mask);
                }
                mask = nextMask;
            }
            Mat result = scope.add(restorationOnly ? mask.clone() : snapToEdges(board, mask, pieceCount));
            preserveUncertain(result, original, foregroundRgba, calibration.correctedReference());
            report.put("refinementMode", restorationOnly
                    ? "reference-color-texture-restoration"
                    : "reference-classification-and-edge-snap");
            if (restorationOnly) {
                report.put("restorationMaximumLabError", MAXIMUM_RESTORATION_LAB_ERROR);
                report.put("restorationMaximumNormalizedTextureDifference", MAXIMUM_RESTORATION_TEXTURE_DIFFERENCE);
                report.put("restorationMinimumComponentArea", board.size().area() / pieceCount / 16);
            }
            double changedFraction = changedAreaFraction(original, result);
            report.put("changedAreaFraction", changedFraction);
            report.put("maximumChangedAreaFraction", MAXIMUM_CHANGED_AREA_FRACTION);
            if (excessiveChange(changedFraction)) {
                report.put("outcome", "original-mask-excessive-change");
                scope.keep(calibration.correctedReference());
                scope.keep(result);
                return new Result(null, calibration.correctedReference(),
                        "Board refinement rejected: proposed changes exceed 35% of the board; "
                                + "keeping the original cutout. " + calibration.note() + rejectedIteration,
                        report, result);
            }
            report.put("outcome", "refined-mask");
            scope.keep(result);
            scope.keep(calibration.correctedReference());
            return new Result(result, calibration.correctedReference(),
                    "Using an estimated piece scale equivalent to about " + pieceCount
                            + " pieces; review the cutout. "
                            + (restorationOnly
                                    ? "Only restored reference-matched artwork; kept existing foreground. "
                                    : "")
                            + calibration.note() + rejectedIteration,
                    report);
        }
    }

    static boolean requiresRestorationOnly(Map<String, Object> metrics) {
        return Boolean.FALSE.equals(metrics.get("flowApplied"))
                || Boolean.TRUE.equals(metrics.get("flowFallbackApplied"));
    }

    private static Map<String, Object> calibrationReport(BoardReferenceCalibration.Result calibration) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("accepted", calibration.reliable());
        report.put("reason", calibration.note());
        report.put("metrics", calibration.metrics());
        return report;
    }

    static Mat restoreReferenceMatchedArtwork(Mat board, Mat original, Mat reference, int pieceCount) {
        try (MatScope scope = new MatScope()) {
            double scale = Math.min(1, (double) WORK_WIDTH / board.cols());
            Size work = new Size(Math.round(board.cols() * scale), Math.round(board.rows() * scale));
            Mat workBoard = resize(scope, board, work, Imgproc.INTER_AREA);
            Mat workReference = resize(scope, reference, work, Imgproc.INTER_AREA);
            Mat colorDistance = distance(scope, lab(scope, workBoard), lab(scope, workReference));
            Imgproc.GaussianBlur(colorDistance, colorDistance, new Size(3, 3), 0);

            Mat boardTexture = localStandardDeviation(scope, workBoard);
            Mat referenceTexture = localStandardDeviation(scope, workReference);
            Mat textureDifference = scope.add(new Mat());
            Core.absdiff(boardTexture, referenceTexture, textureDifference);
            Core.add(referenceTexture, new Scalar(2), referenceTexture);
            Core.divide(textureDifference, referenceTexture, textureDifference);
            Mat unavailable = scope.add(new Mat());
            Core.inRange(workReference, new Scalar(0, 0, 0), new Scalar(3, 3, 3), unavailable);
            Mat available = scope.add(new Mat());
            Core.bitwise_not(unavailable, available);
            Mat matched = and(scope, below(scope, colorDistance, MAXIMUM_RESTORATION_LAB_ERROR),
                    below(scope, textureDifference, MAXIMUM_RESTORATION_TEXTURE_DIFFERENCE), available);
            Core.bitwise_or(matched, resize(scope, original, work, Imgproc.INTER_NEAREST), matched);
            Mat components = largeComponents(scope, matched, work.area() / pieceCount / 16);
            Mat result = resize(scope, components, board.size(), Imgproc.INTER_NEAREST);
            Core.bitwise_or(result, original, result);
            return scope.keep(result);
        }
    }

    private static Mat localStandardDeviation(MatScope scope, Mat bgr) {
        try (MatScope temporary = new MatScope()) {
            Mat gray = temporary.add(new Mat());
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY);
            gray.convertTo(gray, CvType.CV_32F);
            Mat mean = temporary.add(new Mat());
            Imgproc.GaussianBlur(gray, mean, new Size(11, 11), 3);
            Mat square = temporary.add(new Mat());
            Core.multiply(gray, gray, square);
            Imgproc.GaussianBlur(square, square, new Size(11, 11), 3);
            Core.multiply(mean, mean, mean);
            Mat deviation = scope.add(new Mat());
            Core.subtract(square, mean, deviation);
            Core.max(deviation, new Scalar(0), deviation);
            Core.sqrt(deviation, deviation);
            return deviation;
        }
    }

    static double changedAreaFraction(Mat original, Mat candidate) {
        Mat binary = new Mat();
        Mat changed = new Mat();
        try {
            Imgproc.threshold(candidate, binary, 199, 255, Imgproc.THRESH_BINARY);
            Core.compare(original, binary, changed, Core.CMP_NE);
            return Core.countNonZero(changed) / original.size().area();
        } finally {
            changed.release();
            binary.release();
        }
    }

    static boolean excessiveChange(double fraction) {
        return fraction > MAXIMUM_CHANGED_AREA_FRACTION;
    }

    static void preserveUncertain(Mat mask, Mat original, Mat rgba, Mat reference) {
        try (MatScope temporary = new MatScope()) {
            Mat resizedReference = resize(temporary, reference, mask.size(), Imgproc.INTER_AREA);
            Mat unavailable = temporary.add(new Mat());
            Core.inRange(resizedReference, new Scalar(0, 0, 0), new Scalar(3, 3, 3), unavailable);
            Mat alpha = temporary.add(new Mat());
            Core.extractChannel(rgba, alpha, 3);
            Mat resizedAlpha = resize(temporary, alpha, mask.size(), Imgproc.INTER_NEAREST);
            Mat partial = temporary.add(new Mat());
            Core.inRange(resizedAlpha, new Scalar(1), new Scalar(254), partial);
            Core.bitwise_or(unavailable, partial, unavailable);
            Mat originalAtSize = resize(temporary, original, mask.size(), Imgproc.INTER_NEAREST);
            originalAtSize.copyTo(mask, unavailable);
            resizedAlpha.copyTo(mask, partial);
        }
    }

    private static int estimatedPieceCount(Mat board, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        if (size == null || size.width() <= 0 || size.height() <= 0
                || size.width() > board.cols() / 2 || size.height() > board.rows() / 2) {
            return 0;
        }
        double scale = Math.min(1, (double) WORK_WIDTH / board.cols());
        if (Math.min(size.width(), size.height()) * scale < 12) {
            return 0;
        }
        return (int) Math.round(board.size().area() / ((double) size.width() * size.height()));
    }

    private record ClassificationContext(Size work, Mat original, Mat background,
            Mat boardLab, Mat tableDistance, double pieceArea) {
    }

    private static ClassificationContext classificationContext(
            MatScope scope, Mat fullBoard, Mat fullOriginal, int pieceCount) {
        double workScale = Math.min(1, (double) WORK_WIDTH / fullBoard.cols());
        Size work = new Size(
                Math.round(fullBoard.cols() * workScale), Math.round(fullBoard.rows() * workScale));
        Mat board = resize(scope, fullBoard, work, Imgproc.INTER_AREA);
        Mat original = resize(scope, fullOriginal, work, Imgproc.INTER_NEAREST);
        Mat background = scope.add(new Mat());
        Core.bitwise_not(original, background);
        Mat boardLab = blurredLab(scope, board);
        Mat tableDistance;
        try (MatScope temporary = new MatScope()) {
            Mat tableSamples = temporary.add(new Mat());
            Imgproc.erode(background, tableSamples, disk(temporary, 9));
            Mat table = normalizedBlur(temporary, boardLab, tableSamples, board.cols() / 20.0);
            tableDistance = distance(scope, boardLab, table);
        }
        scope.release(board);
        return new ClassificationContext(work, original, background, boardLab, tableDistance,
                work.area() / pieceCount);
    }

    /** Returns the cleaned mask at the working resolution. */
    static Mat classify(Mat fullBoard, Mat fullOriginal, Mat correctedReference, int pieceCount) {
        try (MatScope scope = new MatScope()) {
            return classify(classificationContext(scope, fullBoard, fullOriginal, pieceCount), correctedReference);
        }
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    private static Mat classify(ClassificationContext context, Mat correctedReference) {
        try (MatScope scope = new MatScope()) {
            Mat original = context.original();
            Mat background = context.background();
            Mat boardLab = context.boardLab();
            Mat tableDistance = context.tableDistance();
            double pieceArea = context.pieceArea();
            Mat reference = resize(scope, correctedReference, context.work(), Imgproc.INTER_AREA);
            Mat difference = referenceDifference(scope, boardLab, reference);
            scope.release(reference);

            // Positive where a pixel looks more like the table than like the artwork expected there.
            Mat evidence = scope.add(new Mat());
            Core.subtract(difference, tableDistance, evidence);
            ParallelBlur.gaussian(evidence, evidence, Math.sqrt(pieceArea) / 14);
            Mat smoothDifference = scope.add(new Mat());
            ParallelBlur.gaussian(difference, smoothDifference, Math.sqrt(pieceArea) / 10);

            Mat mask;
            try (MatScope temporary = new MatScope()) {
                Mat tableLike = and(temporary, original, above(temporary, evidence, 4),
                        above(temporary, difference, 12));
                Mat leftoverTable = largeComponents(temporary, open(temporary, tableLike, 5), 0.08 * pieceArea);
                Mat loosePieces = largeComponents(temporary,
                        open(temporary, and(temporary, original, above(temporary, smoothDifference, 28)), 9),
                        0.5 * pieceArea);
                Mat restored = largeComponents(temporary, open(temporary, and(temporary, background,
                        below(temporary, smoothDifference, 10), below(temporary, evidence, -10)), 9),
                        0.3 * pieceArea);
                mask = minus(scope, minus(temporary, original, leftoverTable), loosePieces);
                Core.bitwise_or(mask, restored, mask);
                // Lightly blurred so that narrow table gaps around loose pieces survive.
                Mat tableGaps = and(temporary, below(temporary, tableDistance, 14), above(temporary, difference, 14));
                // A near-exact table color needs less disagreement with the reference.
                Core.bitwise_or(tableGaps,
                        and(temporary, below(temporary, tableDistance, 6), above(temporary, difference, 8)),
                        tableGaps);
                Mat next = minus(scope, mask, largeComponents(temporary, tableGaps, 0.02 * pieceArea));
                scope.release(mask);
                mask = next;
            }
            scope.release(evidence);
            scope.release(smoothDifference);
            // Floating pieces are at most joined to the puzzle by narrow bridges; assembled islands span several pieces.
            double pieceSize = Math.sqrt(pieceArea);
            try (MatScope temporary = new MatScope()) {
                Mat attached = attached(temporary, mask, (int) Math.round(pieceSize * 0.16) | 1, pieceArea);
                scope.release(mask);
                mask = scope.add(temporary.keep(attached));
                // A wider cut frees more floating pieces, but what it detaches below piece size is usually real puzzle.
                Mat detached = minus(temporary, mask,
                        attached(temporary, mask, (int) Math.round(pieceSize * 0.34) | 1, pieceArea));
                Mat next = minus(scope, mask, largeComponents(temporary, detached, 0.6 * pieceArea));
                scope.release(mask);
                mask = next;
                Mat holes = temporary.add(new Mat());
                Core.bitwise_not(mask, holes);
                Core.bitwise_or(mask, minus(temporary, holes, largeComponents(temporary, holes, 0.25 * pieceArea)),
                        mask);

                // A thin rim of table often survives along the photo border.
                int rim = (int) Math.round(Math.sqrt(pieceArea) * 0.25);
                Mat frame = temporary.add(new Mat(mask.size(), CvType.CV_8U, new Scalar(255)));
                temporary.add(frame.submat(rim, mask.rows() - rim, rim, mask.cols() - rim)).setTo(new Scalar(0));
                next = minus(scope, mask,
                        and(temporary, frame, below(temporary, tableDistance, 22), above(temporary, difference, 20)));
                scope.release(mask);
                mask = next;
            }
            scope.release(difference);
            return scope.keep(growGaps(scope, boardLab, mask, pieceArea));
        }
    }

    /** Keeps what stays joined to a large assembled area once bridges narrower than {@code bridge} are cut. */
    private static Mat attached(MatScope scope, Mat mask, int bridge, double pieceArea) {
        try (MatScope temporary = new MatScope()) {
            Mat assembled = largeComponents(temporary, open(temporary, mask, bridge), 4 * pieceArea);
            Imgproc.dilate(assembled, assembled, disk(temporary, bridge));
            return and(scope, mask, assembled);
        }
    }

    /**
     * Removes pixels next to a detected gap that have the gap's color. Needed where the artwork expected there
     * resembles the table, so the reference cannot tell them apart.
     */
    private static Mat growGaps(MatScope scope, Mat boardLab, Mat mask, double pieceArea) {
        double pieceSize = Math.sqrt(pieceArea);
        int step = (int) Math.round(pieceSize * 0.4) | 1;
        for (int iteration = 0; iteration < GAP_GROWTH_STEPS; iteration++) {
            try (MatScope temporary = new MatScope()) {
                Mat gaps = temporary.add(new Mat());
                Core.bitwise_not(mask, gaps);
                Mat samples = temporary.add(new Mat());
                Imgproc.erode(gaps, samples, disk(temporary, 3));
                Mat gapDistance = distance(temporary, boardLab,
                        normalizedBlur(temporary, boardLab, samples, pieceSize / 4));
                Mat reach = temporary.add(new Mat());
                Imgproc.dilate(gaps, reach, disk(temporary, step));
                Mat next = minus(scope, mask, open(temporary, and(temporary, mask, reach,
                        below(temporary, gapDistance, 6)), 5));
                scope.release(mask);
                mask = next;
            }
        }
        return mask;
    }

    /** Watershed moves the outline onto the strongest nearby image edge; returns a full-resolution mask. */
    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    static Mat snapToEdges(Mat board, Mat workMask, int pieceCount) {
        try (MatScope scope = new MatScope()) {
            Mat mask = resize(scope, workMask, board.size(), Imgproc.INTER_NEAREST);
            int band = (int) Math.round(Math.sqrt(board.size().area() / pieceCount) / 8);
            Mat foreground = scope.add(new Mat());
            Imgproc.erode(mask, foreground, disk(scope, 2 * band + 1));
            Mat background = scope.add(new Mat());
            Core.bitwise_not(mask, background);
            Imgproc.erode(background, background, disk(scope, 2 * band + 1));
            Mat markers = scope.add(Mat.zeros(mask.size(), CvType.CV_32S));
            markers.setTo(new Scalar(1), background);
            markers.setTo(new Scalar(2), foreground);
            Mat smoothed = scope.add(new Mat());
            Imgproc.GaussianBlur(board, smoothed, new Size(), 1.5);
            Imgproc.watershed(smoothed, markers);
            Mat result = scope.add(new Mat());
            Core.compare(markers, new Scalar(2), result, Core.CMP_EQ);
            // Watershed leaves its ridge lines and the image frame unlabeled.
            Imgproc.dilate(result, result, disk(scope, 3));
            Imgproc.medianBlur(result, result, (band / 2) * 2 + 1);
            // The photo frame is itself a strong edge; do not let outlines snap out to it.
            Mat interior = scope.add(Mat.zeros(mask.size(), CvType.CV_8U));
            int margin = 2 * band;
            scope.add(interior.submat(margin, mask.rows() - margin, margin, mask.cols() - margin))
                    .setTo(new Scalar(255));
            Core.bitwise_or(interior, mask, interior);
            Core.bitwise_and(result, interior, result);
            return scope.keep(result);
        }
    }

    /** Blurred Lab distance to the reference, tolerating a few pixels of remaining misalignment. */
    private static Mat referenceDifference(MatScope scope, Mat boardLab, Mat reference) {
        try (MatScope temporary = new MatScope()) {
            Mat referenceLab = blurredLab(temporary, reference);
            Mat best = null;
            for (int dy = -3; dy <= 3; dy += 3) {
                for (int dx = -3; dx <= 3; dx += 3) {
                    try (MatScope offset = new MatScope()) {
                        Mat translation = offset.add(Mat.eye(2, 3, CvType.CV_64F));
                        translation.put(0, 2, dx);
                        translation.put(1, 2, dy);
                        Mat shifted = offset.add(new Mat());
                        Imgproc.warpAffine(referenceLab, shifted, translation, referenceLab.size(),
                                Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE);
                        Mat distance = distance(offset, boardLab, shifted);
                        if (best == null) {
                            best = temporary.add(offset.keep(distance));
                        } else {
                            Core.min(best, distance, best);
                        }
                    }
                }
            }
            return scope.add(temporary.keep(best));
        }
    }

    private static Mat blurredLab(MatScope scope, Mat bgr) {
        Mat floating = lab(scope, bgr);
        Imgproc.GaussianBlur(floating, floating, new Size(), 2);
        return floating;
    }

    private static Mat lab(MatScope scope, Mat bgr) {
        Mat floating = scope.add(new Mat());
        bgr.convertTo(floating, CvType.CV_32FC3, 1.0 / 255);
        Imgproc.cvtColor(floating, floating, Imgproc.COLOR_BGR2Lab);
        return floating;
    }

    private static Mat distance(MatScope scope, Mat first, Mat second) {
        try (MatScope temporary = new MatScope()) {
            Mat delta = temporary.add(new Mat());
            Core.subtract(first, second, delta);
            Core.multiply(delta, delta, delta);
            Mat sum = scope.add(new Mat());
            Core.transform(delta, sum, temporary.add(Mat.ones(1, 3, CvType.CV_32F)));
            Core.sqrt(sum, sum);
            return sum;
        }
    }

    private static Mat normalizedBlur(MatScope scope, Mat image, Mat mask, double sigma) {
        try (MatScope temporary = new MatScope()) {
            Mat weight = temporary.add(new Mat());
            mask.convertTo(weight, CvType.CV_32F, 1.0 / 255);
            Mat weights = temporary.add(new Mat());
            Core.merge(List.of(weight, weight, weight), weights);
            Mat values = scope.add(new Mat());
            Core.multiply(image, weights, values);
            ParallelBlur.gaussian(values, values, sigma);
            ParallelBlur.gaussian(weights, weights, sigma);
            Core.add(weights, new Scalar(1e-6, 1e-6, 1e-6), weights);
            Core.divide(values, weights, values);
            return values;
        }
    }

    private static Mat largeComponents(MatScope scope, Mat mask, double minimumArea) {
        try (MatScope temporary = new MatScope()) {
            Mat labels = temporary.add(new Mat());
            Mat stats = temporary.add(new Mat());
            int count = Imgproc.connectedComponentsWithStats(mask, labels, stats, temporary.add(new Mat()));
            byte[] keep = new byte[count];
            for (int label = 1; label < count; label++) {
                if (stats.get(label, Imgproc.CC_STAT_AREA)[0] >= minimumArea) {
                    keep[label] = (byte) 255;
                }
            }
            Mat result = scope.add(new Mat(mask.size(), CvType.CV_8U));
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
        }
    }

    private static Mat above(MatScope scope, Mat values, double threshold) {
        Mat result = scope.add(new Mat());
        Core.compare(values, new Scalar(threshold), result, Core.CMP_GT);
        return result;
    }

    private static Mat below(MatScope scope, Mat values, double threshold) {
        Mat result = scope.add(new Mat());
        Core.compare(values, new Scalar(threshold), result, Core.CMP_LT);
        return result;
    }

    private static Mat and(MatScope scope, Mat first, Mat... others) {
        Mat result = scope.add(first.clone());
        for (Mat other : others) {
            Core.bitwise_and(result, other, result);
        }
        return result;
    }

    private static Mat minus(MatScope scope, Mat first, Mat second) {
        Mat result = scope.add(new Mat());
        Core.bitwise_not(second, result);
        Core.bitwise_and(first, result, result);
        return result;
    }

    private static Mat open(MatScope scope, Mat mask, int size) {
        Mat result = scope.add(new Mat());
        Imgproc.morphologyEx(mask, result, Imgproc.MORPH_OPEN, disk(scope, size));
        return result;
    }

    private static Mat disk(MatScope scope, int size) {
        return scope.add(Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(size, size)));
    }

    private static Mat resize(MatScope scope, Mat image, Size size, int interpolation) {
        Mat result = scope.add(new Mat());
        Imgproc.resize(image, result, size, 0, 0, interpolation);
        return result;
    }

    static final class MatScope implements AutoCloseable {
        private final List<Mat> mats = new ArrayList<>();

        Mat add(Mat mat) {
            mats.add(mat);
            return mat;
        }

        Mat keep(Mat mat) {
            if (!mats.remove(mat)) {
                throw new IllegalStateException("Mat is not owned by this scope.");
            }
            return mat;
        }

        void release(Mat mat) {
            keep(mat).release();
        }

        @Override
        public void close() {
            for (int index = mats.size() - 1; index >= 0; index--) {
                mats.get(index).release();
            }
            mats.clear();
        }
    }

    public record Result(Mat mask, Mat correctedReference, String note, Map<String, Object> report,
            Mat rejectedProposal) {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "These native Mats are transferred to the result's caller, which owns and releases them.")
        public Result {
            report = ImmutableJsonValues.copyMap(report);
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The result transfers native Mat ownership to the caller, which must release it.")
        public Mat mask() {
            return mask;
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The result transfers native Mat ownership to the caller, which must release it.")
        public Mat correctedReference() {
            return correctedReference;
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The result transfers native Mat ownership to the caller, which must release it.")
        public Mat rejectedProposal() {
            return rejectedProposal;
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "The constructor recursively copies report maps and lists into immutable values.")
        public Map<String, Object> report() {
            return report;
        }

        public Result(Mat mask, Mat correctedReference, String note, Map<String, Object> report) {
            this(mask, correctedReference, note, report, null);
        }
    }
}
