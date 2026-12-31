package com.jigsaw.solver.image.internal.annotation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Experimental detector for loose pieces on an already rectified board. Inputs are borrowed. Returned polygons
 * contain Java values only and are in board-image pixels. A reference, when provided, must already be aligned to
 * the board and have exactly the same dimensions.
 *
 * <p>Closed piece-sized edges are proposals, not evidence of looseness: a dark exterior rim compared with the
 * interior and directional asymmetry in that rim are also required. Matching reference artwork suppresses proposals
 * when a reference is available.
 * Unshadowed pieces, overlapping pieces and outlines joined to other edges can be missed.
 */
public final class BoardShadowPieceDetector {
    private static final long MAX_IMAGE_PIXELS = 16_000_000;
    private static final long MAX_PROPOSAL_PIXELS = 32_000_000;
    private static final int MAX_CONTOURS = 10_000;
    private static final int MAX_RESULTS = 256;

    public record Vertex(int x, int y) {
    }

    public record Candidate(List<Vertex> polygon, double shadowContrast) {
        public Candidate {
            polygon = List.copyOf(polygon);
        }
    }

    /**
     * Detects shadowed, individually outlined pieces. The size estimate is derived from the image, in board pixels,
     * and is mandatory. A null reference disables artwork suppression; no per-piece annotations are used.
     *
     * @throws IllegalArgumentException for unsupported images or size estimates
     * @throws IllegalStateException if the bounded contour/proposal budget is exceeded
     */
    public List<Candidate> detect(Mat board, Mat alignedReference, double pieceWidth, double pieceHeight) {
        validate(board, alignedReference, pieceWidth, pieceHeight);
        Mat gray = new Mat();
        Mat edges = new Mat();
        Mat hierarchy = new Mat();
        Mat referenceGray = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.cvtColor(board, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.GaussianBlur(gray, gray, new Size(3, 3), 0);
            if (alignedReference != null) {
                Imgproc.cvtColor(alignedReference, referenceGray, Imgproc.COLOR_BGR2GRAY);
                Imgproc.GaussianBlur(referenceGray, referenceGray, new Size(3, 3), 0);
            }
            Imgproc.Canny(gray, edges, 35, 100);
            Imgproc.findContours(edges, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE);
            if (contours.size() > MAX_CONTOURS) {
                throw new IllegalStateException("Board edge contour budget exceeded.");
            }
            List<Proposal> proposals = new ArrayList<>();
            long proposalPixels = 0;
            int rim = Math.min(16, Math.max(2, (int) Math.round(Math.min(pieceWidth, pieceHeight) * 0.08)));
            for (MatOfPoint contour : contours) {
                Rect bounds = Imgproc.boundingRect(contour);
                if (!plausible(contour, bounds, board, pieceWidth, pieceHeight, rim)) {
                    continue;
                }
                proposalPixels += (long) (bounds.width + 2 * rim) * (bounds.height + 2 * rim);
                if (proposalPixels > MAX_PROPOSAL_PIXELS) {
                    throw new IllegalStateException("Board shadow proposal budget exceeded.");
                }
                double contrast = shadowContrast(gray, referenceGray, contour, bounds, rim);
                if (contrast >= 8) {
                    List<Vertex> polygon = new ArrayList<>();
                    for (Point point : contour.toArray()) {
                        polygon.add(new Vertex((int) point.x, (int) point.y));
                    }
                    proposals.add(new Proposal(new Candidate(polygon, contrast), bounds));
                }
            }
            proposals.sort(Comparator.comparingDouble((Proposal p) -> p.candidate().shadowContrast()).reversed());
            List<Proposal> selected = new ArrayList<>();
            for (Proposal proposal : proposals) {
                if (selected.stream().noneMatch(previous -> overlaps(previous.bounds(), proposal.bounds()))) {
                    if (selected.size() == MAX_RESULTS) {
                        throw new IllegalStateException("Board piece result budget exceeded.");
                    }
                    selected.add(proposal);
                }
            }
            return selected.stream().map(Proposal::candidate).toList();
        } finally {
            contours.forEach(MatOfPoint::release);
            referenceGray.release();
            hierarchy.release();
            edges.release();
            gray.release();
        }
    }

    private static void validate(Mat board, Mat reference, double width, double height) {
        if (board == null || board.empty() || board.type() != CvType.CV_8UC3
                || (long) board.cols() * board.rows() > MAX_IMAGE_PIXELS) {
            throw new IllegalArgumentException(
                    "Board must be a nonempty 8-bit BGR image of at most 16 million pixels.");
        }
        if (reference != null && (reference.empty() || reference.type() != CvType.CV_8UC3
                || reference.cols() != board.cols() || reference.rows() != board.rows())) {
            throw new IllegalArgumentException("Reference must be an aligned 8-bit BGR image of the board's size.");
        }
        if (!Double.isFinite(width) || !Double.isFinite(height) || width < 8 || height < 8
                || width > board.cols() || height > board.rows()) {
            throw new IllegalArgumentException("A valid image-derived piece size in board pixels is required.");
        }
    }

    private static boolean plausible(MatOfPoint contour, Rect bounds, Mat board, double width, double height, int rim) {
        double area = Math.abs(Imgproc.contourArea(contour));
        return bounds.width >= width * 0.6 && bounds.width <= width * 1.6
                && bounds.height >= height * 0.6 && bounds.height <= height * 1.6
                && area >= width * height * 0.35 && area <= width * height * 1.8
                && area >= bounds.area() * 0.35
                && bounds.x >= rim && bounds.y >= rim
                && bounds.x + bounds.width + rim <= board.cols()
                && bounds.y + bounds.height + rim <= board.rows();
    }

    private static double shadowContrast(Mat gray, Mat reference, MatOfPoint contour, Rect bounds, int rim) {
        Rect region = new Rect(bounds.x - rim, bounds.y - rim, bounds.width + 2 * rim, bounds.height + 2 * rim);
        Mat patch = gray.submat(region);
        Mat referencePatch = reference.empty() ? null : reference.submat(region);
        Mat mask = Mat.zeros(region.height, region.width, CvType.CV_8U);
        Mat inner = new Mat();
        Mat outer = new Mat();
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(2 * rim + 1, 2 * rim + 1));
        MatOfPoint local = new MatOfPoint();
        Mat difference = new Mat();
        try {
            Point[] points = contour.toArray();
            for (Point point : points) {
                point.x -= region.x;
                point.y -= region.y;
            }
            local.fromArray(points);
            Imgproc.fillPoly(mask, List.of(local), Scalar.all(255));
            Imgproc.erode(mask, inner, kernel);
            if (Core.countNonZero(inner) == 0) {
                return 0;
            }
            if (referencePatch != null) {
                Core.absdiff(patch, referencePatch, difference);
                if (Core.mean(difference, inner).val[0] < 12) {
                    return 0;
                }
            }
            Imgproc.dilate(mask, outer, kernel);
            Core.subtract(outer, mask, outer);
            int midX = region.width / 2;
            int midY = region.height / 2;
            double horizontal = Math.abs(meanIn(patch, outer, new Rect(0, 0, midX, region.height))
                    - meanIn(patch, outer, new Rect(midX, 0, region.width - midX, region.height)));
            double vertical = Math.abs(meanIn(patch, outer, new Rect(0, 0, region.width, midY))
                    - meanIn(patch, outer, new Rect(0, midY, region.width, region.height - midY)));
            if (Math.max(horizontal, vertical) < 12) {
                return 0;
            }
            Core.subtract(mask, inner, inner);
            return Core.mean(patch, inner).val[0] - Core.mean(patch, outer).val[0];
        } finally {
            difference.release();
            local.release();
            kernel.release();
            outer.release();
            inner.release();
            mask.release();
            if (referencePatch != null) {
                referencePatch.release();
            }
            patch.release();
        }
    }

    private static double meanIn(Mat image, Mat mask, Rect region) {
        Mat imagePart = image.submat(region);
        Mat maskPart = mask.submat(region);
        try {
            return Core.mean(imagePart, maskPart).val[0];
        } finally {
            maskPart.release();
            imagePart.release();
        }
    }

    private static boolean overlaps(Rect a, Rect b) {
        int width = Math.max(0, Math.min(a.x + a.width, b.x + b.width) - Math.max(a.x, b.x));
        int height = Math.max(0, Math.min(a.y + a.height, b.y + b.height) - Math.max(a.y, b.y));
        double intersection = (double) width * height;
        return intersection / Math.min(a.area(), b.area()) > 0.7;
    }

    private record Proposal(Candidate candidate, Rect bounds) {
    }
}
