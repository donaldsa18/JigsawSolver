package com.jigsaw.solver.image.internal.detection;

import java.util.List;
import java.util.Optional;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;

/**
 * Photo-space loose-piece outlines using locally adaptive warm-table thresholding.
 * The global warm-table suitability check still applies, and the local estimate assumes
 * enough warm tabletop is visible near the pieces.
 */
public final class LocalTablePieceDetector {
    private LocalTablePieceDetector() {
    }

    /**
     * Detects outlines without a reference exclusion.
     *
     * @see #detect(Mat, Point[], Point[], LoosePieceDetectionPipeline.PieceSizeEstimate, Point[])
     */
    public static Optional<List<MatOfPoint>> detect(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        return detect(photo, region, board, size, null);
    }

    /**
     * Detects outlines in a BGR photo. Region and board are photo-coordinate polygons; board must
     * have four ordered corners. Size is estimated in photo pixels. The optional reference polygon
     * is excluded from tabletop sampling and returned outlines. Small groups on the board may
     * still be returned, as in the underlying slicer.
     *
     * <p>An empty optional means the method was unsuitable, not that no pieces were found;
     * a present empty list is a valid detection result. The caller retains ownership of the input
     * photo and must release every returned {@link MatOfPoint}.
     */
    public static Optional<List<MatOfPoint>> detect(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return GrabCutPieceSlicer.sliceLocalTable(photo, region, board, size, referenceExclusion);
    }

    /**
     * Detects outside-board outlines without a reference exclusion.
     *
     * @see #detectOutside(Mat, Point[], Point[], LoosePieceDetectionPipeline.PieceSizeEstimate, Point[])
     */
    public static Optional<List<MatOfPoint>> detectOutside(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        return detectOutside(photo, region, board, size, null);
    }

    /**
     * Like {@link #detect(Mat, Point[], Point[], LoosePieceDetectionPipeline.PieceSizeEstimate, Point[])},
     * but omits the on-board pass and rejects any refined outline intersecting the board, rather than clipping it.
     * A present empty list is a successful detection with no outside pieces, not an unsuitable result.
     * The caller must release every returned outline.
     */
    public static Optional<List<MatOfPoint>> detectOutside(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return GrabCutPieceSlicer.sliceLocalTableOutside(photo, region, board, size, referenceExclusion);
    }
}
