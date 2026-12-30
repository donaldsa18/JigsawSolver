package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.core.AssemblyValidation;
import com.jigsaw.solver.core.AssemblyValidation.NeighborCheck;
import com.jigsaw.solver.core.AssemblyValidation.PlacementCheck;
import com.jigsaw.solver.core.AssemblyValidation.Status;
import com.jigsaw.solver.core.AssemblyValidation.Tolerances;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Screens actual placed silhouettes independently of search scores. All validation inputs are borrowed. */
public final class AssemblyValidator {
    private static final double MAXIMUM_OVERLAP = 0.03;
    private static final double MAXIMUM_OUTSIDE = 0.03;
    private static final double MINIMUM_SUPPORT = 0.5;

    private AssemblyValidator() {
    }

    public static AssemblyValidation validate(Mat observedForeground, int rows, int columns,
            List<PlacedMask> placed) {
        if (observedForeground.empty() || observedForeground.type() != CvType.CV_8UC1
                || rows < 1 || columns < 1
                || rows > observedForeground.rows() || columns > observedForeground.cols()) {
            throw new IllegalArgumentException("Validation requires an 8-bit board mask and a valid grid.");
        }
        double cellWidth = observedForeground.cols() / (double) columns;
        double cellHeight = observedForeground.rows() / (double) rows;
        int contactDistance = Math.max(1, (int) Math.round(Math.min(cellWidth, cellHeight) * 0.03));
        Tolerances tolerances = new Tolerances(
                MAXIMUM_OVERLAP, MAXIMUM_OUTSIDE, MINIMUM_SUPPORT, contactDistance);
        List<PlacementCheck> checks = new ArrayList<>();
        List<NeighborCheck> neighbors = new ArrayList<>();
        List<String> issues = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        Set<Long> cells = new HashSet<>();
        int[] areas = new int[placed.size()];
        Mat foreground = new Mat();
        try {
            Imgproc.threshold(observedForeground, foreground, 127, 255, Imgproc.THRESH_BINARY);
            Rect board = new Rect(0, 0, foreground.cols(), foreground.rows());
            for (PlacedMask piece : placed) {
                if (!ids.add(piece.pieceId())) {
                    issues.add("Duplicate piece assignment: " + piece.pieceId());
                }
                long cell = ((long) piece.row() << 32) | (piece.column() & 0xffffffffL);
                if (!cells.add(cell)) {
                    issues.add("Duplicate board-cell assignment: " + piece.row() + "," + piece.column());
                }
                if (piece.row() < 0 || piece.row() >= rows || piece.column() < 0 || piece.column() >= columns) {
                    issues.add("Piece assigned outside the grid: " + piece.pieceId());
                }
                int pixels = Core.countNonZero(piece.mask());
                if (pixels == 0) {
                    throw new IllegalArgumentException("Cannot validate an empty piece mask: " + piece.pieceId());
                }
                areas[checks.size()] = pixels;
                Rect inside = intersection(piece.bounds(), board);
                int insidePixels = countWithin(piece, inside);
                double outside = 1 - insidePixels / (double) pixels;
                double occupied = overlap(piece, foreground, board, inside) / (double) pixels;
                checks.add(new PlacementCheck(piece.pieceId(), piece.row(), piece.column(), occupied, outside));
                if (outside > MAXIMUM_OUTSIDE) {
                    issues.add("Piece spills outside the board: " + piece.pieceId());
                }
                if (occupied > MAXIMUM_OVERLAP) {
                    issues.add("Piece overlaps observed occupied pixels: " + piece.pieceId());
                }
            }
            for (int first = 0; first < placed.size(); first++) {
                PlacedMask a = placed.get(first);
                for (int second = first + 1; second < placed.size(); second++) {
                    PlacedMask b = placed.get(second);
                    Rect shared = intersection(a.bounds(), b.bounds());
                    double overlap = shared.empty() ? 0 : overlap(a, b.mask(), b.bounds(), shared)
                            / (double) Math.min(areas[first], areas[second]);
                    if (overlap > MAXIMUM_OVERLAP) {
                        issues.add("Suggested pieces overlap: " + a.pieceId() + " and " + b.pieceId());
                    }
                    if (Math.abs((long) a.row() - b.row()) + Math.abs((long) a.column() - b.column()) == 1) {
                        Rect seam = seam(a, b, cellWidth, cellHeight);
                        double support = Math.min(support(a, b, seam, contactDistance),
                                support(b, a, seam, contactDistance));
                        boolean consistent = overlap <= MAXIMUM_OVERLAP && support >= MINIMUM_SUPPORT;
                        neighbors.add(new NeighborCheck(a.pieceId(), b.pieceId(), overlap, support, consistent));
                        if (support < MINIMUM_SUPPORT) {
                            issues.add("Neighbor seam lacks silhouette support: "
                                    + a.pieceId() + " and " + b.pieceId());
                        }
                    }
                }
            }
        } finally {
            foreground.release();
        }
        Status status = !issues.isEmpty() ? Status.INCONSISTENT
                : neighbors.isEmpty() ? Status.UNVERIFIED : Status.CONSISTENT;
        String note = "Post-assembly geometry screen: " + status + "; " + checks.size() + " placements, "
                + neighbors.size() + " neighboring pairs, " + issues.size() + " issues. "
                + "Tolerances are heuristic; consistency is not proof of correct piece identity or artwork fit. "
                + "Only suggested-neighbor seams are checked; fixed pieces constrain occupied-pixel overlap. "
                + "Completion and independent geometric support are separate.";
        return new AssemblyValidation(status, tolerances, checks, neighbors, issues, note);
    }

    /** Returns an owned, binary mask; close it after validation. Rotation follows OpenCV's convention. */
    public static PlacedMask place(String id, int row, int column, Mat canonicalMask, double scale,
            double degrees, double targetX, double targetY, boolean flipped) {
        if (canonicalMask.empty() || canonicalMask.type() != CvType.CV_8UC1
                || !Double.isFinite(scale) || scale <= 0 || !Double.isFinite(degrees)
                || !Double.isFinite(targetX) || !Double.isFinite(targetY)) {
            throw new IllegalArgumentException("Placement requires a mask and a finite, positive-scale pose.");
        }
        double angle = Math.toRadians(degrees);
        int width = dimension(scale * (Math.abs(Math.cos(angle)) * canonicalMask.cols()
                + Math.abs(Math.sin(angle)) * canonicalMask.rows()) + 2);
        int height = dimension(scale * (Math.abs(Math.sin(angle)) * canonicalMask.cols()
                + Math.abs(Math.cos(angle)) * canonicalMask.rows()) + 2);
        Mat transform = Imgproc.getRotationMatrix2D(
                new Point(canonicalMask.cols() / 2.0, canonicalMask.rows() / 2.0), degrees, scale);
        Mat input = new Mat();
        Mat result = new Mat();
        try {
            Imgproc.threshold(canonicalMask, input, 127, 255, Imgproc.THRESH_BINARY);
            if (flipped) {
                Core.flip(input, input, 1);
            }
            transform.put(0, 2, transform.get(0, 2)[0] + width / 2.0 - canonicalMask.cols() / 2.0);
            transform.put(1, 2, transform.get(1, 2)[0] + height / 2.0 - canonicalMask.rows() / 2.0);
            Imgproc.warpAffine(input, result, transform, new Size(width, height),
                    Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, new Scalar(0));
            PlacedMask placed = new PlacedMask(id, row, column,
                    new Rect((int) Math.floor(targetX - width / 2.0),
                            (int) Math.floor(targetY - height / 2.0), width, height), result);
            result = null;
            return placed;
        } finally {
            transform.release();
            input.release();
            if (result != null) {
                result.release();
            }
        }
    }

    private static int dimension(double size) {
        if (!Double.isFinite(size) || size < 1 || size > 32768) {
            throw new IllegalArgumentException("Placed-mask dimensions exceed the supported 32768-pixel limit.");
        }
        return (int) Math.ceil(size);
    }

    private static Rect seam(PlacedMask a, PlacedMask b, double width, double height) {
        if (a.row() == b.row()) {
            return new Rect((int) Math.floor((Math.min(a.column(), b.column()) + 0.65) * width),
                    (int) Math.floor((a.row() + 0.15) * height),
                    Math.max(1, (int) Math.ceil(0.7 * width)),
                    Math.max(1, (int) Math.ceil(0.7 * height)));
        }
        return new Rect((int) Math.floor((a.column() + 0.15) * width),
                (int) Math.floor((Math.min(a.row(), b.row()) + 0.65) * height),
                Math.max(1, (int) Math.ceil(0.7 * width)),
                Math.max(1, (int) Math.ceil(0.7 * height)));
    }

    private static double support(PlacedMask a, PlacedMask b, Rect seam, int distance) {
        Mat eroded = new Mat();
        Mat edge = new Mat();
        Mat edgeInSeam = Mat.zeros(seam.height, seam.width, CvType.CV_8UC1);
        Mat neighborInSeam = Mat.zeros(seam.height, seam.width, CvType.CV_8UC1);
        Mat nearNeighbor = new Mat();
        Mat supported = new Mat();
        Mat kernel = Imgproc.getStructuringElement(
                Imgproc.MORPH_ELLIPSE, new Size(distance * 2 + 1, distance * 2 + 1));
        Mat erosionKernel = new Mat();
        try {
            Imgproc.erode(a.mask(), eroded, erosionKernel, new Point(-1, -1), 1,
                    Core.BORDER_CONSTANT, new Scalar(0));
            Core.subtract(a.mask(), eroded, edge);
            copyIntersection(edge, a.bounds(), edgeInSeam, seam);
            copyIntersection(b.mask(), b.bounds(), neighborInSeam, seam);
            int edgePixels = Core.countNonZero(edgeInSeam);
            if (edgePixels == 0) {
                return 0;
            }
            Imgproc.dilate(neighborInSeam, nearNeighbor, kernel);
            Core.bitwise_and(edgeInSeam, nearNeighbor, supported);
            return Core.countNonZero(supported) / (double) edgePixels;
        } finally {
            eroded.release();
            edge.release();
            edgeInSeam.release();
            neighborInSeam.release();
            nearNeighbor.release();
            supported.release();
            kernel.release();
            erosionKernel.release();
        }
    }

    private static int countWithin(PlacedMask piece, Rect area) {
        if (area.empty()) {
            return 0;
        }
        Mat view = piece.mask().submat(relative(area, piece.bounds()));
        try {
            return Core.countNonZero(view);
        } finally {
            view.release();
        }
    }

    private static int overlap(PlacedMask piece, Mat other, Rect otherBounds, Rect shared) {
        if (shared.empty()) {
            return 0;
        }
        Mat a = piece.mask().submat(relative(shared, piece.bounds()));
        Mat b = other.submat(relative(shared, otherBounds));
        Mat intersection = new Mat();
        try {
            Core.bitwise_and(a, b, intersection);
            return Core.countNonZero(intersection);
        } finally {
            a.release();
            b.release();
            intersection.release();
        }
    }

    private static void copyIntersection(Mat source, Rect sourceBounds, Mat target, Rect targetBounds) {
        Rect shared = intersection(sourceBounds, targetBounds);
        if (!shared.empty()) {
            Mat from = source.submat(relative(shared, sourceBounds));
            Mat to = target.submat(relative(shared, targetBounds));
            try {
                from.copyTo(to);
            } finally {
                from.release();
                to.release();
            }
        }
    }

    private static Rect intersection(Rect a, Rect b) {
        int x = Math.max(a.x, b.x);
        int y = Math.max(a.y, b.y);
        return new Rect(x, y, Math.max(0, Math.min(a.x + a.width, b.x + b.width) - x),
                Math.max(0, Math.min(a.y + a.height, b.y + b.height) - y));
    }

    private static Rect relative(Rect area, Rect origin) {
        return new Rect(area.x - origin.x, area.y - origin.y, area.width, area.height);
    }

    /** Coordinates use board pixels; the mask is borrowed by validate, and close releases it. */
    public record PlacedMask(String pieceId, int row, int column, Rect bounds, Mat mask) implements AutoCloseable {
        public PlacedMask {
            if (pieceId == null || pieceId.isBlank() || mask == null || mask.empty()
                    || mask.type() != CvType.CV_8UC1 || bounds == null
                    || bounds.width != mask.cols() || bounds.height != mask.rows()) {
                throw new IllegalArgumentException("A placed silhouette requires an ID, binary mask and matching bounds.");
            }
        }

        @Override
        public void close() {
            mask.release();
        }
    }
}
