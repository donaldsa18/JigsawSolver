package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.List;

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

import com.jigsaw.solver.image.internal.model.AnnotationData;

/**
 * Tells stray pieces lying on the board from placed pieces that the loose-piece detector also picked up: a placed
 * piece shows the artwork expected at its position.
 */
public final class LooseCandidateFilter {
    private static final double MAXIMUM_PLACED_DIFFERENCE = 18;
    private static final int SEARCH_RADIUS = 30;

    private LooseCandidateFilter() {
    }

    /**
     * Returns the candidates on the board that differ from the reference there. Candidate polygons are in photo
     * coordinates. Without a reference nothing can be told apart, so no candidate is returned.
     */
    public static List<AnnotationData.PieceCandidateAnnotation> notMatchingArtwork(
            Mat board,
            Mat reference,
            List<AnnotationData.PieceCandidateAnnotation> candidates,
            Point[] boardCorners) {
        if (reference == null) {
            return List.of();
        }
        MatOfPoint2f sourceCorners = new MatOfPoint2f(boardCorners);
        MatOfPoint2f destinationCorners = new MatOfPoint2f(
                new Point(0, 0), new Point(board.cols() - 1, 0),
                new Point(board.cols() - 1, board.rows() - 1), new Point(0, board.rows() - 1));
        Mat toBoard = null;
        Mat boardLab = null;
        Mat referenceLab = null;
        try {
            toBoard = Imgproc.getPerspectiveTransform(sourceCorners, destinationCorners);
            boardLab = lab(board);
            referenceLab = lab(reference);
            Imgproc.resize(referenceLab, referenceLab, board.size(), 0, 0, Imgproc.INTER_CUBIC);
            Core.copyMakeBorder(referenceLab, referenceLab,
                    SEARCH_RADIUS, SEARCH_RADIUS, SEARCH_RADIUS, SEARCH_RADIUS, Core.BORDER_REPLICATE);
            List<AnnotationData.PieceCandidateAnnotation> strays = new ArrayList<>();
            for (AnnotationData.PieceCandidateAnnotation candidate : candidates) {
                MatOfPoint2f source = new MatOfPoint2f(candidate.polygon().stream()
                        .map(point -> new Point(point.x(), point.y()))
                        .toArray(Point[]::new));
                MatOfPoint2f moved = new MatOfPoint2f();
                try {
                    Core.perspectiveTransform(source, moved, toBoard);
                    if (difference(boardLab, referenceLab, moved.toArray()) > MAXIMUM_PLACED_DIFFERENCE) {
                        strays.add(candidate);
                    }
                } finally {
                    source.release();
                    moved.release();
                }
            }
            return strays;
        } finally {
            if (referenceLab != null) {
                referenceLab.release();
            }
            if (boardLab != null) {
                boardLab.release();
            }
            if (toBoard != null) {
                toBoard.release();
            }
            destinationCorners.release();
            sourceCorners.release();
        }
    }

    /** Mean Lab distance inside the polygon at the best small shift, or zero if it covers no board pixels. */
    private static double difference(Mat board, Mat paddedReference, Point[] polygon) {
        MatOfPoint contour = new MatOfPoint(polygon);
        Rect bounds;
        try {
            bounds = Imgproc.boundingRect(contour);
        } finally {
            contour.release();
        }
        int left = Math.max(0, bounds.x);
        int top = Math.max(0, bounds.y);
        int width = Math.min(board.cols(), bounds.x + bounds.width) - left;
        int height = Math.min(board.rows(), bounds.y + bounds.height) - top;
        if (width <= 0 || height <= 0) {
            return 0;
        }
        Mat mask = Mat.zeros(height, width, CvType.CV_8U);
        MatOfPoint local = new MatOfPoint(java.util.Arrays.stream(polygon)
                .map(point -> new Point(point.x - left, point.y - top))
                .toArray(Point[]::new));
        Mat weight = new Mat();
        Mat weights = new Mat();
        Mat scores = new Mat();
        Mat delta = new Mat();
        Mat kernel = null;
        Mat template = null;
        Mat search = null;
        Mat matched = null;
        Mat sumChannels = null;
        try {
            Imgproc.fillPoly(mask, List.of(local), Scalar.all(255));
            // The polygon's rim includes piece shadows and table.
            int inset = (Math.min(width, height) / 12) | 1;
            kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(inset, inset));
            Imgproc.erode(mask, mask, kernel);
            if (Core.countNonZero(mask) == 0) {
                return 0;
            }
            template = board.submat(new Rect(left, top, width, height));
            search = paddedReference.submat(
                    new Rect(left, top, width + 2 * SEARCH_RADIUS, height + 2 * SEARCH_RADIUS));
            mask.convertTo(weight, CvType.CV_32F, 1.0 / 255);
            Core.merge(List.of(weight, weight, weight), weights);
            Imgproc.matchTemplate(search, template, scores, Imgproc.TM_SQDIFF, weights);
            Point best = Core.minMaxLoc(scores).minLoc;

            matched = search.submat(new Rect((int) best.x, (int) best.y, width, height));
            Core.subtract(template, matched, delta);
            Core.multiply(delta, delta, delta);
            sumChannels = Mat.ones(1, 3, CvType.CV_32F);
            Core.transform(delta, delta, sumChannels);
            Core.sqrt(delta, delta);
            return Core.mean(delta, mask).val[0];
        } finally {
            if (sumChannels != null) {
                sumChannels.release();
            }
            if (matched != null) {
                matched.release();
            }
            if (search != null) {
                search.release();
            }
            if (template != null) {
                template.release();
            }
            if (kernel != null) {
                kernel.release();
            }
            delta.release();
            scores.release();
            weights.release();
            weight.release();
            local.release();
            mask.release();
        }
    }

    private static Mat lab(Mat bgr) {
        Mat floating = new Mat();
        try {
            bgr.convertTo(floating, CvType.CV_32FC3, 1.0 / 255);
            Imgproc.cvtColor(floating, floating, Imgproc.COLOR_BGR2Lab);
            Imgproc.GaussianBlur(floating, floating, new Size(), 2);
            return floating;
        } catch (RuntimeException | Error exception) {
            floating.release();
            throw exception;
        }
    }
}
