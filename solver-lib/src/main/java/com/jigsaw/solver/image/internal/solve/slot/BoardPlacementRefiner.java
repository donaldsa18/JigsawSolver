package com.jigsaw.solver.image.internal.solve.slot;

import com.jigsaw.solver.image.internal.board.BoardGridSlots;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.geometry.PieceGeometrySupport;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.solve.BoardSlotMatch;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class BoardPlacementRefiner {
    private static final double MAXIMUM_OVERLAP = 0.01;
    private static final double MAXIMUM_GRID_OFFSET = 0.25;
    private static final int MAXIMUM_FIT_CANDIDATES = 12;

    private BoardPlacementRefiner() {
    }

    public static Result refine(
            int width, int height, int columns, int rows,
            List<BoardPieceTracer.BoundaryTrace> originalGaps,
            Mat foreground,
            List<BoardPieceTracer.BoundaryTrace> slots,
            AnnotationData.EstimatedPieceSize boardSize,
            AnnotationData.EstimatedPieceSize workspaceSize,
            List<PieceCandidate> candidates, Map<String, Mat> canonicalPieces,
            List<BoardSlotMatch> matches) throws IOException {
        return refine(width, height, columns, rows, originalGaps, foreground, slots, boardSize, workspaceSize,
                candidates, canonicalPieces, matches, false);
    }

    public static Result refine(
            int width, int height, int columns, int rows,
            List<BoardPieceTracer.BoundaryTrace> originalGaps,
            Mat foreground,
            List<BoardPieceTracer.BoundaryTrace> slots,
            AnnotationData.EstimatedPieceSize boardSize,
            AnnotationData.EstimatedPieceSize workspaceSize,
            List<PieceCandidate> candidates, Map<String, Mat> canonicalPieces,
            List<BoardSlotMatch> matches, boolean synthetic) throws IOException {
        double typicalWorkspaceSize = workspaceSize != null
                ? Math.max(workspaceSize.width(), workspaceSize.height())
                : candidates.stream().mapToInt(candidate ->
                        Math.max(candidate.pixelBounds().width, candidate.pixelBounds().height))
                        .sorted().skip(candidates.size() / 2).findFirst().orElse(0);
        if (boardSize == null || typicalWorkspaceSize <= 0) {
            throw new IOException("Cannot check placements without valid board and workspace piece sizes.");
        }
        if (foreground == null) {
            throw new IOException("Cannot fit placements without a completed-puzzle mask.");
        }
        Map<String, PieceCandidate> candidatesById = new HashMap<>();
        candidates.forEach(candidate -> candidatesById.put(candidate.piece().id(), candidate));
        Map<BoardSlotMatch, BoardSlotMatch> refined = new LinkedHashMap<>();
        Set<String> originallyAssigned = new HashSet<>();
        matches.stream().filter(BoardSlotMatch::globallyAssigned)
                .forEach(match -> originallyAssigned.add(match.slotId()));
        Set<String> placedSlots = new HashSet<>();
        Set<String> placedPieces = new HashSet<>();
        Set<BoardSlotMatch> failed = new HashSet<>();
        Map<String, Integer> consideredPerSlot = new HashMap<>();
        List<BoardSlotMatch> shortlist = new ArrayList<>();
        matches.stream().filter(BoardSlotMatch::eligible)
                .sorted(Comparator.comparing(BoardSlotMatch::slotId)
                        .thenComparingInt(BoardSlotMatch::rank)
                        .thenComparing(BoardSlotMatch::pieceId))
                .forEach(match -> {
                    int count = consideredPerSlot.merge(match.slotId(), 1, Integer::sum);
                    if (count <= MAXIMUM_FIT_CANDIDATES || match.globallyAssigned()) {
                        shortlist.add(match);
                    }
                });
        Mat solvedEdges = null;
        try (BoardGridSlots.GapMask gapMask = BoardGridSlots.mask(width, height, originalGaps, foreground)) {
            solvedEdges = BoardGridSlots.edgeBand(gapMask, foreground);
            while (true) {
                List<BoardSlotMatch> remaining = shortlist.stream()
                        .filter(match -> !placedSlots.contains(match.slotId())
                                && !placedPieces.contains(match.pieceId()) && !failed.contains(match))
                        .toList();
                List<BoardSlotMatch> assigned =
                        BoardSlotMatcher.assignedCandidates(remaining).stream()
                                .sorted(Comparator.comparing(BoardSlotMatch::slotId))
                                .toList();
                if (assigned.isEmpty()) {
                    break;
                }
                for (BoardSlotMatch match : assigned) {
                    int slotIndex = Integer.parseInt(match.slotId().substring("slot-".length())) - 1;
                    Rect bounds = slots.get(slotIndex).bounds();
                    double pitchX = (double) width / columns;
                    double pitchY = (double) height / rows;
                    int column = Math.min(columns - 1, (int) ((bounds.x + bounds.width / 2.0) / pitchX));
                    int row = Math.min(rows - 1, (int) ((bounds.y + bounds.height / 2.0) / pitchY));
                    double centerX = (column + 0.5) * pitchX * gapMask.scaleX();
                    double centerY = (row + 0.5) * pitchY * gapMask.scaleY();
                    PieceCandidate candidate = candidatesById.get(match.pieceId());
                    if (candidate == null) {
                        throw new IOException("Cannot locate suggested piece " + match.pieceId() + ".");
                    }
                    Mat canonical = canonicalPieces.get(match.pieceId());
                    try (PieceMask piece = pieceMask(candidate, canonical)) {
                        if (match.flipped()) {
                            Core.flip(piece.mask(), piece.mask(), 1);
                        }
                        Placement placement = findPlacement(gapMask.pixels(), solvedEdges, piece, match.rotationDegrees(),
                                Math.max(boardSize.width(), boardSize.height()), typicalWorkspaceSize,
                                (gapMask.scaleX() + gapMask.scaleY()) / 2,
                                centerX, centerY, pitchX * gapMask.scaleX(), pitchY * gapMask.scaleY(),
                                synthetic && canonical != null);
                        if (placement == null) {
                            failed.add(match);
                            continue;
                        }
                        try {
                            Mat region = gapMask.pixels().submat(
                                    new Rect(placement.x(), placement.y(),
                                            placement.mask().cols(), placement.mask().rows()));
                            try {
                                region.setTo(new Scalar(0), placement.mask());
                            } finally {
                                region.release();
                            }
                            refined.put(match, copy(match, true,
                                    (placement.x() + placement.mask().cols() / 2.0) / gapMask.scaleX(),
                                    (placement.y() + placement.mask().rows() / 2.0) / gapMask.scaleY(),
                                    placement.rotation()));
                            placedSlots.add(match.slotId());
                            placedPieces.add(match.pieceId());
                        } finally {
                            placement.mask().release();
                        }
                    }
                }
            }
        } finally {
            if (solvedEdges != null) {
                solvedEdges.release();
            }
        }
        List<BoardSlotMatch> result = new ArrayList<>(matches.size());
        for (BoardSlotMatch match : matches) {
            result.add(refined.getOrDefault(match, copy(match, false, null, null, match.rotationDegrees())));
        }
        int rejected = (int) originallyAssigned.stream().filter(slot -> !placedSlots.contains(slot)).count();
        return new Result(List.copyOf(result), rejected, List.copyOf(refined.values()));
    }

    private static BoardSlotMatch copy(
            BoardSlotMatch match, boolean assigned, Double x, Double y, double rotation) {
        return new BoardSlotMatch(
                match.slotId(), match.pieceId(), rotation, match.shapeOverlap(), match.outsideSlotFraction(),
                match.colorSimilarity(), match.score(), match.rank(), match.slotMargin(), assigned, x, y,
                match.flipped(), match.eligible());
    }

    private static PieceMask pieceMask(PieceCandidate candidate, Mat canonical) throws IOException {
        Mat mask = new Mat();
        MatOfPoint nonzero = new MatOfPoint();
        try {
            double sourceFactor = 1;
            if (canonical != null) {
                Core.extractChannel(canonical, mask, 3);
                Imgproc.threshold(mask, mask, 8, 1, Imgproc.THRESH_BINARY);
                Core.findNonZero(mask, nonzero);
                if (nonzero.empty()) {
                    throw new IOException("Cannot fit a piece with an empty cutout: " + candidate.piece().id());
                }
                int area = Core.countNonZero(mask);
                sourceFactor = PieceGeometrySupport.sourceScale(candidate, area);
                Mat crop = mask.submat(Imgproc.boundingRect(nonzero));
                try {
                    Mat content = crop.clone();
                    return new PieceMask(content, sourceFactor);
                } finally {
                    crop.release();
                }
            }
            Rect bounds = candidate.pixelBounds();
            mask.create(bounds.height, bounds.width, CvType.CV_8UC1);
            mask.setTo(new Scalar(0));
            Point[] points = candidate.contour().toArray();
            for (Point point : points) {
                point.x -= bounds.x;
                point.y -= bounds.y;
            }
            MatOfPoint contour = new MatOfPoint(points);
            try {
                Imgproc.fillPoly(mask, List.of(contour), new Scalar(1));
            } finally {
                contour.release();
            }
            if (Core.countNonZero(mask) == 0) {
                throw new IOException("Cannot fit a piece with an empty silhouette: " + candidate.piece().id());
            }
            return new PieceMask(mask.clone(), sourceFactor);
        } finally {
            mask.release();
            nonzero.release();
        }
    }

    private static Placement findPlacement(
            Mat available, Mat contact, PieceMask piece, double initialRotation, double boardSize, double workspaceSize,
            double analysisScale, double centerX, double centerY, double pitchX, double pitchY,
            boolean exactBoardScale) throws IOException {
        Placement best = null;
        // Generated cutouts and the board share their original pixel scale.
        Point[] silhouette = exactBoardScale ? null : PieceGeometrySupport.silhouette(piece.mask());
        try {
            for (int offset = -15; offset <= 15; offset += exactBoardScale ? 1 : 5) {
                double rotation = Math.floorMod((int) Math.round(initialRotation) + offset, 360);
                double scale = (exactBoardScale ? 1 : PieceGeometrySupport.destinationScale(
                        silhouette, piece.sourceFactor(), boardSize, workspaceSize, rotation, false)) * analysisScale;
                Mat resized = new Mat();
                Mat rotated = new Mat();
                Mat transform = null;
                try {
                    int pieceWidth = Math.max(1, (int) Math.round(piece.mask().cols() * scale));
                    int pieceHeight = Math.max(1, (int) Math.round(piece.mask().rows() * scale));
                    Imgproc.resize(piece.mask(), resized, new Size(pieceWidth, pieceHeight),
                            0, 0, Imgproc.INTER_NEAREST);
                    double radians = Math.toRadians(rotation);
                    int rotatedWidth = (int) Math.ceil(Math.abs(pieceWidth * Math.cos(radians))
                            + Math.abs(pieceHeight * Math.sin(radians))) + 2;
                    int rotatedHeight = (int) Math.ceil(Math.abs(pieceWidth * Math.sin(radians))
                            + Math.abs(pieceHeight * Math.cos(radians))) + 2;
                    transform = Imgproc.getRotationMatrix2D(
                            new Point(pieceWidth / 2.0, pieceHeight / 2.0), rotation, 1);
                    transform.put(0, 2, transform.get(0, 2)[0] + (rotatedWidth - pieceWidth) / 2.0);
                    transform.put(1, 2, transform.get(1, 2)[0] + (rotatedHeight - pieceHeight) / 2.0);
                    Imgproc.warpAffine(resized, rotated, transform, new Size(rotatedWidth, rotatedHeight),
                            Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, new Scalar(0));
                    Placement candidate = search(available, contact, rotated, rotation, offset,
                            centerX, centerY, pitchX, pitchY);
                    if (candidate != null && (best == null || candidate.score() > best.score())) {
                        if (best != null) {
                            best.mask().release();
                        }
                        best = candidate;
                    } else if (candidate != null) {
                        candidate.mask().release();
                    }
                } finally {
                    resized.release();
                    rotated.release();
                    if (transform != null) {
                        transform.release();
                    }
                }
            }
            return best;
        } catch (RuntimeException | Error exception) {
            if (best != null) {
                best.mask().release();
            }
            throw exception;
        }
    }

    private static Placement search(
            Mat available, Mat contact, Mat mask, double rotation, int angleOffset,
            double centerX, double centerY, double pitchX, double pitchY) {
        int area = Core.countNonZero(mask);
        int minX = Math.max(0, (int) Math.ceil(centerX - pitchX * MAXIMUM_GRID_OFFSET - mask.cols() / 2.0));
        int maxX = Math.min(available.cols() - mask.cols(),
                (int) Math.floor(centerX + pitchX * MAXIMUM_GRID_OFFSET - mask.cols() / 2.0));
        int minY = Math.max(0, (int) Math.ceil(centerY - pitchY * MAXIMUM_GRID_OFFSET - mask.rows() / 2.0));
        int maxY = Math.min(available.rows() - mask.rows(),
                (int) Math.floor(centerY + pitchY * MAXIMUM_GRID_OFFSET - mask.rows() / 2.0));
        if (area == 0 || minX > maxX || minY > maxY) {
            return null;
        }
        Rect bounds = new Rect(minX, minY, maxX - minX + mask.cols(), maxY - minY + mask.rows());
        Mat region = available.submat(bounds);
        Mat contactRegion = contact.submat(bounds);
        Mat intersection = new Mat();
        Mat touching = new Mat();
        try {
            Imgproc.matchTemplate(region, mask, intersection, Imgproc.TM_CCORR);
            Imgproc.matchTemplate(contactRegion, mask, touching, Imgproc.TM_CCORR);
            float[] intersections = new float[(int) intersection.total()];
            float[] contacts = new float[(int) touching.total()];
            intersection.get(0, 0, intersections);
            touching.get(0, 0, contacts);
            double bestScore = Double.NEGATIVE_INFINITY;
            int bestX = 0;
            int bestY = 0;
            for (int y = 0; y < intersection.rows(); y++) {
                for (int x = 0; x < intersection.cols(); x++) {
                    int index = y * intersection.cols() + x;
                    if (area - intersections[index] > area * MAXIMUM_OVERLAP + 0.01
                            || contacts[index] < Math.max(1, Math.ceil(Math.sqrt(area) * 0.05)) - 0.01) {
                        continue;
                    }
                    double dx = (minX + x + mask.cols() / 2.0 - centerX) / pitchX;
                    double dy = (minY + y + mask.rows() / 2.0 - centerY) / pitchY;
                    double score = contacts[index] / area - 0.02 * Math.hypot(dx, dy)
                            - 0.0005 * Math.abs(angleOffset);
                    if (score > bestScore) {
                        bestScore = score;
                        bestX = minX + x;
                        bestY = minY + y;
                    }
                }
            }
            return bestScore == Double.NEGATIVE_INFINITY
                    ? null : new Placement(bestX, bestY, rotation, bestScore, mask.clone());
        } finally {
            region.release();
            contactRegion.release();
            intersection.release();
            touching.release();
        }
    }

    public record Result(List<BoardSlotMatch> matches, int rejected,
            List<BoardSlotMatch> suggestions) {
    }

    private record PieceMask(Mat mask, double sourceFactor) implements AutoCloseable {
        @Override
        public void close() {
            mask.release();
        }
    }

    private record Placement(int x, int y, double rotation, double score, Mat mask) {
    }
}
