package com.jigsaw.solver.image;

import com.jigsaw.solver.core.PuzzlePiece;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.DMatch;
import org.opencv.core.KeyPoint;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDMatch;
import org.opencv.core.MatOfKeyPoint;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.features2d.BFMatcher;
import org.opencv.features2d.ORB;
import org.opencv.imgproc.Imgproc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.ObjIntConsumer;
import java.util.stream.IntStream;

final class BoardSlotMatcher {
    private static final int CANVAS_SIZE = 128;
    private static final int ROTATION_CANVAS_SIZE = 184;
    private static final int MAXIMUM_PIECE_SIZE = 96;
    private static final int ROTATION_STEP_DEGREES = 5;
    private static final int LARGE_GRID_THRESHOLD = 32;
    private static final int FULL_ROTATION_CANDIDATES = 12;
    private static final double UNKNOWN_ARTWORK_SCORE = 0.5;
    static final AcceptanceThresholds PROVISIONAL_ACCEPTANCE_THRESHOLDS =
            new AcceptanceThresholds(0.55, 0.01);
    private static final double FEATURE_RATIO_TEST = 0.75;
    private static final int MINIMUM_REGISTRATION_INLIERS = 8;
    private static final double MINIMUM_REGISTRATION_INLIER_RATIO = 0.35;
    private final ArtworkSimilarity artworkSimilarity;

    BoardSlotMatcher() {
        this(JigsawImageService.SolveAlgorithm.BASELINE);
    }

    BoardSlotMatcher(JigsawImageService.SolveAlgorithm algorithm) {
        artworkSimilarity = ArtworkSimilarity.forAlgorithm(java.util.Objects.requireNonNull(algorithm));
    }

    Result match(
            Mat board,
            Mat workspace,
            Mat reference,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<PieceCandidate> candidates,
            Map<String, Mat> canonicalPieces) {
        return match(board, workspace, reference, gaps, candidates, canonicalPieces, true);
    }

    Result match(
            Mat board,
            Mat workspace,
            Mat reference,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<PieceCandidate> candidates,
            Map<String, Mat> canonicalPieces,
            boolean allowFlipped) {
        return match(board, workspace, reference, gaps, candidates, canonicalPieces,
                allowFlipped, PROVISIONAL_ACCEPTANCE_THRESHOLDS);
    }

    Result match(
            Mat board,
            Mat workspace,
            Mat reference,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<PieceCandidate> candidates,
            Map<String, Mat> canonicalPieces,
            boolean allowFlipped,
            AcceptanceThresholds acceptanceThresholds) {
        return match(board, workspace, reference, gaps, candidates, canonicalPieces,
                allowFlipped, acceptanceThresholds, false);
    }

    Result match(
            Mat board,
            Mat workspace,
            Mat reference,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<PieceCandidate> candidates,
            Map<String, Mat> canonicalPieces,
            boolean allowFlipped,
            AcceptanceThresholds acceptanceThresholds,
            boolean referenceAlreadyAligned) {
        return match(board, workspace, reference, gaps, candidates, canonicalPieces, allowFlipped,
                acceptanceThresholds, referenceAlreadyAligned, false);
    }

    Result match(
            Mat board,
            Mat workspace,
            Mat reference,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<PieceCandidate> candidates,
            Map<String, Mat> canonicalPieces,
            boolean allowFlipped,
            AcceptanceThresholds acceptanceThresholds,
            boolean referenceAlreadyAligned,
            boolean ignoreArtwork) {
        validateInputs(board, workspace, reference, gaps, candidates, canonicalPieces, ignoreArtwork);
        java.util.Objects.requireNonNull(acceptanceThresholds, "acceptanceThresholds");
        if (referenceAlreadyAligned && (reference == null
                || board.cols() != reference.cols() || board.rows() != reference.rows())) {
            throw new IllegalArgumentException("The board-aligned reference must match the board dimensions.");
        }
        String flipNote = allowFlipped
                ? " Flipped candidates are shape-only hypotheses; their hidden artwork is unknown."
                : " Flipped-piece matching is disabled.";
        if (gaps.isEmpty() || candidates.isEmpty()) {
            return new Result(
                    List.of(),
                    gaps.size(),
                    false,
                    (gaps.isEmpty() ? "No internal piece-sized candidate slots were detected."
                            : "No loose-piece candidates were available for slot matching.")
                            + (reference == null ? " No reference image is available; artwork scoring is disabled." : "")
                            + flipNote + " " + acceptanceThresholds.note());
        }
        Registration registration = ignoreArtwork
                ? new Registration(null, false, reference == null
                        ? "No reference image is available; artwork scoring is disabled."
                        : "Artwork scoring is disabled for this puzzle.")
                : referenceAlreadyAligned
                ? new Registration(reference.clone(), true, "Using the previously aligned reference image.")
                : registerReference(board, reference);
        List<Slot> slots = new ArrayList<>();
        List<Piece> pieces = new ArrayList<>();
        try {
            slots.addAll(normalizeSlots(board, gaps, registration.alignedReference(), registration.colorAvailable()));
            pieces.addAll(normalizePieces(workspace, candidates, canonicalPieces, allowFlipped));
            boolean shortlist = slots.size() > LARGE_GRID_THRESHOLD && pieces.size() > FULL_ROTATION_CANDIDATES;
            BoardSlotMatch[][] bySlot = new BoardSlotMatch[slots.size()][pieces.size()];
            forEachPieceInParallel(pieces, (rotations, pieceIndex) -> {
                for (int slotIndex = 0; slotIndex < slots.size(); slotIndex++) {
                    Slot slot = slots.get(slotIndex);
                    bySlot[slotIndex][pieceIndex] = shortlist
                            ? bestCoarseRotation(slot, rotations, registration.colorAvailable(), allowFlipped)
                            : bestRotation(slot, rotations, registration.colorAvailable(), allowFlipped);
                }
            });

            List<BoardSlotMatch> matches = new ArrayList<>();
            if (shortlist) {
                List<List<Integer>> rankedPieces = new ArrayList<>();
                boolean[][] fullSearch = new boolean[slots.size()][pieces.size()];
                for (int slotIndex = 0; slotIndex < slots.size(); slotIndex++) {
                    BoardSlotMatch[] coarse = bySlot[slotIndex];
                    List<Integer> ranked = IntStream.range(0, coarse.length).boxed()
                            .sorted(Comparator.comparingDouble((Integer index) -> coarse[index].score())
                                    .reversed().thenComparing(index -> coarse[index].pieceId()))
                            .toList();
                    for (int index = 0; index < FULL_ROTATION_CANDIDATES; index++) {
                        fullSearch[slotIndex][ranked.get(index)] = true;
                    }
                    rankedPieces.add(ranked);
                }
                forEachPieceInParallel(pieces, (rotations, pieceIndex) -> {
                    for (int slotIndex = 0; slotIndex < slots.size(); slotIndex++) {
                        if (fullSearch[slotIndex][pieceIndex]) {
                            bySlot[slotIndex][pieceIndex] = bestRotation(
                                    slots.get(slotIndex), rotations, registration.colorAvailable(), allowFlipped);
                        }
                    }
                });
                for (int slotIndex = 0; slotIndex < slots.size(); slotIndex++) {
                    for (int pieceIndex : rankedPieces.get(slotIndex)) {
                        matches.add(bySlot[slotIndex][pieceIndex]);
                    }
                }
            } else {
                for (BoardSlotMatch[] slotMatches : bySlot) {
                    matches.addAll(List.of(slotMatches));
                }
            }
            List<BoardSlotMatch> rankedMatches = rankBySlotConfidence(matches, acceptanceThresholds);
            String note = registration.note() + flipNote + (shortlist
                    ? " Large grid: the 12 best coarse candidates per slot receive a full rotation search."
                    : "");
            note += " " + acceptanceThresholds.note();
            return new Result(rankedMatches, slots.size(), registration.colorAvailable(), note);
        } finally {
            slots.forEach(Slot::release);
            pieces.forEach(Piece::release);
            if (registration.alignedReference() != null) {
                registration.alignedReference().release();
            }
        }
    }

    private static void validateInputs(
            Mat board,
            Mat workspace,
            Mat reference,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            List<PieceCandidate> candidates,
            Map<String, Mat> canonicalPieces,
            boolean ignoreArtwork) {
        if (board == null || board.empty() || board.channels() != 3
                || workspace == null || workspace.empty() || workspace.channels() != 3) {
            throw new IllegalArgumentException("Board-slot matching requires color board and workspace images.");
        }
        if ((!ignoreArtwork && reference == null)
                || (reference != null && (reference.empty() || reference.channels() != 3))) {
            throw new IllegalArgumentException("Artwork scoring requires a color reference image.");
        }
        if (gaps == null || candidates == null || canonicalPieces == null
                || gaps.stream().anyMatch(java.util.Objects::isNull)
                || candidates.stream().anyMatch(java.util.Objects::isNull)) {
            throw new IllegalArgumentException("Board-slot matching requires non-null inputs and entries.");
        }
    }

    private static List<Slot> normalizeSlots(
            Mat board,
            List<BoardPieceTracer.BoundaryTrace> gaps,
            Mat alignedReference,
            boolean colorAvailable) {
        List<Slot> slots = new ArrayList<>();
        try {
            for (int index = 0; index < gaps.size(); index++) {
                BoardPieceTracer.BoundaryTrace gap = gaps.get(index);
                Rect bounds = gap.bounds();
                if (bounds.x < 0 || bounds.y < 0 || bounds.width <= 0 || bounds.height <= 0
                        || (long) bounds.x + bounds.width > board.cols()
                        || (long) bounds.y + bounds.height > board.rows()) {
                    throw new IllegalArgumentException("A board gap has invalid bounds.");
                }
                MatOfPoint localContour = new MatOfPoint();
                Mat rawMask = Mat.zeros(bounds.height, bounds.width, CvType.CV_8UC1);
                Mat normalizedMask = null;
                Mat normalizedLab = Mat.zeros(CANVAS_SIZE, CANVAS_SIZE, CvType.CV_8UC3);
                try {
                    Point[] localPoints = gap.polygon();
                    for (Point point : localPoints) {
                        point.x -= bounds.x;
                        point.y -= bounds.y;
                    }
                    localContour.fromArray(localPoints);
                    Imgproc.fillPoly(rawMask, List.of(localContour), new Scalar(255));
                    normalizedMask = normalize(rawMask, Imgproc.INTER_NEAREST);

                    if (colorAvailable) {
                        Mat referenceCrop = alignedReference.submat(bounds);
                        Mat normalizedColor = null;
                        try {
                            normalizedColor = normalize(referenceCrop, Imgproc.INTER_LINEAR);
                            Imgproc.cvtColor(normalizedColor, normalizedLab, Imgproc.COLOR_BGR2Lab);
                        } finally {
                            referenceCrop.release();
                            if (normalizedColor != null) {
                                normalizedColor.release();
                            }
                        }
                    }
                    slots.add(new Slot(
                            String.format("slot-%04d", index + 1),
                            normalizedMask,
                            normalizedLab,
                            gap.confidence()));
                    normalizedMask = null;
                    normalizedLab = null;
                } finally {
                    localContour.release();
                    rawMask.release();
                    if (normalizedMask != null) {
                        normalizedMask.release();
                    }
                    if (normalizedLab != null) {
                        normalizedLab.release();
                    }
                }
            }
            return slots;
        } catch (RuntimeException | Error exception) {
            slots.forEach(Slot::release);
            throw exception;
        }
    }

    private static List<Piece> normalizePieces(
            Mat workspace, List<PieceCandidate> candidates, Map<String, Mat> canonicalPieces, boolean allowFlipped) {
        List<Piece> pieces = new ArrayList<>();
        try {
            for (PieceCandidate candidate : candidates) {
                Mat canonical = canonicalPieces.get(candidate.piece().id());
                Mat rawMask = new Mat();
                Mat rawColor = new Mat();
                Mat normalizedMask = null;
                Mat flippedMask = null;
                Mat normalizedColor = null;
                Mat lab = new Mat();
                MatOfPoint nonZero = new MatOfPoint();
                try {
                    if (canonical != null) {
                        if (canonical.empty() || canonical.channels() != 4) {
                            throw new IllegalArgumentException(
                                    "Canonical piece must be a non-empty four-channel image.");
                        }
                        Core.extractChannel(canonical, rawMask, 3);
                        Imgproc.cvtColor(canonical, rawColor, Imgproc.COLOR_BGRA2BGR);
                    } else {
                        Rect bounds = candidate.pixelBounds();
                        if (bounds.x < 0 || bounds.y < 0 || bounds.width <= 0 || bounds.height <= 0
                                || (long) bounds.x + bounds.width > workspace.cols()
                                || (long) bounds.y + bounds.height > workspace.rows()) {
                            throw new IllegalArgumentException("A piece candidate has invalid workspace bounds.");
                        }
                        rawMask.create(bounds.height, bounds.width, CvType.CV_8UC1);
                        rawMask.setTo(new Scalar(0));
                        Point[] points = candidate.contour().toArray();
                        for (Point point : points) {
                            point.x -= bounds.x;
                            point.y -= bounds.y;
                        }
                        MatOfPoint localContour = new MatOfPoint(points);
                        try {
                            Imgproc.fillPoly(rawMask, List.of(localContour), new Scalar(255));
                        } finally {
                            localContour.release();
                        }
                        Mat colorCrop = workspace.submat(bounds);
                        try {
                            colorCrop.copyTo(rawColor);
                        } finally {
                            colorCrop.release();
                        }
                    }
                    Imgproc.threshold(rawMask, rawMask, 8, 255, Imgproc.THRESH_BINARY);
                    Core.findNonZero(rawMask, nonZero);
                    if (nonZero.empty()) {
                        throw new IllegalArgumentException("A piece candidate has an empty cutout mask.");
                    }
                    Rect contentBounds = Imgproc.boundingRect(nonZero);
                    Mat contentMask = rawMask.submat(contentBounds);
                    Mat contentColor = rawColor.submat(contentBounds);
                    try {
                        normalizedMask = normalize(contentMask, Imgproc.INTER_NEAREST);
                        normalizedColor = normalize(contentColor, Imgproc.INTER_LINEAR);
                    } finally {
                        contentMask.release();
                        contentColor.release();
                    }
                    Imgproc.cvtColor(normalizedColor, lab, Imgproc.COLOR_BGR2Lab);
                    if (allowFlipped) {
                        flippedMask = new Mat();
                        Core.flip(normalizedMask, flippedMask, 1);
                    }
                    pieces.add(new Piece(candidate.piece(), normalizedMask, flippedMask, lab));
                    normalizedMask = null;
                    flippedMask = null;
                    lab = null;
                } finally {
                    rawMask.release();
                    rawColor.release();
                    if (normalizedMask != null) {
                        normalizedMask.release();
                    }
                    if (flippedMask != null) {
                        flippedMask.release();
                    }
                    if (normalizedColor != null) {
                        normalizedColor.release();
                    }
                    if (lab != null) {
                        lab.release();
                    }
                    nonZero.release();
                }
            }
            return pieces;
        } catch (RuntimeException | Error exception) {
            pieces.forEach(Piece::release);
            throw exception;
        }
    }

    private static Mat normalize(Mat source, int interpolation) {
        if (source.empty()) {
            throw new IllegalArgumentException("Cannot normalize an empty image.");
        }
        double scale = (double) MAXIMUM_PIECE_SIZE / Math.max(source.cols(), source.rows());
        int width = Math.max(1, (int) Math.round(source.cols() * scale));
        int height = Math.max(1, (int) Math.round(source.rows() * scale));
        Mat resized = new Mat();
        Mat canvas = new Mat(CANVAS_SIZE, CANVAS_SIZE, source.type(), new Scalar(0, 0, 0));
        try {
            Imgproc.resize(source, resized, new Size(width, height), 0, 0, interpolation);
            Rect destinationBounds = new Rect(
                    (CANVAS_SIZE - width) / 2, (CANVAS_SIZE - height) / 2, width, height);
            Mat destination = canvas.submat(destinationBounds);
            try {
                resized.copyTo(destination);
            } finally {
                destination.release();
            }
            return canvas;
        } catch (RuntimeException | Error exception) {
            canvas.release();
            throw exception;
        } finally {
            resized.release();
        }
    }

    /** Runs the task once per piece; inputs are read-only and each task owns its piece's rotations. */
    private static void forEachPieceInParallel(List<Piece> pieces, ObjIntConsumer<RotationCache> task) {
        BoundedPieceWork.forEach(pieces.size(), pieceIndex -> {
            try (RotationCache rotations = new RotationCache(pieces.get(pieceIndex))) {
                task.accept(rotations, pieceIndex);
            }
        });
    }

    private BoardSlotMatch bestRotation(
            Slot slot, RotationCache rotations, boolean colorAvailable, boolean allowFlipped) {
        BoardSlotMatch normal = bestRotationForOrientation(slot, rotations, colorAvailable, false);
        if (!allowFlipped) {
            return normal;
        }
        BoardSlotMatch flipped = bestRotationForOrientation(slot, rotations, colorAvailable, true);
        return flipped.score() > normal.score() ? flipped : normal;
    }

    private BoardSlotMatch bestRotationForOrientation(
            Slot slot, RotationCache rotations, boolean colorAvailable, boolean flipped) {
        BoardSlotMatch best = null;
        for (int angle = 0; angle < 360; angle += ROTATION_STEP_DEGREES) {
            BoardSlotMatch candidate = score(slot, rotations, angle, colorAvailable, flipped);
            if (best == null || candidate.score() > best.score()) {
                best = candidate;
            }
        }
        int coarseAngle = (int) Math.round(best.rotationDegrees());
        for (int offset = -ROTATION_STEP_DEGREES; offset <= ROTATION_STEP_DEGREES; offset++) {
            int angle = Math.floorMod(coarseAngle + offset, 360);
            BoardSlotMatch candidate = score(slot, rotations, angle, colorAvailable, flipped);
            if (candidate.score() > best.score()) {
                best = candidate;
            }
        }
        return best;
    }

    private BoardSlotMatch bestCoarseRotation(
            Slot slot, RotationCache rotations, boolean colorAvailable, boolean allowFlipped) {
        BoardSlotMatch best = null;
        for (int angle = 0; angle < 360; angle += 30) {
            for (boolean flipped : allowFlipped ? new boolean[] {false, true} : new boolean[] {false}) {
                BoardSlotMatch candidate = score(slot, rotations, angle, colorAvailable, flipped);
                if (best == null || candidate.score() > best.score()) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    private BoardSlotMatch score(
            Slot slot, RotationCache rotations, int angle, boolean colorAvailable, boolean flipped) {
        RotatedPiece rotated = rotations.get(angle, flipped);
        Mat intersection = new Mat();
        Mat union = new Mat();
        try {
            Core.bitwise_and(rotated.mask, slot.mask(), intersection);
            Core.bitwise_or(rotated.mask, slot.mask(), union);
            int pieceArea = rotated.area;
            int intersectionArea = Core.countNonZero(intersection);
            int unionArea = Core.countNonZero(union);
            double shapeOverlap = unionArea == 0 ? 0 : (double) intersectionArea / unionArea;
            double insideSlot = pieceArea == 0 ? 0 : (double) intersectionArea / pieceArea;
            Double colorSimilarity = null;
            if (!flipped && colorAvailable && intersectionArea > 0) {
                colorSimilarity = artworkSimilarity.compare(rotations.lab(angle), slot.lab(), intersection);
            }
            double score;
            if (flipped && colorAvailable && intersectionArea > 0) {
                score = 0.55 * shapeOverlap + 0.20 * insideSlot + 0.25 * UNKNOWN_ARTWORK_SCORE;
            } else {
                score = colorSimilarity == null
                        ? 0.75 * shapeOverlap + 0.25 * insideSlot
                        : 0.55 * shapeOverlap + 0.20 * insideSlot + 0.25 * colorSimilarity;
            }
            score *= 0.85 + 0.15 * slot.confidence();
            return new BoardSlotMatch(
                    slot.id(), rotations.piece.piece().id(), angle, shapeOverlap,
                    1 - insideSlot, colorSimilarity, clamp01(score), 0, 0, false, flipped);
        } finally {
            intersection.release();
            union.release();
        }
    }

    /** Lazily rotates and normalizes one piece, so each angle is computed once however many slots use it. */
    private static final class RotationCache implements AutoCloseable {
        private final Piece piece;
        private final RotatedPiece[] faceUp = new RotatedPiece[360];
        private final RotatedPiece[] faceDown = new RotatedPiece[360];

        private RotationCache(Piece piece) {
            this.piece = piece;
        }

        private RotatedPiece get(int angle, boolean flipped) {
            RotatedPiece[] rotations = flipped ? faceDown : faceUp;
            if (rotations[angle] == null) {
                rotations[angle] = rotate(flipped ? piece.flippedMask() : piece.mask(), angle);
            }
            return rotations[angle];
        }

        /** Colour is only known for the face-up side. */
        private Mat lab(int angle) {
            RotatedPiece rotated = get(angle, false);
            if (rotated.lab == null) {
                Mat transform = rotationTransform(angle);
                Mat rotatedLab = new Mat();
                try {
                    Imgproc.warpAffine(
                            piece.lab(), rotatedLab, transform,
                            new Size(ROTATION_CANVAS_SIZE, ROTATION_CANVAS_SIZE),
                            Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(0, 0, 0));
                    Mat cropped = rotatedLab.submat(rotated.bounds);
                    try {
                        rotated.lab = normalize(cropped, Imgproc.INTER_LINEAR);
                    } finally {
                        cropped.release();
                    }
                } finally {
                    transform.release();
                    rotatedLab.release();
                }
            }
            return rotated.lab;
        }

        private static Mat rotationTransform(int angle) {
            Mat transform = Imgproc.getRotationMatrix2D(
                    new Point(CANVAS_SIZE / 2.0, CANVAS_SIZE / 2.0), angle, 1);
            double padding = (ROTATION_CANVAS_SIZE - CANVAS_SIZE) / 2.0;
            transform.put(0, 2, transform.get(0, 2)[0] + padding);
            transform.put(1, 2, transform.get(1, 2)[0] + padding);
            return transform;
        }

        private static RotatedPiece rotate(Mat source, int angle) {
            Mat transform = rotationTransform(angle);
            Mat rotatedMask = new Mat();
            MatOfPoint nonzero = new MatOfPoint();
            try {
                Imgproc.warpAffine(
                        source, rotatedMask, transform, new Size(ROTATION_CANVAS_SIZE, ROTATION_CANVAS_SIZE),
                        Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, new Scalar(0));
                Core.findNonZero(rotatedMask, nonzero);
                if (nonzero.empty()) {
                    throw new IllegalStateException("Rotating a non-empty piece produced an empty silhouette.");
                }
                Rect bounds = Imgproc.boundingRect(nonzero);
                Mat cropped = rotatedMask.submat(bounds);
                try {
                    Mat mask = normalize(cropped, Imgproc.INTER_NEAREST);
                    return new RotatedPiece(mask, Core.countNonZero(mask), bounds);
                } finally {
                    cropped.release();
                }
            } finally {
                transform.release();
                rotatedMask.release();
                nonzero.release();
            }
        }

        @Override
        public void close() {
            for (RotatedPiece[] rotations : List.of(faceUp, faceDown)) {
                for (RotatedPiece rotation : rotations) {
                    if (rotation != null) {
                        rotation.release();
                    }
                }
            }
        }
    }

    private static final class RotatedPiece {
        private final Mat mask;
        private final int area;
        private final Rect bounds;
        private Mat lab;

        private RotatedPiece(Mat mask, int area, Rect bounds) {
            this.mask = mask;
            this.area = area;
            this.bounds = bounds;
        }

        private void release() {
            mask.release();
            if (lab != null) {
                lab.release();
            }
        }
    }

    static Registration registerReference(Mat board, Mat reference) {
        if (board.cols() == reference.cols() && board.rows() == reference.rows()
                && Core.norm(board, reference, Core.NORM_L1) == 0) {
            return new Registration(reference.clone(), true, "Reference and board dimensions match; using aligned pixels.");
        }

        double boardScale = Math.min(1, 1600.0 / Math.max(board.cols(), board.rows()));
        double referenceScale = Math.min(1, 1600.0 / Math.max(reference.cols(), reference.rows()));
        Mat boardSmall = new Mat();
        Mat referenceSmall = new Mat();
        Mat boardGray = new Mat();
        Mat referenceGray = new Mat();
        MatOfKeyPoint boardKeypoints = new MatOfKeyPoint();
        MatOfKeyPoint referenceKeypoints = new MatOfKeyPoint();
        Mat boardDescriptors = new Mat();
        Mat referenceDescriptors = new Mat();
        Mat emptyMask = new Mat();
        List<MatOfDMatch> pairs = new ArrayList<>();
        MatOfPoint2f boardPoints = new MatOfPoint2f();
        MatOfPoint2f referencePoints = new MatOfPoint2f();
        Mat inlierMask = new Mat();
        Mat homography = null;
        Mat inverse = new Mat();
        Mat alignedReference = new Mat();
        boolean transferredReference = false;
        ORB orb = ORB.create(5000);
        BFMatcher matcher = BFMatcher.create(Core.NORM_HAMMING, false);
        try {
            Imgproc.resize(board, boardSmall, new Size(
                    Math.max(1, Math.round(board.cols() * boardScale)),
                    Math.max(1, Math.round(board.rows() * boardScale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(reference, referenceSmall, new Size(
                    Math.max(1, Math.round(reference.cols() * referenceScale)),
                    Math.max(1, Math.round(reference.rows() * referenceScale))), 0, 0, Imgproc.INTER_AREA);
            Imgproc.cvtColor(boardSmall, boardGray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.cvtColor(referenceSmall, referenceGray, Imgproc.COLOR_BGR2GRAY);
            orb.detectAndCompute(boardGray, emptyMask, boardKeypoints, boardDescriptors);
            orb.detectAndCompute(referenceGray, emptyMask, referenceKeypoints, referenceDescriptors);
            if (boardDescriptors.empty() || referenceDescriptors.empty()) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Could not register the board to the reference image.");
            }

            matcher.knnMatch(boardDescriptors, referenceDescriptors, pairs, 2);
            KeyPoint[] boardPointsArray = boardKeypoints.toArray();
            KeyPoint[] referencePointsArray = referenceKeypoints.toArray();
            List<Point> source = new ArrayList<>();
            List<Point> target = new ArrayList<>();
            for (MatOfDMatch pair : pairs) {
                DMatch[] options = pair.toArray();
                if (options.length >= 2 && options[0].distance < FEATURE_RATIO_TEST * options[1].distance) {
                    Point boardPoint = boardPointsArray[options[0].queryIdx].pt;
                    Point referencePoint = referencePointsArray[options[0].trainIdx].pt;
                    source.add(new Point(boardPoint.x / boardScale, boardPoint.y / boardScale));
                    target.add(new Point(referencePoint.x / referenceScale, referencePoint.y / referenceScale));
                }
            }
            if (source.size() < MINIMUM_REGISTRATION_INLIERS) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Too few board/reference features for color alignment.");
            }
            boardPoints.fromList(source);
            referencePoints.fromList(target);
            homography = Calib3d.findHomography(
                    boardPoints, referencePoints, Calib3d.RANSAC, 4.0 / referenceScale, inlierMask);
            if (homography.empty()) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Board/reference color alignment was not found.");
            }
            int inliers = Core.countNonZero(inlierMask);
            double inlierRatio = (double) inliers / source.size();
            if (inliers < MINIMUM_REGISTRATION_INLIERS || inlierRatio < MINIMUM_REGISTRATION_INLIER_RATIO
                    || Core.invert(homography, inverse, Core.DECOMP_LU) == 0) {
                transferredReference = true;
                return noColorRegistration(alignedReference, "Board/reference color alignment was not reliable.");
            }
            Imgproc.warpPerspective(
                    reference, alignedReference, inverse, board.size(),
                    Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, new Scalar(0, 0, 0));
            transferredReference = true;
            return new Registration(alignedReference, true,
                    "Reference color aligned to the board using " + inliers + " image-feature inliers.");
        } finally {
            boardSmall.release();
            referenceSmall.release();
            boardGray.release();
            referenceGray.release();
            boardKeypoints.release();
            referenceKeypoints.release();
            boardDescriptors.release();
            referenceDescriptors.release();
            emptyMask.release();
            pairs.forEach(Mat::release);
            boardPoints.release();
            referencePoints.release();
            inlierMask.release();
            if (homography != null) {
                homography.release();
            }
            inverse.release();
            if (!transferredReference) {
                alignedReference.release();
            }
        }
    }

    private static Registration noColorRegistration(Mat alignedReference, String note) {
        return new Registration(alignedReference, false, note);
    }

    private static double clamp01(double value) {
        return Math.max(0, Math.min(1, value));
    }

    static List<BoardSlotMatch> rankBySlotConfidence(List<BoardSlotMatch> matches) {
        return rankBySlotConfidence(matches, new AcceptanceThresholds(0, 0));
    }

    static List<BoardSlotMatch> rankBySlotConfidence(
            List<BoardSlotMatch> matches, AcceptanceThresholds acceptanceThresholds) {
        Map<String, List<BoardSlotMatch>> bySlot = new HashMap<>();
        for (BoardSlotMatch match : matches) {
            bySlot.computeIfAbsent(match.slotId(), ignored -> new ArrayList<>()).add(match);
        }
        List<BoardSlotMatch> ranked = new ArrayList<>(matches.size());
        for (Map.Entry<String, List<BoardSlotMatch>> entry : bySlot.entrySet()) {
            List<BoardSlotMatch> slotMatches = entry.getValue();
            slotMatches.sort(Comparator.comparingDouble(BoardSlotMatch::score).reversed()
                    .thenComparing(BoardSlotMatch::pieceId));
            double margin = slotMatches.size() < 2
                    ? 0
                    : Math.max(0, slotMatches.get(0).score() - slotMatches.get(1).score());
            for (int index = 0; index < slotMatches.size(); index++) {
                BoardSlotMatch match = slotMatches.get(index);
                boolean eligible = match.score() >= acceptanceThresholds.minimumScore()
                        && (slotMatches.size() < 2 || margin >= acceptanceThresholds.minimumMargin());
                ranked.add(new BoardSlotMatch(
                        match.slotId(),
                        match.pieceId(),
                        match.rotationDegrees(),
                        match.shapeOverlap(),
                        match.outsideSlotFraction(),
                        match.colorSimilarity(),
                        match.score(),
                        index + 1,
                        margin,
                        false,
                        null,
                        null,
                        match.flipped(),
                        eligible));
            }
        }
        ranked.sort(Comparator.comparingDouble(BoardSlotMatch::slotMargin).reversed()
                .thenComparingInt(BoardSlotMatch::rank)
                .thenComparing(Comparator.comparingDouble(BoardSlotMatch::score).reversed())
                .thenComparing(BoardSlotMatch::slotId));

        Set<MatchKey> assigned = globallyAssign(ranked);
        return ranked.stream()
                .map(match -> new BoardSlotMatch(
                        match.slotId(),
                        match.pieceId(),
                        match.rotationDegrees(),
                        match.shapeOverlap(),
                        match.outsideSlotFraction(),
                        match.colorSimilarity(),
                        match.score(),
                        match.rank(),
                        match.slotMargin(),
                        assigned.contains(new MatchKey(match.slotId(), match.pieceId())),
                        match.targetX(),
                        match.targetY(),
                        match.flipped(),
                        match.eligible()))
                .toList();
    }

    private static Set<MatchKey> globallyAssign(List<BoardSlotMatch> matches) {
        List<String> slotIds = matches.stream()
                .map(BoardSlotMatch::slotId)
                .distinct()
                .sorted()
                .toList();
        List<String> pieceIds = matches.stream()
                .map(BoardSlotMatch::pieceId)
                .distinct()
                .sorted()
                .toList();
        if (slotIds.isEmpty() || pieceIds.isEmpty()) {
            return Set.of();
        }

        Map<MatchKey, BoardSlotMatch> byPair = new HashMap<>();
        for (BoardSlotMatch match : matches) {
            byPair.put(new MatchKey(match.slotId(), match.pieceId()), match);
        }

        int rowCount = slotIds.size();
        int pieceColumnCount = pieceIds.size();
        int columnCount = pieceColumnCount + rowCount;
        double[][] costs = new double[rowCount][columnCount];
        for (int row = 0; row < rowCount; row++) {
            String slotId = slotIds.get(row);
            for (int column = 0; column < pieceColumnCount; column++) {
                BoardSlotMatch match = byPair.get(new MatchKey(slotId, pieceIds.get(column)));
                costs[row][column] = match == null || !match.eligible() ? 2 : 1 - match.score();
            }
            for (int column = pieceColumnCount; column < columnCount; column++) {
                costs[row][column] = 1;
            }
        }

        int[] assignedColumns = minimumCostAssignment(costs);
        Set<MatchKey> assigned = new HashSet<>();
        for (int row = 0; row < rowCount; row++) {
            int column = assignedColumns[row];
            if (column < pieceColumnCount) {
                MatchKey key = new MatchKey(slotIds.get(row), pieceIds.get(column));
                BoardSlotMatch match = byPair.get(key);
                if (match != null && match.eligible() && match.score() > 0) {
                    assigned.add(key);
                }
            }
        }
        return Set.copyOf(assigned);
    }

    static List<BoardSlotMatch> assignedCandidates(List<BoardSlotMatch> matches) {
        Set<MatchKey> assigned = globallyAssign(matches);
        return matches.stream()
                .filter(match -> assigned.contains(new MatchKey(match.slotId(), match.pieceId())))
                .toList();
    }

    private static int[] minimumCostAssignment(double[][] costs) {
        int rowCount = costs.length;
        int columnCount = costs[0].length;
        double[] rowPotentials = new double[rowCount + 1];
        double[] columnPotentials = new double[columnCount + 1];
        int[] matchedRow = new int[columnCount + 1];
        int[] previousColumn = new int[columnCount + 1];

        for (int row = 1; row <= rowCount; row++) {
            matchedRow[0] = row;
            double[] minimumReducedCost = new double[columnCount + 1];
            java.util.Arrays.fill(minimumReducedCost, Double.POSITIVE_INFINITY);
            boolean[] used = new boolean[columnCount + 1];
            int currentColumn = 0;
            do {
                used[currentColumn] = true;
                int currentRow = matchedRow[currentColumn];
                double delta = Double.POSITIVE_INFINITY;
                int nextColumn = 0;
                for (int column = 1; column <= columnCount; column++) {
                    if (used[column]) {
                        continue;
                    }
                    double reducedCost = costs[currentRow - 1][column - 1]
                            - rowPotentials[currentRow] - columnPotentials[column];
                    if (reducedCost < minimumReducedCost[column]) {
                        minimumReducedCost[column] = reducedCost;
                        previousColumn[column] = currentColumn;
                    }
                    if (minimumReducedCost[column] < delta) {
                        delta = minimumReducedCost[column];
                        nextColumn = column;
                    }
                }
                for (int column = 0; column <= columnCount; column++) {
                    if (used[column]) {
                        rowPotentials[matchedRow[column]] += delta;
                        columnPotentials[column] -= delta;
                    } else {
                        minimumReducedCost[column] -= delta;
                    }
                }
                currentColumn = nextColumn;
            } while (matchedRow[currentColumn] != 0);

            do {
                int nextColumn = previousColumn[currentColumn];
                matchedRow[currentColumn] = matchedRow[nextColumn];
                currentColumn = nextColumn;
            } while (currentColumn != 0);
        }

        int[] assignedColumns = new int[rowCount];
        java.util.Arrays.fill(assignedColumns, -1);
        for (int column = 1; column <= columnCount; column++) {
            if (matchedRow[column] != 0) {
                assignedColumns[matchedRow[column] - 1] = column - 1;
            }
        }
        return assignedColumns;
    }

    record BoardSlotMatch(
            String slotId,
            String pieceId,
            double rotationDegrees,
            @JsonSerialize(using = OptionalMetricSerializer.class) double shapeOverlap,
            @JsonSerialize(using = OptionalMetricSerializer.class) double outsideSlotFraction,
            Double colorSimilarity,
            @JsonSerialize(using = OptionalMetricSerializer.class) double score,
            int rank,
            @JsonSerialize(using = OptionalMetricSerializer.class) double slotMargin,
            boolean globallyAssigned,
            Double targetX,
            Double targetY,
            boolean flipped,
            boolean eligible) {
        BoardSlotMatch(
                String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
                double outsideSlotFraction, Double colorSimilarity, double score, int rank,
                double slotMargin, boolean globallyAssigned, Double targetX, Double targetY,
                boolean flipped) {
            this(slotId, pieceId, rotationDegrees, shapeOverlap, outsideSlotFraction, colorSimilarity,
                    score, rank, slotMargin, globallyAssigned, targetX, targetY, flipped, true);
        }

        BoardSlotMatch(
                String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
                double outsideSlotFraction, Double colorSimilarity, double score, int rank,
                double slotMargin, boolean globallyAssigned) {
            this(slotId, pieceId, rotationDegrees, shapeOverlap, outsideSlotFraction, colorSimilarity,
                    score, rank, slotMargin, globallyAssigned, null, null, false);
        }

        BoardSlotMatch(
                String slotId, String pieceId, double rotationDegrees, double shapeOverlap,
                double outsideSlotFraction, Double colorSimilarity, double score, int rank,
                double slotMargin, boolean globallyAssigned, boolean flipped) {
            this(slotId, pieceId, rotationDegrees, shapeOverlap, outsideSlotFraction, colorSimilarity,
                    score, rank, slotMargin, globallyAssigned, null, null, flipped);
        }
    }

    record AcceptanceThresholds(double minimumScore, double minimumMargin) {
        AcceptanceThresholds {
            if (!Double.isFinite(minimumScore) || minimumScore < 0 || minimumScore > 1
                    || !Double.isFinite(minimumMargin) || minimumMargin < 0 || minimumMargin > 1) {
                throw new IllegalArgumentException("Minimum score and margin must be between 0 and 1.");
            }
        }

        String note() {
            return "Provisional, uncalibrated abstention thresholds: minimum score "
                    + minimumScore + ", minimum slot margin " + minimumMargin
                    + ". A slot with only one candidate is checked against the score threshold only.";
        }
    }

    record Result(List<BoardSlotMatch> matches, int slotCount, boolean colorAvailable, String note) {
        Result {
            matches = List.copyOf(matches);
        }
    }

    record Registration(Mat alignedReference, boolean colorAvailable, String note) {
    }

    private record Slot(String id, Mat mask, Mat lab, double confidence) {
        void release() {
            mask.release();
            lab.release();
        }
    }

    private record Piece(PuzzlePiece piece, Mat mask, Mat flippedMask, Mat lab) {
        void release() {
            mask.release();
            if (flippedMask != null) {
                flippedMask.release();
            }
            lab.release();
        }
    }

    private record MatchKey(String slotId, String pieceId) {
    }
}
