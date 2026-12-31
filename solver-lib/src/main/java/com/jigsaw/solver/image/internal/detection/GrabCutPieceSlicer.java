package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.stream.IntStream;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfInt;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.RotatedRect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

/**
 * Cuts loose pieces out of a full-resolution photo of a warm-coloured (wooden) table: a table-colour first pass,
 * splitting of touching pieces, then GrabCut, edge snapping and contour smoothing for each piece.
 */
public final class GrabCutPieceSlicer {
    private static final int MINIMUM_PIECE_SIZE = 40;
    // Several full-frame native matrices are live during segmentation.
    private static final double MAXIMUM_UPSCALE = 3;
    private static final double MAXIMUM_UPSCALED_PIXELS = 24_000_000;
    // how clearly a patch must differ from the piece, and how strong the new edge be, before it is cut off as shade
    private static final double MINIMUM_CHROMA_STEP = 6;
    private static final double MINIMUM_CUT_EDGE = 45;
    private static final int HISTOGRAM_BINS = 100;
    private static final double HISTOGRAM_START = 0.15;
    private static final double HISTOGRAM_END = 0.65;
    // The histogram and its dominance checks already reject weak or non-warm backgrounds.
    private static final double MINIMUM_TABLE_WARMTH = HISTOGRAM_START;
    private static final Scalar ON = new Scalar(255);
    private static final Scalar OFF = new Scalar(0);

    private final Mat photo;
    private final double pieceWidth;
    private final double pieceHeight;
    private final double pieceArea;
    // the tuned pixel radii are for pieces about 200x175
    private final double unit;
    private double table;

    GrabCutPieceSlicer(Mat photo, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        this.photo = photo;
        pieceWidth = size.width();
        pieceHeight = size.height();
        pieceArea = 0.55 * pieceWidth * pieceHeight;
        unit = Math.sqrt(pieceWidth * pieceHeight / (200.0 * 175));
    }

    /**
     * Returns the outlines of the pieces inside {@code region}, in photo coordinates, or empty when this method
     * does not suit the photo (table not warm-coloured, piece size unavailable, or the crop is too large to
     * upscale). Small pieces are processed in an enlarged crop with a bounded pixel count; outlines are mapped back.
     * Inside {@code board} only small groups are considered, so the assembled puzzle is left alone.
     */
    public static Optional<List<MatOfPoint>> slice(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size) {
        return slice(photo, region, board, size, null);
    }

    public static Optional<List<MatOfPoint>> slice(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return slice(photo, region, board, size, referenceExclusion, false, true, true);
    }

    public static Optional<List<MatOfPoint>> sliceOutsideBoard(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return slice(photo, region, board, size, referenceExclusion, false, false, true);
    }

    /** Returns caller-owned photo-space board contours, or empty when warm-table slicing is unsuitable. */
    public static Optional<List<MatOfPoint>> sliceOnBoard(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return slice(photo, region, board, size, referenceExclusion, false, true, false);
    }

    static Optional<List<MatOfPoint>> sliceLocalTable(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return slice(photo, region, board, size, referenceExclusion, true, true, true);
    }

    static Optional<List<MatOfPoint>> sliceLocalTableOutside(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion) {
        return slice(photo, region, board, size, referenceExclusion, true, false, true);
    }

    private static Optional<List<MatOfPoint>> slice(
            Mat photo, Point[] region, Point[] board, LoosePieceDetectionPipeline.PieceSizeEstimate size,
            Point[] referenceExclusion, boolean localTable, boolean includeBoard, boolean includeOutside) {
        if (size == null || Math.min(size.width(), size.height()) <= 0) {
            return Optional.empty();
        }
        if (Math.min(size.width(), size.height()) >= MINIMUM_PIECE_SIZE) {
            return new GrabCutPieceSlicer(photo, size).slice(region, board, referenceExclusion, localTable,
                    includeBoard, includeOutside);
        }

        MatOfPoint regionContour = new MatOfPoint(region);
        Rect bounds = Imgproc.boundingRect(regionContour);
        regionContour.release();
        bounds = clip(bounds.x, bounds.y, bounds.x + bounds.width, bounds.y + bounds.height,
                photo.cols(), photo.rows());
        if (bounds.width <= 0 || bounds.height <= 0) {
            return Optional.empty();
        }
        double scale = Math.min(MAXIMUM_UPSCALE, Math.min(
                (double) MINIMUM_PIECE_SIZE / Math.min(size.width(), size.height()),
                Math.sqrt(MAXIMUM_UPSCALED_PIXELS / ((double) bounds.width * bounds.height))));
        if (scale <= 1) {
            return Optional.empty();
        }
        int width = (int) Math.floor(bounds.width * scale);
        int height = (int) Math.floor(bounds.height * scale);
        double sx = (double) width / bounds.width;
        double sy = (double) height / bounds.height;
        Mat crop = photo.submat(bounds);
        Mat enlarged = new Mat();
        try {
            Imgproc.resize(crop, enlarged, new Size(width, height), 0, 0, Imgproc.INTER_LINEAR);
            Point[] scaledRegion = scalePoints(region, bounds, sx, sy);
            Point[] scaledBoard = scalePoints(board, bounds, sx, sy);
            LoosePieceDetectionPipeline.PieceSizeEstimate scaledSize = new LoosePieceDetectionPipeline.PieceSizeEstimate(
                    (int) Math.round(size.width() * sx), (int) Math.round(size.height() * sy));
            Optional<List<MatOfPoint>> result = new GrabCutPieceSlicer(enlarged, scaledSize)
                    .slice(scaledRegion, scaledBoard, referenceExclusion == null
                            ? null
                            : scalePoints(referenceExclusion, bounds, sx, sy), localTable, includeBoard,
                            includeOutside);
            if (result.isEmpty()) {
                return Optional.empty();
            }
            List<MatOfPoint> mapped = new ArrayList<>();
            try {
                for (MatOfPoint outline : result.get()) {
                    Point[] points = outline.toArray();
                    for (Point point : points) {
                        point.x = point.x / sx + bounds.x;
                        point.y = point.y / sy + bounds.y;
                    }
                    MatOfPoint mappedOutline = new MatOfPoint(points);
                    try {
                        if (includeBoard || !overlapsPolygon(mappedOutline, board)) {
                            mapped.add(mappedOutline);
                            mappedOutline = null;
                        }
                    } finally {
                        if (mappedOutline != null) {
                            mappedOutline.release();
                        }
                    }
                }
                return Optional.of(mapped);
            } catch (RuntimeException | Error exception) {
                mapped.forEach(MatOfPoint::release);
                throw exception;
            } finally {
                result.get().forEach(MatOfPoint::release);
            }
        } finally {
            crop.release();
            enlarged.release();
        }
    }

    private static Point[] scalePoints(Point[] points, Rect origin, double sx, double sy) {
        return Arrays.stream(points)
                .map(point -> new Point((point.x - origin.x) * sx, (point.y - origin.y) * sy))
                .toArray(Point[]::new);
    }

    private Optional<List<MatOfPoint>> slice(
            Point[] region, Point[] board, Point[] referenceExclusion, boolean localTable, boolean includeBoard,
            boolean includeOutside) {
        MatOfPoint regionContour = new MatOfPoint(region);
        Rect area = Imgproc.boundingRect(regionContour);
        regionContour.release();
        area = clip(area.x, area.y, area.x + area.width, area.y + area.height, photo.cols(), photo.rows());
        Mat image = photo.submat(area);
        Point[] localRegion = shift(region, area);
        Mat regionMask = polygonMask(image.size(), localRegion);
        Mat boardMask = polygonMask(image.size(), shift(board, area));
        Point[] localReference = referenceExclusion == null ? null : shift(referenceExclusion, area);
        Mat referenceMask = localReference == null ? null : polygonMask(image.size(), localReference);
        MatOfPoint2f referenceShape = localReference == null ? null : new MatOfPoint2f(localReference);
        Mat tableRegion = new Mat();
        Mat lab = new Mat();
        Mat warmth = null;
        Mat foreground = new Mat();
        Mat ridges = null;
        List<Mat> passes = new ArrayList<>();
        List<MatOfPoint> outlines = new ArrayList<>();
        try {
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            warmth = warmthFromLab(lab);
            ridges = ridgesFromLab(lab);
            lab.release();
            lab = null;
            Core.subtract(regionMask, boardMask, tableRegion);
            if (referenceMask != null) {
                Core.subtract(tableRegion, referenceMask, tableRegion);
            }
            table = tableWarmth(warmth, tableRegion);
            if (table < MINIMUM_TABLE_WARMTH) {
                return Optional.empty();
            }
            if (localTable) {
                localTableForeground(warmth, tableRegion, table, pieceWidth, pieceHeight, foreground);
            } else {
                Core.compare(warmth, new Scalar(0.6 * table), foreground, Core.CMP_LT);
            }
            Core.bitwise_and(foreground, regionMask, foreground);
            morphology(foreground, Imgproc.MORPH_OPEN, 3);
            // small only: larger holes are table enclosed by pieces
            fillHoles(foreground, 0.08 * pieceArea);
            if (referenceMask != null) {
                Core.subtract(foreground, referenceMask, foreground);
            }

            Mat outside = new Mat();
            passes.add(outside);
            Core.subtract(foreground, boardMask, outside);
            Perspective perspective = new Perspective(board, new Point(area.x, area.y));
            try {
                if (includeOutside) {
                    outlines.addAll(outlinesOf(image, warmth, outside, ridges, perspective, Double.MAX_VALUE));
                }
                if (includeBoard) {
                    Mat inside = new Mat();
                    passes.add(inside);
                    Core.bitwise_and(foreground, boardMask, inside);
                    outlines.addAll(outlinesOf(image, warmth, inside, ridges, perspective, 4));
                }
            } finally {
                perspective.release();
            }

            Point offset = new Point(area.x, area.y);
            List<MatOfPoint> translated = new ArrayList<>();
            try {
                for (MatOfPoint outline : outlines) {
                    if (isWithin(outline, localRegion)
                            && (includeBoard || !overlaps(outline, boardMask))
                            && (includeOutside || isCenteredWithin(outline, shift(board, area)))
                            && (referenceMask == null || (!overlaps(outline, referenceMask)
                                    && !isNarrowNearReference(outline, referenceShape)))) {
                        translated.add(translate(outline, offset));
                    }
                }
                return Optional.of(translated);
            } catch (RuntimeException | Error exception) {
                translated.forEach(MatOfPoint::release);
                throw exception;
            }
        } finally {
            outlines.forEach(MatOfPoint::release);
            image.release();
            regionMask.release();
            boardMask.release();
            if (referenceMask != null) {
                referenceMask.release();
            }
            if (referenceShape != null) {
                referenceShape.release();
            }
            tableRegion.release();
            if (lab != null) {
                lab.release();
            }
            if (warmth != null) {
                warmth.release();
            }
            foreground.release();
            if (ridges != null) {
                ridges.release();
            }
            passes.forEach(Mat::release);
        }
    }

    /** How much larger or smaller than at the board's centre things look elsewhere on the table. */
    private final class Perspective {
        private final Mat toBoard;
        private final Mat toPhoto;
        private final Point offset;
        private final double centre;

        Perspective(Point[] board, Point offset) {
            double width = Math.max(distance(board[0], board[1]), distance(board[3], board[2]));
            double height = Math.max(distance(board[0], board[3]), distance(board[1], board[2]));
            MatOfPoint2f source = new MatOfPoint2f(board);
            MatOfPoint2f target = new MatOfPoint2f(
                    new Point(0, 0), new Point(width, 0), new Point(width, height), new Point(0, height));
            toBoard = Imgproc.getPerspectiveTransform(source, target);
            toPhoto = Imgproc.getPerspectiveTransform(target, source);
            source.release();
            target.release();
            this.offset = offset;
            centre = areaAt(new Point(width / 2, height / 2));
        }

        private double areaAt(Point onBoard) {
            MatOfPoint2f square = new MatOfPoint2f(onBoard, new Point(onBoard.x + 10, onBoard.y),
                    new Point(onBoard.x, onBoard.y + 10));
            MatOfPoint2f mapped = new MatOfPoint2f();
            Core.perspectiveTransform(square, mapped, toPhoto);
            Point[] p = mapped.toArray();
            square.release();
            mapped.release();
            return Math.abs((p[1].x - p[0].x) * (p[2].y - p[0].y) - (p[1].y - p[0].y) * (p[2].x - p[0].x));
        }

        /** A slicer expecting the size that pieces have where {@code bounds} is. */
        GrabCutPieceSlicer at(Rect bounds) {
            MatOfPoint2f point = new MatOfPoint2f(new Point(
                    offset.x + bounds.x + bounds.width / 2.0, offset.y + bounds.y + bounds.height / 2.0));
            MatOfPoint2f mapped = new MatOfPoint2f();
            Core.perspectiveTransform(point, mapped, toBoard);
            double scale = Math.sqrt(areaAt(mapped.toArray()[0]) / centre);
            point.release();
            mapped.release();
            scale = Math.max(0.65, Math.min(1.6, scale));
            GrabCutPieceSlicer local = new GrabCutPieceSlicer(photo,
                    new LoosePieceDetectionPipeline.PieceSizeEstimate(
                            (int) Math.round(pieceWidth * scale), (int) Math.round(pieceHeight * scale)));
            local.table = table;
            return local;
        }

        void release() {
            toBoard.release();
            toPhoto.release();
        }
    }

    private static double distance(Point a, Point b) {
        return Math.hypot(a.x - b.x, a.y - b.y);
    }

    private List<MatOfPoint> outlinesOf(
            Mat image, Mat warmth, Mat foreground, Mat ridges, Perspective perspective, double maximumPieces) {
        List<Blob> pieces = new ArrayList<>();
        for (Blob blob : components(foreground, new Point(), 0.1 * pieceArea, 4)) {
            GrabCutPieceSlicer local = perspective.at(blob.bounds());
            if (blob.area() >= 0.3 * local.pieceArea && blob.area() <= maximumPieces * local.pieceArea) {
                pieces.addAll(local.split(blob, ridges, 0));
            } else {
                blob.mask().release();
            }
        }
        Mat allPieces = Mat.zeros(image.size(), CvType.CV_8UC1);
        AtomicReferenceArray<List<MatOfPoint>> results = new AtomicReferenceArray<>(pieces.size());
        try {
            pieces.forEach(piece -> paint(allPieces, piece));
            BoundedPieceWork.forEach(pieces.size(), index -> results.set(index,
                    perspective.at(pieces.get(index).bounds())
                            .refine(image, warmth, ridges, pieces.get(index), allPieces)));
            List<MatOfPoint> outlines = new ArrayList<>();
            for (int index = 0; index < results.length(); index++) {
                outlines.addAll(results.get(index));
            }
            return outlines;
        } catch (RuntimeException | Error exception) {
            for (int index = 0; index < results.length(); index++) {
                List<MatOfPoint> result = results.get(index);
                if (result != null) {
                    result.forEach(MatOfPoint::release);
                }
            }
            throw exception;
        } finally {
            allPieces.release();
            pieces.forEach(piece -> piece.mask().release());
        }
    }

    /** Splits an oversized blob by eroding it until it falls apart, then watershedding along the dark seams. */
    private List<Blob> split(Blob blob, Mat ridges, int depth) {
        if (blob.area() < 1.4 * pieceArea || depth > 8) {
            return List.of(blob);
        }
        int margin = 3;
        Rect bounds = blob.bounds();
        Rect roi = clip(bounds.x - margin, bounds.y - margin, bounds.x + bounds.width + margin,
                bounds.y + bounds.height + margin, ridges.cols(), ridges.rows());
        Mat mask = place(blob, roi);
        Mat roiRidges = ridges.submat(roi);
        Mat coreSource = mask.clone();
        Mat strongRidges = new Mat();
        Mat color = new Mat();
        List<Blob> cores = List.of();
        try {
            Core.compare(roiRidges, new Scalar(25), strongRidges, Core.CMP_GT);
            coreSource.setTo(OFF, strongRidges);
            Imgproc.cvtColor(roiRidges, color, Imgproc.COLOR_GRAY2BGR);
            List<Mat> large = List.of();
            // keep eroding past cuts that only shave off a tab: a pile often sheds one before it falls apart
            for (int radius = 3; radius < 46 && large.size() < 2; radius += 2) {
                cores.forEach(core -> core.mask().release());
                Mat eroded = erode(coreSource, radius);
                cores = components(eroded, new Point(), 0.06 * pieceArea, 4);
                eroded.release();
                if (cores.isEmpty()) {
                    break;
                }
                if (cores.size() >= 2) {
                    large = partition(mask, cores, color);
                }
            }
            if (large.size() < 2 && blob.area() >= 1.7 * pieceArea) {
                cores.forEach(core -> core.mask().release());
                cores = seeds(coreSource, (int) Math.round(blob.area() / pieceArea));
                if (cores.size() >= 2) {
                    large = partition(mask, cores, color);
                }
            }
            if (large.size() < 2) {
                return List.of(blob);
            }

            List<Blob> result = new ArrayList<>();
            for (Mat part : large) {
                for (Blob piece : components(part, new Point(roi.x, roi.y), 0.3 * pieceArea, 8)) {
                    result.addAll(split(piece, ridges, depth + 1));
                }
                part.release();
            }
            blob.mask().release();
            return result;
        } finally {
            mask.release();
            roiRidges.release();
            coreSource.release();
            strongRidges.release();
            color.release();
            cores.forEach(core -> core.mask().release());
        }
    }

    /** Watersheds the mask from the cores; returns the piece-sized parts, or nothing if there are not two. */
    private List<Mat> partition(Mat mask, List<Blob> cores, Mat color) {
        Mat markers = new Mat(mask.size(), CvType.CV_32SC1, new Scalar(0));
        Mat background = new Mat();
        try {
            for (int index = 0; index < cores.size(); index++) {
                Mat region = markers.submat(cores.get(index).bounds());
                region.setTo(new Scalar(index + 2), cores.get(index).mask());
                region.release();
            }
            Core.compare(mask, OFF, background, Core.CMP_EQ);
            markers.setTo(new Scalar(1), background);
            Imgproc.watershed(color, markers);

            List<Mat> parts = new ArrayList<>();
            for (int index = 0; index < cores.size(); index++) {
                Mat part = new Mat();
                Core.compare(markers, new Scalar(index + 2), part, Core.CMP_EQ);
                Core.bitwise_and(part, mask, part);
                parts.add(part);
            }
            List<Mat> large = new ArrayList<>(
                    parts.stream().filter(part -> Core.countNonZero(part) > 0.4 * pieceArea).toList());
            if (large.size() < 2) {
                parts.forEach(Mat::release);
                return List.of();
            }
            parts.stream().filter(part -> !large.contains(part)).forEach(fragment -> {
                merge(fragment, large);
                fragment.release();
            });
            return large;
        } finally {
            markers.release();
            background.release();
        }
    }

    /** Well-spaced points deepest inside the blob, one for each piece its area suggests. */
    private List<Blob> seeds(Mat mask, int count) {
        double side = Math.min(pieceWidth, pieceHeight);
        Mat distance = new Mat();
        Mat seeds = Mat.zeros(mask.size(), CvType.CV_8UC1);
        try {
            Imgproc.distanceTransform(mask, distance, Imgproc.DIST_L2, 5);
            for (int index = 0; index < count; index++) {
                Core.MinMaxLocResult deepest = Core.minMaxLoc(distance);
                if (deepest.maxVal < 0.15 * side) {
                    break;
                }
                Imgproc.circle(seeds, deepest.maxLoc, (int) (0.1 * side), ON, Imgproc.FILLED);
                Imgproc.circle(distance, deepest.maxLoc, (int) (0.65 * side), OFF, Imgproc.FILLED);
            }
            return components(seeds, new Point(), 1, 8);
        } finally {
            distance.release();
            seeds.release();
        }
    }

    /** Gives a fragment back to the part it touches most. */
    private void merge(Mat fragment, List<Mat> parts) {
        Mat ring = dilate(fragment, 3);
        Mat overlap = new Mat();
        Mat target = parts.stream()
                .max(Comparator.comparingInt(part -> {
                    Core.bitwise_and(ring, part, overlap);
                    return Core.countNonZero(overlap);
                }))
                .orElseThrow();
        Core.bitwise_or(target, fragment, target);
        morphology(target, Imgproc.MORPH_CLOSE, 2);
        ring.release();
        overlap.release();
    }

    private List<MatOfPoint> refine(Mat image, Mat warmth, Mat ridges, Blob piece, Mat allPieces) {
        int margin = radius(60);
        Rect bounds = piece.bounds();
        Rect roi = clip(bounds.x - margin, bounds.y - margin, bounds.x + bounds.width + margin,
                bounds.y + bounds.height + margin, image.cols(), image.rows());
        List<Mat> mats = new ArrayList<>();
        try {
            Mat colors = track(mats, image.submat(roi));
            Mat roiWarmth = track(mats, warmth.submat(roi));
            Mat mask = track(mats, place(piece, roi));
            Mat all = track(mats, allPieces.submat(roi));
            Mat others = track(mats, new Mat());
            Core.subtract(all, mask, others);
            // this slicer is local to the piece, so this does not affect the others
            double pieceTable = tableAround(roiWarmth, all, table);

            Mat labels = track(mats, grabCutLabels(roiWarmth, mask, others, pieceTable));
            Mat seeds = track(mats, new Mat());
            Core.compare(labels, new Scalar(Imgproc.GC_FGD), seeds, Core.CMP_EQ);
            Mat background = track(mats, new Mat());
            Core.inRange(labels, new Scalar(Imgproc.GC_BGD), new Scalar(Imgproc.GC_BGD), background);
            Mat probableBackground = track(mats, new Mat());
            Core.compare(labels, new Scalar(Imgproc.GC_PR_BGD), probableBackground, Core.CMP_EQ);
            Core.bitwise_or(background, probableBackground, background);
            if (Core.countNonZero(seeds) == 0 || Core.countNonZero(background) == 0) {
                return smoothPlausible(mask, roi).stream().toList();
            }

            Mat features = track(mats, grabCutFeatures(colors, roiWarmth));
            Mat backgroundModel = track(mats, new Mat());
            Mat foregroundModel = track(mats, new Mat());
            Core.setRNGSeed(0);
            Imgproc.grabCut(features, labels, new Rect(), backgroundModel, foregroundModel, 4,
                    Imgproc.GC_INIT_WITH_MASK);
            Mat result = track(mats, new Mat());
            Mat probable = track(mats, new Mat());
            Core.compare(labels, new Scalar(Imgproc.GC_FGD), result, Core.CMP_EQ);
            Core.compare(labels, new Scalar(Imgproc.GC_PR_FGD), probable, Core.CMP_EQ);
            Core.bitwise_or(result, probable, result);
            result.setTo(OFF, others);
            morphology(result, Imgproc.MORPH_OPEN, 4);
            Mat largest = largestFilled(result);
            if (largest == null) {
                return smoothPlausible(mask, roi).stream().toList();
            }
            track(mats, largest);

            Mat snapped = track(mats, snap(colors, roiWarmth, largest, others, pieceTable));
            // edge snapping can take back shaded wood in the sockets
            Mat wood = track(mats, new Mat());
            Core.compare(roiWarmth, new Scalar(0.6 * pieceTable), wood, Core.CMP_GT);
            snapped.setTo(OFF, wood);
            // drop hair-thin spurs and slits left by shadow edges; real necks are much wider
            morphology(snapped, Imgproc.MORPH_CLOSE, 4);
            morphology(snapped, Imgproc.MORPH_OPEN, 6);
            Mat cleaned = largestFilled(snapped);
            if (cleaned != null) {
                track(mats, cleaned);
            }
            Mat finished = cleaned == null ? largest : cleaned;
            List<MatOfPoint> parts = splitRefined(finished, ridges, roi);
            return parts.isEmpty()
                    ? smoothPlausible(finished, roi).stream().toList()
                    : parts;
        } finally {
            mats.forEach(Mat::release);
        }
    }

    /** Outlines of the pieces in a refined mask that still holds several, or nothing if it holds one. */
    private List<MatOfPoint> splitRefined(Mat refined, Mat ridges, Rect roi) {
        List<Blob> parts = components(refined, new Point(roi.x, roi.y), 0.3 * pieceArea, 8).stream()
                .flatMap(blob -> split(blob, ridges, 0).stream())
                .toList();
        List<MatOfPoint> outlines = new ArrayList<>();
        Rect whole = new Rect(0, 0, ridges.cols(), ridges.rows());
        try {
            for (Blob part : parts) {
                if (parts.size() > 1) {
                    Mat canvas = place(part, whole);
                    try {
                        morphology(canvas, Imgproc.MORPH_OPEN, 6);
                        smoothPlausible(canvas, whole).ifPresent(outlines::add);
                    } finally {
                        canvas.release();
                    }
                }
            }
            return outlines;
        } catch (RuntimeException | Error exception) {
            outlines.forEach(MatOfPoint::release);
            throw exception;
        } finally {
            parts.forEach(part -> part.mask().release());
        }
    }

    /** The table's warmth next to a piece; it varies with the light across a large photo. */
    private double tableAround(Mat warmth, Mat pieces, double referenceTable) {
        Mat copy = warmth.clone();
        Mat covered = dilate(pieces, 6);
        float[] values = new float[(int) copy.total()];
        byte[] piece = new byte[values.length];
        copy.get(0, 0, values);
        covered.get(0, 0, piece);
        copy.release();
        covered.release();
        int count = 0;
        for (int index = 0; index < values.length; index++) {
            if (piece[index] == 0 && values[index] > 0.5 * referenceTable) {
                values[count++] = values[index];
            }
        }
        if (count < 0.02 * values.length) {
            return referenceTable;
        }
        Arrays.sort(values, 0, count);
        return Math.max(0.65 * referenceTable, Math.min(1.3 * referenceTable, values[count / 2]));
    }

    private Mat grabCutLabels(Mat warmth, Mat piece, Mat others, double table) {
        Mat labels = new Mat(piece.size(), CvType.CV_8UC1, new Scalar(Imgproc.GC_PR_BGD));
        Mat near = dilate(piece, 6);
        Mat outsidePiece = new Mat();
        Mat woody = new Mat();
        Mat selection = new Mat();
        Mat reach = dilate(piece, 40);
        Mat neighbours = erode(others, 7);
        Mat core = erode(piece, 12);
        try {
            labels.setTo(new Scalar(Imgproc.GC_PR_FGD), near);
            Core.compare(piece, OFF, outsidePiece, Core.CMP_EQ);
            Core.compare(warmth, new Scalar(0.6 * table), woody, Core.CMP_GT);
            Core.bitwise_and(woody, outsidePiece, selection);
            labels.setTo(new Scalar(Imgproc.GC_PR_BGD), selection);
            Core.compare(reach, OFF, selection, Core.CMP_EQ);
            labels.setTo(new Scalar(Imgproc.GC_BGD), selection);
            Core.compare(warmth, new Scalar(0.85 * table), selection, Core.CMP_GT);
            labels.setTo(new Scalar(Imgproc.GC_BGD), selection);
            labels.setTo(new Scalar(Imgproc.GC_BGD), neighbours);
            Core.compare(warmth, new Scalar(0.6 * table), selection, Core.CMP_LT);
            Core.bitwise_and(selection, core, selection);
            labels.setTo(new Scalar(Imgproc.GC_FGD), selection);
            return labels;
        } finally {
            near.release();
            outsidePiece.release();
            woody.release();
            selection.release();
            reach.release();
            neighbours.release();
            core.release();
        }
    }

    private static Mat grabCutFeatures(Mat image, Mat warmth) {
        Mat lab = new Mat();
        Mat scaled = new Mat();
        Mat features = new Mat();
        List<Mat> channels = new ArrayList<>();
        try {
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            Core.split(lab, channels);
            warmth.convertTo(scaled, CvType.CV_8U, 500, 60);
            Core.merge(List.of(scaled, channels.get(2), channels.get(0)), features);
            return features;
        } finally {
            lab.release();
            scaled.release();
            channels.forEach(Mat::release);
        }
    }

    /**
     * Marker watershed in a narrow band moves the outline onto the strongest image edge. Shadowed table can reach
     * further into the outline than that, so next to lit table inside the outline it may also retreat through
     * table-coloured shade until it meets the piece's rim.
     */
    private Mat snap(Mat image, Mat warmth, Mat piece, Mat others, double table) {
        Mat inner = erode(piece, 6);
        Mat snapped = watershed(image, piece, inner, others);
        Mat shade = shadedTable(image, warmth, piece, others, table);
        // a mask this large holds several pieces, and splitting them relies on the gaps staying as they are
        if (Core.countNonZero(shade) > 0 && Core.countNonZero(piece) < 1.4 * pieceArea) {
            inner.setTo(OFF, shade);
            Mat retreated = watershed(image, piece, inner, others);
            // only ever take away: a smaller core must not let the outline grow elsewhere
            Mat removed = new Mat();
            Core.subtract(snapped, retreated, removed);
            Core.bitwise_and(snapped, retreated, retreated);
            keepUnconvincing(image, retreated, removed);
            snapped.setTo(OFF, removed);
            removed.release();
            retreated.release();
        }
        inner.release();
        shade.release();
        return snapped;
    }

    /**
     * Drops from {@code removed} each patch that may well be part of the piece. A patch is only cut off when its
     * colour differs from the piece beside it and the cut would follow a visible edge.
     */
    void keepUnconvincing(Mat image, Mat kept, Mat removed) {
        Mat lab = new Mat();
        Mat gradient = null;
        Mat interior = erode(kept, 2);
        try {
            Imgproc.cvtColor(image, lab, Imgproc.COLOR_BGR2Lab);
            gradient = gradient(lab);
            for (Blob patch : components(removed, new Point(), 1, 8)) {
                Mat canvas = place(patch, new Rect(0, 0, removed.cols(), removed.rows()));
                if (patch.area() < 0.01 * pieceArea || !looksLikeTable(lab, gradient, canvas, kept, interior)) {
                    removed.setTo(OFF, canvas);
                }
                canvas.release();
                patch.mask().release();
            }
        } finally {
            lab.release();
            interior.release();
            if (gradient != null) {
                gradient.release();
            }
        }
    }

    private boolean looksLikeTable(Mat lab, Mat gradient, Mat patch, Mat kept, Mat interior) {
        Mat beside = dilate(patch, 12);
        Mat cut = dilate(patch, 1);
        try {
            Core.bitwise_and(beside, interior, beside);
            Core.bitwise_and(cut, kept, cut);
            if (Core.countNonZero(beside) == 0 || Core.countNonZero(cut) == 0) {
                return false;
            }
            Scalar inPatch = Core.mean(lab, patch);
            Scalar inPiece = Core.mean(lab, beside);
            return Math.hypot(inPatch.val[1] - inPiece.val[1], inPatch.val[2] - inPiece.val[2]) > MINIMUM_CHROMA_STEP
                    && Core.mean(gradient, cut).val[0] > MINIMUM_CUT_EDGE;
        } finally {
            beside.release();
            cut.release();
        }
    }

    /** Edge strength summed over the Lab channels. */
    private static Mat gradient(Mat lab) {
        Mat sum = Mat.zeros(lab.size(), CvType.CV_32F);
        Mat channel = new Mat();
        Mat x = new Mat();
        Mat y = new Mat();
        Mat magnitude = new Mat();
        for (int index = 0; index < 3; index++) {
            Core.extractChannel(lab, channel, index);
            Imgproc.GaussianBlur(channel, channel, new Size(3, 3), 0);
            Imgproc.Sobel(channel, x, CvType.CV_32F, 1, 0);
            Imgproc.Sobel(channel, y, CvType.CV_32F, 0, 1);
            Core.magnitude(x, y, magnitude);
            Core.add(sum, magnitude, sum);
        }
        channel.release();
        x.release();
        y.release();
        magnitude.release();
        return sum;
    }

    private Mat watershed(Mat image, Mat piece, Mat inner, Mat others) {
        Mat outer = dilate(piece, 6);
        Mat markers = new Mat(piece.size(), CvType.CV_32SC1, new Scalar(0));
        Mat outside = new Mat();
        Mat blurred = new Mat();
        try {
            Core.compare(outer, OFF, outside, Core.CMP_EQ);
            markers.setTo(new Scalar(1), outside);
            markers.setTo(new Scalar(1), others);
            markers.setTo(new Scalar(2), inner);
            Imgproc.GaussianBlur(image, blurred, new Size(3, 3), 0);
            Imgproc.watershed(blurred, markers);
            Mat result = new Mat();
            Core.compare(markers, new Scalar(2), result, Core.CMP_EQ);
            return result;
        } finally {
            outer.release();
            markers.release();
            outside.release();
            blurred.release();
        }
    }

    /**
     * Pixels near lit table inside the piece mask that have the table's orange hue and much of its saturation,
     * as shadowed wood does and pale or purple cardboard does not.
     */
    private Mat shadedTable(Mat image, Mat warmth, Mat piece, Mat others, double table) {
        Mat hsv = new Mat();
        Mat saturation = new Mat();
        Mat lit = new Mat();
        Mat covered = dilate(piece, 6);
        Mat litOutside = new Mat();
        Mat shade = new Mat();
        try {
            Imgproc.cvtColor(image, hsv, Imgproc.COLOR_BGR2HSV);
            Core.extractChannel(hsv, saturation, 1);
            Core.compare(warmth, new Scalar(0.6 * table), lit, Core.CMP_GT);
            lit.copyTo(litOutside);
            litOutside.setTo(OFF, covered);
            litOutside.setTo(OFF, others);
            if (Core.countNonZero(litOutside) == 0) {
                return Mat.zeros(piece.size(), CvType.CV_8UC1);
            }
            double tableSaturation = Core.mean(saturation, litOutside).val[0];
            Core.inRange(hsv, new Scalar(5, 0.35 * tableSaturation, 0), new Scalar(35, 255, 255), shade);
            Core.bitwise_and(lit, piece, lit);
            // ignore specks of warm artwork
            morphology(lit, Imgproc.MORPH_OPEN, 3);
            Mat near = dilate(lit, 24);
            Core.bitwise_and(shade, near, shade);
            near.release();
            return shade.clone();
        } finally {
            hsv.release();
            saturation.release();
            lit.release();
            covered.release();
            litOutside.release();
            shade.release();
        }
    }

    /** Gaussian-smooths the outer contour of a mask. */
    private Optional<MatOfPoint> smooth(Mat mask) {
        List<MatOfPoint> contours = contours(mask, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_NONE);
        try {
            MatOfPoint contour = contours.stream()
                    .max(Comparator.comparingDouble(Imgproc::contourArea))
                    .orElse(null);
            if (contour == null) {
                return Optional.empty();
            }
            Point[] points = contour.toArray();
            double sigma = Math.max(0.8, 3 * unit);
            int half = (int) (3 * sigma);
            double[] weights = IntStream.rangeClosed(-half, half)
                    .mapToDouble(offset -> Math.exp(-offset * offset / (2 * sigma * sigma)))
                    .toArray();
            double total = Arrays.stream(weights).sum();
            Point[] smoothed = new Point[points.length];
            for (int index = 0; index < points.length; index++) {
                double x = 0;
                double y = 0;
                for (int offset = -half; offset <= half; offset++) {
                    Point point = points[Math.floorMod(index + offset, points.length)];
                    x += weights[offset + half] * point.x;
                    y += weights[offset + half] * point.y;
                }
                smoothed[index] = new Point(Math.round(x / total), Math.round(y / total));
            }
            return Optional.of(new MatOfPoint(smoothed));
        } finally {
            contours.forEach(MatOfPoint::release);
        }
    }

    /** Rejects fragments and unsplit clusters; returns the outline moved from ROI to image coordinates. */
    private Optional<MatOfPoint> plausible(MatOfPoint outline, Rect roi) {
        MatOfPoint2f points = new MatOfPoint2f(outline.toArray());
        MatOfInt hullIndexes = new MatOfInt();
        MatOfPoint hull = new MatOfPoint();
        try {
            double area = Imgproc.contourArea(outline);
            // wide range: perspective makes near pieces about twice the typical area
            if (area < 0.55 * pieceArea || area > 2.4 * pieceArea) {
                return Optional.empty();
            }

            RotatedRect box = Imgproc.minAreaRect(points);
            Imgproc.convexHull(outline, hullIndexes);
            Point[] all = outline.toArray();
            hull.fromArray(Arrays.stream(hullIndexes.toArray()).mapToObj(i -> all[i]).toArray(Point[]::new));
            boolean compact = Math.max(box.size.width, box.size.height) < 1.7 * Math.max(pieceWidth, pieceHeight)
                    && area / Imgproc.contourArea(hull) > 0.55;
            return compact ? Optional.of(translate(outline, new Point(roi.x, roi.y))) : Optional.empty();
        } finally {
            points.release();
            hullIndexes.release();
            hull.release();
        }
    }

    private boolean isNarrowNearReference(MatOfPoint outline, MatOfPoint2f reference) {
        MatOfPoint2f points = new MatOfPoint2f(outline.toArray());
        try {
            RotatedRect box = Imgproc.minAreaRect(points);
            double longerSide = Math.max(box.size.width, box.size.height);
            double shorterSide = Math.min(box.size.width, box.size.height);
            double minimumAspect = Math.min(0.4,
                    0.8 * Math.min(pieceWidth, pieceHeight) / Math.max(pieceWidth, pieceHeight));
            if (shorterSide >= minimumAspect * longerSide) {
                return false;
            }
            double maxDistance = 0.25 * Math.min(pieceWidth, pieceHeight);
            for (Point point : points.toArray()) {
                if (Imgproc.pointPolygonTest(reference, point, true) >= -maxDistance) {
                    return true;
                }
            }
            return false;
        } finally {
            points.release();
        }
    }

    private Optional<MatOfPoint> smoothPlausible(Mat mask, Rect roi) {
        Optional<MatOfPoint> outline = smooth(mask);
        if (outline.isEmpty()) {
            return Optional.empty();
        }
        try {
            return plausible(outline.get(), roi);
        } finally {
            outline.get().release();
        }
    }

    static Mat warmthFromLab(Mat lab) {
        Mat lightness = new Mat();
        Mat yellowness = new Mat();
        try {
            Core.extractChannel(lab, lightness, 0);
            Core.extractChannel(lab, yellowness, 2);
            Core.max(lightness, new Scalar(50), lightness);
            yellowness.convertTo(yellowness, CvType.CV_32F, 1, -128);
            lightness.convertTo(lightness, CvType.CV_32F);
            Mat warmth = new Mat();
            Core.divide(yellowness, lightness, warmth);
            return warmth;
        } finally {
            lightness.release();
            yellowness.release();
        }
    }

    /**
     * Estimate table warmth in piece-sized neighbourhoods, then compare in bounded-height strips.
     * The upper quartile resists contamination by pale pieces; masked board and reference pixels
     * never participate in the estimate. Empty neighbourhoods fall back to the global table.
     */
    static void localTableForeground(
            Mat warmth, Mat tableRegion, double globalTable, double pieceWidth, double pieceHeight, Mat foreground) {
        double scale = Math.min(1, 512.0 / Math.max(warmth.cols(), warmth.rows()));
        int width = Math.max(1, (int) Math.round(warmth.cols() * scale));
        int height = Math.max(1, (int) Math.round(warmth.rows() * scale));
        Mat sampled = new Mat();
        Mat sampledRegion = new Mat();
        Mat threshold = new Mat();
        try {
            Imgproc.resize(warmth, sampled, new Size(width, height), 0, 0, Imgproc.INTER_NEAREST);
            Imgproc.resize(tableRegion, sampledRegion, new Size(width, height), 0, 0, Imgproc.INTER_NEAREST);
            float[] values = new float[width * height];
            byte[] permitted = new byte[width * height];
            sampled.get(0, 0, values);
            sampledRegion.get(0, 0, permitted);
            int cellWidth = Math.max(16, (int) Math.ceil(pieceWidth * scale * 3));
            int cellHeight = Math.max(16, (int) Math.ceil(pieceHeight * scale * 3));
            int columns = (width + cellWidth - 1) / cellWidth;
            int rows = (height + cellHeight - 1) / cellHeight;
            float[] estimates = new float[columns * rows];
            for (int cy = 0; cy < rows; cy++) {
                for (int cx = 0; cx < columns; cx++) {
                    int[] histogram = new int[128];
                    int count = 0;
                    for (int y = cy * cellHeight; y < Math.min(height, (cy + 1) * cellHeight); y++) {
                        for (int x = cx * cellWidth; x < Math.min(width, (cx + 1) * cellWidth); x++) {
                            int index = y * width + x;
                            float value = values[index];
                            if (permitted[index] != 0 && value >= 0.08 && value < 1) {
                                histogram[Math.min(127, (int) (value * 128))]++;
                                count++;
                            }
                        }
                    }
                    double estimate = globalTable;
                    if (count >= 16) {
                        int target = (3 * count + 3) / 4;
                        int cumulative = 0;
                        for (int bin = 0; bin < histogram.length; bin++) {
                            cumulative += histogram[bin];
                            if (cumulative >= target) {
                                estimate = (bin + 0.5) / 128.0;
                                break;
                            }
                        }
                    }
                    estimates[cy * columns + cx] = (float) Math.max(
                            globalTable * 0.35, Math.min(globalTable * 1.7, estimate));
                }
            }

            foreground.create(warmth.rows(), warmth.cols(), CvType.CV_8UC1);
            int stripHeight = Math.max(1, Math.min(128, 262144 / warmth.cols()));
            float[] thresholds = new float[stripHeight * warmth.cols()];
            for (int top = 0; top < warmth.rows(); top += stripHeight) {
                int countRows = Math.min(stripHeight, warmth.rows() - top);
                for (int y = 0; y < countRows; y++) {
                    double gy = ((top + y + 0.5) * height / warmth.rows()) / cellHeight - 0.5;
                    int y0 = Math.max(0, Math.min(rows - 1, (int) Math.floor(gy)));
                    int y1 = Math.min(rows - 1, y0 + 1);
                    double fy = Math.max(0, Math.min(1, gy - y0));
                    for (int x = 0; x < warmth.cols(); x++) {
                        double gx = ((x + 0.5) * width / warmth.cols()) / cellWidth - 0.5;
                        int x0 = Math.max(0, Math.min(columns - 1, (int) Math.floor(gx)));
                        int x1 = Math.min(columns - 1, x0 + 1);
                        double fx = Math.max(0, Math.min(1, gx - x0));
                        double upper = estimates[y0 * columns + x0] * (1 - fx)
                                + estimates[y0 * columns + x1] * fx;
                        double lower = estimates[y1 * columns + x0] * (1 - fx)
                                + estimates[y1 * columns + x1] * fx;
                        thresholds[y * warmth.cols() + x] = (float) (0.6 * (upper * (1 - fy) + lower * fy));
                    }
                }
                threshold.create(countRows, warmth.cols(), CvType.CV_32FC1);
                threshold.put(0, 0, thresholds);
                Mat sourceStrip = warmth.rowRange(top, top + countRows);
                Mat destinationStrip = foreground.rowRange(top, top + countRows);
                try {
                    Core.compare(sourceStrip, threshold, destinationStrip, Core.CMP_LT);
                } finally {
                    sourceStrip.release();
                    destinationStrip.release();
                }
            }
        } finally {
            sampled.release();
            sampledRegion.release();
            threshold.release();
        }
    }

    /** A dominant warm background is required; the board is excluded from these samples. */
    private static double tableWarmth(Mat warmth, Mat regionMask) {
        Mat histogram = new Mat();
        MatOfInt channels = new MatOfInt(0);
        MatOfInt bins = new MatOfInt(HISTOGRAM_BINS);
        MatOfFloat range = new MatOfFloat((float) HISTOGRAM_START, (float) HISTOGRAM_END);
        Mat warmPixels = new Mat();
        try {
            int samples = Core.countNonZero(regionMask);
            if (samples == 0) {
                return 0;
            }
            Imgproc.calcHist(List.of(warmth), channels, regionMask, histogram, bins, range);
            Imgproc.blur(histogram, histogram, new Size(1, 5));
            Core.MinMaxLocResult peak = Core.minMaxLoc(histogram);
            // too few warm pixels for any of them to be the table
            if (peak.maxVal < 0.005 * samples) {
                return 0;
            }
            double table = HISTOGRAM_START + peak.maxLoc.y * (HISTOGRAM_END - HISTOGRAM_START) / HISTOGRAM_BINS;
            Core.compare(warmth, new Scalar(0.6 * table), warmPixels, Core.CMP_GT);
            Core.bitwise_and(warmPixels, regionMask, warmPixels);
            return Core.countNonZero(warmPixels) >= 0.5 * samples ? table : 0;
        } finally {
            histogram.release();
            channels.release();
            bins.release();
            range.release();
            warmPixels.release();
        }
    }

    /** Thin dark lines, such as the seams between touching pieces. */
    Mat ridgesFromLab(Mat lab) {
        Mat lightness = new Mat();
        try {
            Core.extractChannel(lab, lightness, 0);
            morphology(lightness, Imgproc.MORPH_BLACKHAT, 5);
            Mat ridges = new Mat();
            lightness.convertTo(ridges, CvType.CV_8U, 3);
            return ridges;
        } finally {
            lightness.release();
        }
    }

    private int radius(double pixels) {
        return Math.max(1, (int) Math.round(pixels * unit));
    }

    private Mat disk(int pixels) {
        int size = 2 * radius(pixels) + 1;
        return Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(size, size));
    }

    private void morphology(Mat mask, int operation, int pixels) {
        Mat kernel = disk(pixels);
        Imgproc.morphologyEx(mask, mask, operation, kernel);
        kernel.release();
    }

    private Mat dilate(Mat mask, int pixels) {
        Mat result = mask.clone();
        morphology(result, Imgproc.MORPH_DILATE, pixels);
        return result;
    }

    private Mat erode(Mat mask, int pixels) {
        Mat result = mask.clone();
        morphology(result, Imgproc.MORPH_ERODE, pixels);
        return result;
    }

    static void fillHoles(Mat mask, double maximumArea) {
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_CCOMP, Imgproc.CHAIN_APPROX_SIMPLE);
        for (int index = 0; index < contours.size(); index++) {
            if (hierarchy.get(0, index)[3] >= 0 && Imgproc.contourArea(contours.get(index)) < maximumArea) {
                // The Java binding converts the entire supplied list even when drawing one contour.
                Imgproc.drawContours(mask, List.of(contours.get(index)), 0, ON, Imgproc.FILLED);
            }
        }
        hierarchy.release();
        contours.forEach(MatOfPoint::release);
    }

    private static Mat largestFilled(Mat mask) {
        List<MatOfPoint> contours = contours(mask, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
        try {
            MatOfPoint largest = contours.stream()
                    .max(Comparator.comparingDouble(Imgproc::contourArea))
                    .orElse(null);
            if (largest == null) {
                return null;
            }
            Mat filled = Mat.zeros(mask.size(), CvType.CV_8UC1);
            Imgproc.drawContours(filled, List.of(largest), 0, ON, Imgproc.FILLED);
            return filled;
        } finally {
            contours.forEach(MatOfPoint::release);
        }
    }

    private static List<MatOfPoint> contours(Mat mask, int mode, int method) {
        List<MatOfPoint> contours = new ArrayList<>();
        Mat hierarchy = new Mat();
        Imgproc.findContours(mask, contours, hierarchy, mode, method);
        hierarchy.release();
        return contours;
    }

    private static List<Blob> components(Mat mask, Point offset, double minimumArea, int connectivity) {
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            int count = Imgproc.connectedComponentsWithStats(
                    mask, labels, stats, centroids, connectivity, CvType.CV_32S);
            List<Blob> blobs = new ArrayList<>();
            int[] row = new int[5];
            for (int label = 1; label < count; label++) {
                stats.get(label, 0, row);
                if (row[Imgproc.CC_STAT_AREA] < minimumArea) {
                    continue;
                }
                Rect bounds = new Rect(row[0], row[1], row[2], row[3]);
                Mat region = labels.submat(bounds);
                Mat component = new Mat();
                Core.compare(region, new Scalar(label), component, Core.CMP_EQ);
                region.release();
                blobs.add(new Blob(new Rect((int) (bounds.x + offset.x), (int) (bounds.y + offset.y),
                        bounds.width, bounds.height), component, row[Imgproc.CC_STAT_AREA]));
            }
            return blobs;
        } finally {
            labels.release();
            stats.release();
            centroids.release();
        }
    }

    private static void paint(Mat canvas, Blob blob) {
        Mat region = canvas.submat(blob.bounds());
        region.setTo(ON, blob.mask());
        region.release();
    }

    /** A mask of the blob within {@code roi}, which must contain it. */
    private static Mat place(Blob blob, Rect roi) {
        Mat mask = Mat.zeros(roi.size(), CvType.CV_8UC1);
        Rect bounds = blob.bounds();
        Mat region = mask.submat(new Rect(bounds.x - roi.x, bounds.y - roi.y, bounds.width, bounds.height));
        blob.mask().copyTo(region);
        region.release();
        return mask;
    }

    private static Mat track(List<Mat> mats, Mat mat) {
        mats.add(mat);
        return mat;
    }

    private static Rect clip(int left, int top, int right, int bottom, int width, int height) {
        int x = Math.max(0, left);
        int y = Math.max(0, top);
        return new Rect(x, y, Math.min(width, right) - x, Math.min(height, bottom) - y);
    }

    private static Point[] shift(Point[] points, Rect origin) {
        return Arrays.stream(points)
                .map(point -> new Point(point.x - origin.x, point.y - origin.y))
                .toArray(Point[]::new);
    }

    private static MatOfPoint translate(MatOfPoint contour, Point offset) {
        return new MatOfPoint(Arrays.stream(contour.toArray())
                .map(point -> new Point(point.x + offset.x, point.y + offset.y))
                .toArray(Point[]::new));
    }

    private static boolean overlaps(MatOfPoint outline, Mat mask) {
        Rect bounds = Imgproc.boundingRect(outline);
        Mat roi = mask.submat(bounds);
        Mat filled = Mat.zeros(bounds.size(), CvType.CV_8UC1);
        MatOfPoint local = new MatOfPoint(shift(outline.toArray(), bounds));
        try {
            Imgproc.fillPoly(filled, List.of(local), ON);
            Core.bitwise_and(filled, roi, filled);
            return Core.countNonZero(filled) != 0;
        } finally {
            local.release();
            filled.release();
            roi.release();
        }
    }

    private static boolean overlapsPolygon(MatOfPoint outline, Point[] polygon) {
        Rect bounds = Imgproc.boundingRect(outline);
        Mat mask = null;
        MatOfPoint local = null;
        try {
            mask = polygonMask(bounds.size(), shift(polygon, bounds));
            local = new MatOfPoint(shift(outline.toArray(), bounds));
            return overlaps(local, mask);
        } finally {
            if (local != null) {
                local.release();
            }
            if (mask != null) {
                mask.release();
            }
        }
    }

    private static Mat polygonMask(Size size, Point[] polygon) {
        Mat mask = Mat.zeros(size, CvType.CV_8UC1);
        MatOfPoint contour = new MatOfPoint(polygon);
        Imgproc.fillPoly(mask, List.of(contour), ON);
        contour.release();
        return mask;
    }

    private static boolean isWithin(MatOfPoint outline, Point[] region) {
        MatOfPoint2f polygon = new MatOfPoint2f(region);
        boolean within = Arrays.stream(outline.toArray())
                .allMatch(point -> Imgproc.pointPolygonTest(polygon, point, false) > 0);
        polygon.release();
        return within;
    }

    private static boolean isCenteredWithin(MatOfPoint outline, Point[] region) {
        Rect bounds = Imgproc.boundingRect(outline);
        MatOfPoint2f polygon = new MatOfPoint2f(region);
        try {
            return Imgproc.pointPolygonTest(polygon,
                    new Point(bounds.x + bounds.width / 2.0, bounds.y + bounds.height / 2.0), false) >= 0;
        } finally {
            polygon.release();
        }
    }

    private record Blob(Rect bounds, Mat mask, int area) {
    }
}
