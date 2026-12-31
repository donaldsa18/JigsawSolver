package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.ColorCheckReport;
import com.jigsaw.solver.image.ColorCheckReport.Piece;
import com.jigsaw.solver.image.ColorCheckReport.Status;
import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.reference.ReferenceRegistration;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.solve.contour.ContourExtractor;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverColorCenter;

/** Independent, best-effort post-solve measurement. Inputs and placements are never modified. */
public final class ColorChecker {
    private ColorChecker() {
    }

    public static ColorCheckReport check(SolveInputs inputs, PreparedPuzzle puzzle, List<BoardSlotMatch> matches) {
        try {
            if (!inputs.artwork().available()) {
                return unavailable(matches, "Puzzle artwork is unavailable (including white puzzles).");
            }
            if (inputs.referencePath() == null) {
                return unavailable(matches, "No reference artwork is available.");
            }
            return registered(inputs, puzzle, matches);
        } catch (IOException exception) {
            return unavailable(matches, "Artwork diagnostic unavailable: " + exception.getMessage());
        }
    }

    private static ColorCheckReport registered(SolveInputs inputs, PreparedPuzzle puzzle, List<BoardSlotMatch> matches)
            throws IOException {
        Mat reference = OpenCvImages.readColor(inputs.referencePath());
        Mat aligned = null;
        Mat validity = null;
        try {
            Path corrected = inputs.artifactDirectory().resolve("reference-image-board-corrected.jpg")
                    .toAbsolutePath().normalize();
            var alignment = inputs.annotations().referenceAlignment();
            Path boardPath = inputs.artifactDirectory().resolve("board-region.jpg");
            boolean verified = inputs.referencePath().equals(corrected) && alignment != null
                    && Files.isRegularFile(boardPath)
                    && RunCache.fileFingerprint(boardPath).equals(alignment.boardFingerprint())
                    && RunCache.fileFingerprint(corrected).equals(alignment.referenceFingerprint())
                    && reference.size().equals(puzzle.board().size());
            if (verified) {
                aligned = reference.clone();
                validity = new Mat();
                Core.inRange(reference, new Scalar(0, 0, 0), new Scalar(3, 3, 3), validity);
                Core.bitwise_not(validity, validity);
            } else {
                var registration = ReferenceRegistration.registerReference(puzzle.board(), reference);
                aligned = registration.alignedReference();
                if (!registration.colorAvailable()) {
                    return unavailable(matches, "No reliable board/reference registration: " + registration.note());
                }
                validity = referenceValidity(reference, puzzle.board(), registration);
                if (validity == null) {
                    return unavailable(matches, "Registration does not provide reference coverage geometry.");
                }
            }
            return measure(puzzle, matches, aligned, validity);
        } finally {
            reference.release();
            if (aligned != null) {
                aligned.release();
            }
            if (validity != null) {
                validity.release();
            }
        }
    }

    static Mat referenceValidity(Mat reference, Mat board, ReferenceRegistration.Registration registration) {
        Object value = registration.metrics().get("referenceToBoardHomography");
        if (!(value instanceof List<?> values) || values.size() != 9) {
            return null;
        }
        double[] matrix = new double[9];
        for (int i = 0; i < 9; i++) {
            if (!(values.get(i) instanceof Number number)) {
                return null;
            }
            matrix[i] = number.doubleValue();
            if (!Double.isFinite(matrix[i])) {
                return null;
            }
        }
        Mat source = new Mat(reference.rows(), reference.cols(), CvType.CV_8UC1, new Scalar(255));
        Mat transform = new Mat(3, 3, CvType.CV_64F);
        Mat result = new Mat();
        boolean transferred = false;
        try {
            transform.put(0, 0, matrix);
            Imgproc.warpPerspective(source, result, transform, board.size(), Imgproc.INTER_NEAREST,
                    Core.BORDER_CONSTANT, new Scalar(0));
            transferred = true;
            return result;
        } finally {
            source.release();
            transform.release();
            if (!transferred) {
                result.release();
            }
        }
    }

    public static ColorCheckReport measure(PreparedPuzzle puzzle, List<BoardSlotMatch> matches,
            Mat aligned, Mat validity) {
        List<Piece> results = new ArrayList<>();
        long samples = 0;
        double sum = 0;
        for (BoardSlotMatch match : matches) {
            Piece result;
            try {
                var piece = puzzle.pieces().stream().filter(p -> p.id().equals(match.pieceId()))
                        .findFirst().orElse(null);
                result = piece == null
                        ? unavailable(match, "Piece cutout is unavailable.")
                        : measurePiece(puzzle.algorithm(), piece, match, aligned, validity);
            } catch (IOException exception) {
                result = unavailable(match, "Unable to measure artwork: " + exception.getMessage());
            }
            results.add(result);
            if (result.status() == Status.AVAILABLE) {
                samples += result.sampledPixels();
                sum += result.meanAbsoluteBgrError() * result.sampledPixels();
            }
        }
        return new ColorCheckReport(samples == 0 ? Status.UNAVAILABLE : Status.AVAILABLE,
                samples == 0
                        ? "No suggested piece has sufficient artwork coverage."
                        : "Pixel-weighted mean; uncalibrated diagnostic, not a correctness probability.",
                samples, samples == 0 ? null : sum / samples, results);
    }

    private static Piece measurePiece(SolveAlgorithm algorithm, PreparedPuzzle.Piece piece, BoardSlotMatch match,
            Mat aligned, Mat validity) throws IOException {
        if (match.flipped()) {
            return unavailable(match, "Face-down artwork cannot be compared.");
        }
        if (match.targetX() == null || match.targetY() == null
                || !Double.isFinite(match.targetX()) || !Double.isFinite(match.targetY())
                || !Double.isFinite(match.rotationDegrees())
                || !Double.isFinite(piece.boardScale()) || piece.boardScale() <= 0) {
            return unavailable(match, "Board-space pose or piece scale is unavailable.");
        }
        Mat mask = piece.boardMask();
        Mat scaled = new Mat();
        Mat color = new Mat();
        Mat placed = new Mat();
        Mat placedMask = new Mat();
        Mat difference = new Mat();
        Mat kernel = new Mat();
        Mat transform = null;
        try {
            double centerX;
            double centerY;
            if (algorithm == SolveAlgorithm.ZOLVER) {
                double[] center = ZolverColorCenter.extract(piece.id(), piece.cutout(), true);
                centerX = center[0] * piece.boardScale();
                centerY = center[1] * piece.boardScale();
            } else {
                var center = ContourExtractor.extract(piece.id(), mask, false);
                centerX = center.centerX();
                centerY = center.centerY();
            }
            Imgproc.resize(piece.cutout(), scaled, mask.size(), 0, 0, Imgproc.INTER_LINEAR);
            Imgproc.cvtColor(scaled, color, Imgproc.COLOR_BGRA2BGR);
            Imgproc.erode(mask, mask, kernel);
            int total = Core.countNonZero(mask);
            if (total == 0) {
                return unavailable(match, "Insufficient artwork mask coverage.");
            }
            transform = Imgproc.getRotationMatrix2D(new Point(centerX, centerY), match.rotationDegrees(), 1);
            transform.put(0, 2, transform.get(0, 2)[0] + match.targetX() - centerX);
            transform.put(1, 2, transform.get(1, 2)[0] + match.targetY() - centerY);
            Imgproc.warpAffine(color, placed, transform, aligned.size(), Imgproc.INTER_LINEAR);
            Imgproc.warpAffine(mask, placedMask, transform, aligned.size(), Imgproc.INTER_NEAREST);
            Core.bitwise_and(placedMask, validity, placedMask);
            int samples = Core.countNonZero(placedMask);
            double coverage = Math.min(1, samples / (double) total);
            if (samples < 100 || coverage < 0.6) {
                return new Piece(match.pieceId(), match.slotId(), Status.UNAVAILABLE,
                        "Insufficient mask-covered reference pixels.", samples, coverage, null);
            }
            Core.absdiff(placed, aligned, difference);
            Scalar mean = Core.mean(difference, placedMask);
            return new Piece(match.pieceId(), match.slotId(), Status.AVAILABLE,
                    "Mean absolute BGR channel error; not a probability.", samples, coverage,
                    (mean.val[0] + mean.val[1] + mean.val[2]) / 3);
        } finally {
            mask.release();
            scaled.release();
            color.release();
            placed.release();
            placedMask.release();
            difference.release();
            kernel.release();
            if (transform != null) {
                transform.release();
            }
        }
    }

    private static ColorCheckReport unavailable(List<BoardSlotMatch> matches, String reason) {
        return new ColorCheckReport(Status.UNAVAILABLE, reason, 0, null,
                matches.stream().map(match -> unavailable(match, reason)).toList());
    }

    private static Piece unavailable(BoardSlotMatch match, String reason) {
        return new Piece(match.pieceId(), match.slotId(), Status.UNAVAILABLE, reason, 0, null, null);
    }
}
