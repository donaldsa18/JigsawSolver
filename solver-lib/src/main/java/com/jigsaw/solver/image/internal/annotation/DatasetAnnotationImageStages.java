package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.board.BoardAnalysis;
import com.jigsaw.solver.image.internal.board.BoardBackgroundRemover;
import com.jigsaw.solver.image.internal.board.BoardForegroundRefiner;
import com.jigsaw.solver.image.internal.board.BoardOcclusionMask;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.board.ExperimentalPlacedOutliner;
import com.jigsaw.solver.image.internal.board.PlacedPieceOutliner;
import com.jigsaw.solver.image.internal.detection.LooseCandidateFilter;
import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline;
import com.jigsaw.solver.image.internal.geometry.PerspectiveCropper;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.reference.CurvedReferenceRectifier;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/**
 * Performs board preparation, tracing, and annotation-preview image output.
 * Input images are borrowed; this stage releases only the native images it creates.
 */
final class DatasetAnnotationImageStages {
    private static final ObjectMapper REFINEMENT_JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Consumer<String> progressListener;
    private final Consumer<JigsawImageService.ProcessingStage> stages;

    DatasetAnnotationImageStages(
            Consumer<String> progressListener,
            Consumer<JigsawImageService.ProcessingStage> stages) {
        this.progressListener = Objects.requireNonNull(progressListener, "progressListener");
        this.stages = Objects.requireNonNull(stages, "stages");
    }

    AnnotationData.BoardPieceTraceReport process(BoardStageInput input) throws IOException {
        return process(input, null);
    }

    AnnotationData.BoardPieceTraceReport process(BoardStageInput input, JigsawImageService.GridHint correctedGrid)
            throws IOException {
        Mat photo = input.photo();
        AnnotationData.Annotations annotations = input.annotations();
        PerspectiveCropper.RectifiedRegion rectified = input.rectified();
        Mat foregroundMask = input.foregroundMask();
        Path outputDirectory = input.outputDirectory();

        stages.accept(JigsawImageService.ProcessingStage.PREPARE_BOARD);
        progressListener.accept("Saving board crop and scaled annotation previews...");
        Point[] boardCorners = DatasetAnnotationTool.toOpenCvPoints(annotations.board());
        BoardCut cut = input.boardCut().await();
        Mat board = cut.board();
        Mat boardWithoutBackground = cut.withoutBackground();
        Mat occlusionMask = cut.occlusionMask();
        LoosePieceDetectionPipeline.PieceSizeEstimate boardPieceSize = cut.pieceSize();
        AnnotationData.BoardPieceTraceReport boardTrace;
        Mat correctedReference = null;
        try {
            OpenCvImages.writeImage(outputDirectory.resolve("board-region.jpg"), board);
            if (occlusionMask != null) {
                OpenCvImages.writeImage(outputDirectory.resolve("board-occlusion-mask.png"), occlusionMask);
            }
            boolean refine = annotations.referenceCorners() != null || annotations.referenceImage() != null;
            if (refine) {
                writeReferenceImage(photo, annotations, outputDirectory);
                correctedReference = refineBoardForeground(
                        boardWithoutBackground, occlusionMask, boardPieceSize, outputDirectory);
            }
            if (occlusionMask != null) {
                clearOcclusionAlpha(boardWithoutBackground, occlusionMask);
            }
            writeBoardCutout(boardWithoutBackground, refine, outputDirectory);
            Mat boardForegroundMask = new Mat();
            try {
                Core.extractChannel(boardWithoutBackground, boardForegroundMask, 3);
                List<AnnotationData.PieceCandidateAnnotation> strays = LooseCandidateFilter.notMatchingArtwork(
                        board, correctedReference, annotations.pieceCandidates(), boardCorners);
                Mat puzzleForegroundMask = excludeLooseCandidatesFromBoardMask(
                        boardForegroundMask,
                        annotations.pieceCandidates().stream()
                                .filter(piece -> input.confirmedLooseIds().contains(piece.id())
                                        || strays.contains(piece))
                                .toList(),
                        input.confirmedLooseIds(),
                        boardCorners);
                try {
                    if (occlusionMask != null) {
                        puzzleForegroundMask.setTo(new Scalar(0), occlusionMask);
                    }
                    stages.accept(JigsawImageService.ProcessingStage.TRACE_BOARD);
                    boardTrace = writeBoardPieceTraces(
                            board, boardForegroundMask, puzzleForegroundMask, boardPieceSize, outputDirectory,
                            input.outlineAlgorithm(), occlusionMask, annotations.confirmedPieceCount(),
                            annotations.nominalPieceCount(), correctedGrid);
                } finally {
                    puzzleForegroundMask.release();
                }
            } finally {
                boardForegroundMask.release();
            }
        } finally {
            if (correctedReference != null) {
                correctedReference.release();
            }
        }

        stages.accept(JigsawImageService.ProcessingStage.WRITE_PREVIEWS);
        MatOfPoint rectifiedContour = new MatOfPoint(rectified.includedPolygon());
        Mat rectifiedLooseMask = null;
        Mat rectifiedLoose = null;
        Mat backgroundRemoved = null;
        try {
            rectifiedLooseMask = polygonMask(
                    rectified.image().rows(), rectified.image().cols(), rectifiedContour, null);
            rectifiedLoose = new Mat(
                    rectified.image().rows(), rectified.image().cols(), rectified.image().type(),
                    new Scalar(127, 127, 127));
            backgroundRemoved = transparentImage(rectified.image(), foregroundMask);
            rectified.image().copyTo(rectifiedLoose, rectifiedLooseMask);
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-rectified.jpg"), rectifiedLoose);
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-background-removed.png"), backgroundRemoved);
        } finally {
            rectifiedContour.release();
            if (rectifiedLooseMask != null) {
                rectifiedLooseMask.release();
            }
            if (rectifiedLoose != null) {
                rectifiedLoose.release();
            }
            if (backgroundRemoved != null) {
                backgroundRemoved.release();
            }
        }

        Mat preview = OpenCvImages.createPreview(photo);
        MatOfPoint boardContour = null;
        MatOfPoint looseContour = null;
        Mat looseMask = null;
        Mat loosePhoto = null;
        try {
            double scaleX = (double) preview.cols() / photo.cols();
            double scaleY = (double) preview.rows() / photo.rows();
            boardContour = scaledContour(annotations.board(), scaleX, scaleY);
            looseContour = scaledContour(annotations.loosePieceRegion(), scaleX, scaleY);
            looseMask = polygonMask(preview.rows(), preview.cols(), looseContour, boardContour);
            loosePhoto = new Mat(preview.rows(), preview.cols(), preview.type(), new Scalar(127, 127, 127));
            preview.copyTo(loosePhoto, looseMask);
            Imgproc.polylines(preview, List.of(boardContour), true, new Scalar(0, 140, 255), 3);
            Imgproc.polylines(preview, List.of(looseContour), true, new Scalar(255, 180, 0), 3);
            for (AnnotationData.PieceCandidateAnnotation piece : annotations.pieceCandidates()) {
                MatOfPoint polygon = scaledContour(piece.polygon(), scaleX, scaleY);
                try {
                    Imgproc.polylines(preview, List.of(polygon), true, new Scalar(0, 220, 0), 1);
                } finally {
                    polygon.release();
                }
            }
            if (annotations.referenceCorners() != null || annotations.referenceImage() != null) {
                if (annotations.referenceCorners() != null) {
                    MatOfPoint referenceContour = scaledContour(annotations.referenceCorners(), scaleX, scaleY);
                    try {
                        Imgproc.polylines(preview, List.of(referenceContour), true, new Scalar(0, 220, 0), 3);
                    } finally {
                        referenceContour.release();
                    }
                } else {
                    Imgproc.rectangle(preview, scaledBounds(annotations.referenceImage(), scaleX, scaleY),
                            new Scalar(0, 220, 0), 3);
                }
            }
            if (annotations.referenceObjectCorners() != null) {
                MatOfPoint objectContour = scaledContour(
                        annotations.referenceObjectCorners(), scaleX, scaleY);
                try {
                    Imgproc.polylines(preview, List.of(objectContour), true, new Scalar(0, 80, 255), 3);
                } finally {
                    objectContour.release();
                }
            }
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-excluding-board.jpg"), loosePhoto);
            OpenCvImages.writeImage(outputDirectory.resolve("annotations-preview.jpg"), preview);
        } finally {
            if (boardContour != null) {
                boardContour.release();
            }
            if (looseContour != null) {
                looseContour.release();
            }
            if (looseMask != null) {
                looseMask.release();
            }
            if (loosePhoto != null) {
                loosePhoto.release();
            }
            preview.release();
        }
        return boardTrace;
    }

    /** Confirmed-loose pieces also lose a thin margin, so their anti-aliased rim is not left behind. */
    static Mat excludeLooseCandidatesFromBoardMask(
            Mat foregroundMask,
            List<AnnotationData.PieceCandidateAnnotation> candidates,
            Set<String> confirmedLooseIds,
            Point[] boardCorners) {
        if (foregroundMask.empty() || foregroundMask.channels() != 1
                || candidates == null || boardCorners == null || boardCorners.length != 4) {
            throw new IllegalArgumentException(
                    "Board-mask refinement requires a foreground mask, loose-piece candidates, and four board corners.");
        }
        if (candidates.isEmpty()) {
            return foregroundMask.clone();
        }

        MatOfPoint2f sourceCorners = new MatOfPoint2f(boardCorners);
        MatOfPoint2f boardCornersOutput = new MatOfPoint2f(
                new Point(0, 0),
                new Point(foregroundMask.cols() - 1, 0),
                new Point(foregroundMask.cols() - 1, foregroundMask.rows() - 1),
                new Point(0, foregroundMask.rows() - 1));
        MatOfPoint2f boardSourceContour = new MatOfPoint2f(boardCorners);
        Mat sourceToBoard = Imgproc.getPerspectiveTransform(sourceCorners, boardCornersOutput);
        Mat exclusions = Mat.zeros(foregroundMask.rows(), foregroundMask.cols(), foregroundMask.type());
        Mat includeMask = new Mat();
        Mat puzzleMask = new Mat();
        try {
            for (AnnotationData.PieceCandidateAnnotation candidate : candidates) {
                if (candidate.polygon() == null || candidate.polygon().size() < 3) {
                    throw new IllegalArgumentException(
                            "Loose-piece candidate " + candidate.id() + " has no usable source polygon.");
                }
                Point[] sourcePoints = DatasetAnnotationTool.toOpenCvPoints(candidate.polygon());
                double centerX = 0;
                double centerY = 0;
                for (Point point : sourcePoints) {
                    centerX += point.x / sourcePoints.length;
                    centerY += point.y / sourcePoints.length;
                }
                if (Imgproc.pointPolygonTest(boardSourceContour, new Point(centerX, centerY), false) < 0) {
                    continue;
                }
                MatOfPoint2f sourcePolygon = new MatOfPoint2f(sourcePoints);
                MatOfPoint2f boardPolygon = new MatOfPoint2f();
                MatOfPoint exclusionPolygon = null;
                try {
                    Core.perspectiveTransform(sourcePolygon, boardPolygon, sourceToBoard);
                    exclusionPolygon = new MatOfPoint(boardPolygon.toArray());
                    Imgproc.fillPoly(exclusions, List.of(exclusionPolygon), new Scalar(255));
                    if (confirmedLooseIds.contains(candidate.id())) {
                        int margin = Math.max(5, (int) Math.sqrt(Imgproc.contourArea(exclusionPolygon)) / 10);
                        Imgproc.polylines(exclusions, List.of(exclusionPolygon), true, new Scalar(255), margin);
                    }
                } finally {
                    sourcePolygon.release();
                    boardPolygon.release();
                    if (exclusionPolygon != null) {
                        exclusionPolygon.release();
                    }
                }
            }
            Core.bitwise_not(exclusions, includeMask);
            Core.bitwise_and(foregroundMask, includeMask, puzzleMask);
            return puzzleMask;
        } catch (RuntimeException | Error exception) {
            puzzleMask.release();
            throw exception;
        } finally {
            sourceCorners.release();
            boardCornersOutput.release();
            boardSourceContour.release();
            sourceToBoard.release();
            exclusions.release();
            includeMask.release();
        }
    }

    private void writeReferenceImage(Mat photo, AnnotationData.Annotations annotations, Path outputDirectory)
            throws IOException {
        Path output = outputDirectory.resolve("reference-image.jpg");
        if (annotations.referenceCorners() == null) {
            Mat reference = photo.submat(toOpenCvRectangle(annotations.referenceImage()));
            try {
                OpenCvImages.writeImage(output, reference);
            } finally {
                reference.release();
            }
            return;
        }
        CurvedReferenceRectifier.Result rectification = CurvedReferenceRectifier.rectify(
                photo, DatasetAnnotationTool.toOpenCvPoints(annotations.referenceCorners()));
        try {
            progressListener.accept(rectification.dewarped()
                    ? "Detected printed-artwork boundaries and aligned them to the crop edges."
                    : "Printed-artwork boundary detection was uncertain; using perspective-corrected reference image.");
            OpenCvImages.writeImage(output, rectification.image());
        } finally {
            rectification.image().release();
        }
    }

    private Mat refineBoardForeground(Mat boardWithoutBackground, Mat occlusionMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Path outputDirectory)
            throws IOException {
        stages.accept(JigsawImageService.ProcessingStage.REFINE_BOARD);
        progressListener
                .accept("Refining the board cutout against the reference image (this takes a minute or two)...");
        Mat board = OpenCvImages.readColor(outputDirectory.resolve("board-region.jpg"));
        Mat reference = null;
        try {
            reference = OpenCvImages.readColor(outputDirectory.resolve("reference-image.jpg"));
            BoardForegroundRefiner.Result result = BoardForegroundRefiner.refine(
                    board, boardWithoutBackground, reference, pieceSize, occlusionMask);
            Path correctedPath = outputDirectory.resolve("reference-image-board-corrected.jpg");
            try {
                writeRefinementEvidence(boardWithoutBackground, result, outputDirectory);
                if (result.correctedReference() == null) {
                    Files.deleteIfExists(correctedPath);
                    progressListener.accept("Board refinement was unavailable or uncertain; keeping the original "
                            + "reference image and cutout. " + result.note());
                    return null;
                }
                if (result.mask() != null) {
                    Core.insertChannel(result.mask(), boardWithoutBackground, 3);
                }
                OpenCvImages.writeImage(correctedPath, result.correctedReference());
                progressListener.accept((result.mask() == null
                        ? "Keeping the original board cutout; created a color-corrected reference. "
                        : "Refined the board cutout and created a color-corrected reference. ") + result.note());
                return result.correctedReference();
            } catch (IOException | RuntimeException | Error exception) {
                if (result.correctedReference() != null) {
                    result.correctedReference().release();
                }
                throw exception;
            } finally {
                if (result.mask() != null) {
                    result.mask().release();
                }
                if (result.rejectedProposal() != null) {
                    result.rejectedProposal().release();
                }
            }

        } finally {
            board.release();
            if (reference != null) {
                reference.release();
            }
        }
    }

    /**
     * Writes the final board cutout. After refinement it has the pixels of the refined evidence image, so that file is
     * copied instead of encoding the full board again.
     */
    static void writeBoardCutout(Mat cutout, boolean refinementEvidenceWritten, Path output) throws IOException {
        Path target = output.resolve("board-region-background-removed.png");
        if (refinementEvidenceWritten) {
            Files.copy(output.resolve("board-reference-refined.png"), target, StandardCopyOption.REPLACE_EXISTING);
        } else {
            OpenCvImages.writeImage(target, cutout);
        }
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the receiver; its returned Mat is the same object.")
    static void writeRefinementEvidence(Mat original, BoardForegroundRefiner.Result result, Path output)
            throws IOException {
        Mat alpha = new Mat();
        Mat refined = new Mat();
        Mat changes = new Mat();
        Mat uncertain = new Mat();
        Mat partial = new Mat();
        Mat unavailable = new Mat();
        try {
            Path originalPath = output.resolve("board-reference-original.png");
            Path refinedPath = output.resolve("board-reference-refined.png");
            OpenCvImages.writeImage(originalPath, original);
            Core.extractChannel(original, alpha, 3);
            if (result.mask() != null) {
                original.copyTo(refined);
                Core.insertChannel(result.mask(), refined, 3);
                Core.compare(alpha, result.mask(), changes, Core.CMP_NE);
                changes.copyTo(uncertain);
                Core.inRange(alpha, new Scalar(1), new Scalar(254), partial);
                Core.bitwise_or(uncertain, partial, uncertain);
                Core.inRange(result.correctedReference(), new Scalar(0, 0, 0), new Scalar(3, 3, 3), unavailable);
                Core.bitwise_or(uncertain, unavailable, uncertain);
            } else {
                changes.create(alpha.size(), CvType.CV_8U);
                changes.setTo(new Scalar(0));
                uncertain.create(alpha.size(), CvType.CV_8U);
                uncertain.setTo(new Scalar(255));
            }
            if (result.mask() != null) {
                OpenCvImages.writeImage(refinedPath, refined);
            } else {
                Files.copy(originalPath, refinedPath, StandardCopyOption.REPLACE_EXISTING);
            }
            OpenCvImages.writeImage(output.resolve("board-reference-changes.png"), changes);
            OpenCvImages.writeImage(output.resolve("board-reference-uncertainty.png"), uncertain);
            Path proposalPath = output.resolve("board-reference-rejected-proposal.png");
            if (result.rejectedProposal() != null) {
                Mat proposal = original.clone();
                try {
                    Core.insertChannel(result.rejectedProposal(), proposal, 3);
                    OpenCvImages.writeImage(proposalPath, proposal);
                } finally {
                    proposal.release();
                }
            } else {
                Files.deleteIfExists(proposalPath);
            }
            Map<String, Object> report = new LinkedHashMap<>(result.report());
            report.put("reason", result.note());
            report.put("inputs", List.of("board-region.jpg", "reference-image.jpg", "board-reference-original.png"));
            report.put("outputs", List.of("board-reference-refined.png", "board-reference-changes.png",
                    "board-reference-uncertainty.png"));
            if (result.rejectedProposal() != null) {
                report.put("rejectedProposal", "board-reference-rejected-proposal.png");
            }
            report.put("boardWidth", original.cols());
            report.put("boardHeight", original.rows());
            report.put("changedPixels", Core.countNonZero(changes));
            report.put("uncertainPixels", Core.countNonZero(uncertain));
            report.put("uncertaintyMeaning",
                    "Changed pixels require review; partial original alpha and near-black reference pixels "
                            + "(a conservative unknown-coverage proxy) are preserved. "
                            + "All pixels are marked when refinement was unavailable.");
            REFINEMENT_JSON.writeValue(output.resolve("board-reference-quality.json").toFile(), report);
        } finally {
            unavailable.release();
            partial.release();
            uncertain.release();
            changes.release();
            refined.release();
            alpha.release();
        }
    }

    private AnnotationData.BoardPieceTraceReport writeBoardPieceTraces(
            Mat board,
            Mat foregroundMask,
            Mat outlineForegroundMask,
            LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize,
            Path outputDirectory, JigsawImageService.BoardOutlineAlgorithm outlineAlgorithm,
            Mat occlusionMask, Integer knownCount, Integer nominalCount, JigsawImageService.GridHint correctedGrid)
            throws IOException {
        BoardAnalysis.Result analysis = BoardAnalysis.analyze(
                board, foregroundMask, outlineForegroundMask, occlusionMask, pieceSize, knownCount, nominalCount,
                correctedGrid, progressListener);
        PlacedPieceOutliner.Result outlines = analysis.grid();
        BoardPieceTracer.TraceResult result = analysis.traces();
        AnnotationData.PuzzleProgress puzzleProgress = outlines.columns() == 0
                ? null
                : new AnnotationData.PuzzleProgress(
                        outlines.columns(), outlines.rows(), outlines.totalPieces(), outlines.placedPieces());
        progressListener.accept(puzzleProgress == null
                ? (knownCount == null && nominalCount == null
                        ? "No piece grid was found; the piece count is unknown and only gap edges are outlined."
                        : "No feasible rectangular grid was found for the supplied piece count; only gap edges are outlined.")
                : String.format("Puzzle: about %d pieces (%d x %d). Confidently placed: %d (%d%%), "
                        + "not confidently placed: %d.",
                        puzzleProgress.totalPieces(), puzzleProgress.columns(), puzzleProgress.rows(),
                        puzzleProgress.placedPieces(),
                        Math.round(100.0 * puzzleProgress.placedPieces() / puzzleProgress.totalPieces()),
                        puzzleProgress.totalPieces() - puzzleProgress.placedPieces()));
        if (correctedGrid != null && puzzleProgress != null) {
            progressListener
                    .accept("Grid dimensions were independently supplied; seams and occupancy remain estimates.");
        } else if (knownCount != null && puzzleProgress != null) {
            progressListener.accept("Grid dimensions are an unverified estimate based on the supplied count "
                    + "and board aspect ratio.");
        }
        if (correctedGrid == null && nominalCount != null && puzzleProgress != null) {
            progressListener.accept("Grid dimensions are unverified, based on the approximate count, "
                    + "board aspect ratio and available seam evidence.");
        }
        if (outlines.uncertainPieces() > 0) {
            progressListener.accept("Occupancy is uncertain for " + outlines.uncertainPieces()
                    + " grid cells; the saved placed count includes only confidently occupied cells.");
        }
        if (occlusionMask != null && Core.countNonZero(occlusionMask) > 0) {
            progressListener.accept("The selected reference object occludes board pixels; affected cells remain "
                    + "unknown. Move the box outside the assembled border and reannotate for a complete assessment.");
        }
        Mat gapOutline = BoardPieceTracer.createObservedGapOutline(
                board, outlineForegroundMask, outlines.seams(), outlines.columns(), outlines.rows());
        List<AnnotationData.BoardPieceTraceAnnotation> traces = new ArrayList<>();
        List<AnnotationData.BoardPieceTraceAnnotation> gaps = new ArrayList<>();
        try {
            for (int index = 0; index < result.traces().size(); index++) {
                BoardPieceTracer.BoundaryTrace trace = result.traces().get(index);
                traces.add(new AnnotationData.BoardPieceTraceAnnotation(
                        String.format("placed-piece-%04d", index + 1),
                        new AnnotationData.PixelBounds(
                                trace.bounds().x, trace.bounds().y,
                                trace.bounds().width, trace.bounds().height),
                        toPixelPoints(trace.polygon()),
                        trace.confidence()));
            }
            for (int index = 0; index < result.gaps().size(); index++) {
                BoardPieceTracer.BoundaryTrace gap = result.gaps().get(index);
                gaps.add(new AnnotationData.BoardPieceTraceAnnotation(
                        String.format("missing-slot-%04d", index + 1),
                        new AnnotationData.PixelBounds(
                                gap.bounds().x, gap.bounds().y,
                                gap.bounds().width, gap.bounds().height),
                        toPixelPoints(gap.polygon()),
                        gap.confidence()));
            }
            Files.createDirectories(outputDirectory);
            OpenCvImages.writeImage(outputDirectory.resolve("board-foreground-mask.png"), outlineForegroundMask);
            if (occlusionMask != null) {
                OpenCvImages.writeImage(outputDirectory.resolve("board-occlusion-mask.png"), occlusionMask);
            }
            OpenCvImages.writeImage(outputDirectory.resolve("board-gap-outline.png"), gapOutline);
            writeSeams(outputDirectory.resolve("board-seams.png"), board, outlines.seams());
            if (outlineAlgorithm == JigsawImageService.BoardOutlineAlgorithm.INTERLOCK_PHOTO) {
                writeExperimentalOutlines(board, outlineForegroundMask, outlines, outputDirectory);
            }
            return new AnnotationData.BoardPieceTraceReport(
                    board.cols(),
                    board.rows(),
                    pieceSize == null
                            ? null
                            : new AnnotationData.EstimatedPieceSize(pieceSize.width(), pieceSize.height()),
                    (result.note() == null ? "" : result.note())
                            + (puzzleProgress == null ? "" : " Grid inferred from board image seams.")
                            + (outlines.uncertainPieces() == 0
                                    ? ""
                                    : " Occupancy uncertain for " + outlines.uncertainPieces()
                                            + " grid cells; placed count includes only confidently occupied cells."),
                    puzzleProgress,
                    List.copyOf(traces),
                    List.copyOf(gaps),
                    puzzleProgress == null ? null : com.jigsaw.solver.image.PuzzleReadiness.GridProvenance.INFERRED);
        } finally {
            gapOutline.release();
        }
    }

    private void writeExperimentalOutlines(Mat board, Mat foreground, PlacedPieceOutliner.Result initial,
            Path output) throws IOException {
        progressListener.accept("Generating experimental interlock preview; solver inputs are unchanged.");
        var result = ExperimentalPlacedOutliner.trace(board, foreground, initial);
        com.fasterxml.jackson.databind.node.ObjectNode json = REFINEMENT_JSON.valueToTree(result);
        json.put("algorithm", "interlock-photo");
        json.put("warning",
                "Experimental candidates may be missing or incorrect; they are not solver inputs.");
        REFINEMENT_JSON.writeValue(output.resolve("board-interlock-outlines.json").toFile(), json);
        Mat preview = board.clone();
        try {
            for (var outline : result.outlines()) {
                var polygon = outline.polygon();
                for (int i = 0; i < polygon.size(); i++) {
                    var first = polygon.get(i);
                    var second = polygon.get((i + 1) % polygon.size());
                    Imgproc.line(preview, new Point(first.x(), first.y()), new Point(second.x(), second.y()),
                            new Scalar(255, 255, 0), 1);
                }
            }
            OpenCvImages.writeImage(output.resolve("board-interlock-preview.png"), preview);
        } finally {
            preview.release();
        }
    }

    private static void writeSeams(Path path, Mat board, List<Point[]> seams) throws IOException {
        Mat image = Mat.zeros(board.rows(), board.cols(), CvType.CV_8UC1);
        try {
            for (Point[] seam : seams) {
                for (int i = 1; i < seam.length; i++) {
                    Imgproc.line(image, seam[i - 1], seam[i], new Scalar(255), 1);
                }
            }
            OpenCvImages.writeImage(path, image);
        } finally {
            image.release();
        }
    }

    private static LoosePieceDetectionPipeline.PieceSizeEstimate boardPieceSize(
            Mat board, Point[] boardInWorkspace, AnnotationData.EstimatedPieceSize workspacePieceSize) {
        if (workspacePieceSize == null) {
            return null;
        }
        double workspaceWidth = (distance(boardInWorkspace[0], boardInWorkspace[1])
                + distance(boardInWorkspace[3], boardInWorkspace[2])) / 2;
        double workspaceHeight = (distance(boardInWorkspace[0], boardInWorkspace[3])
                + distance(boardInWorkspace[1], boardInWorkspace[2])) / 2;
        if (workspaceWidth <= 0 || workspaceHeight <= 0) {
            return null;
        }
        return new LoosePieceDetectionPipeline.PieceSizeEstimate(
                Math.max(1, (int) Math.round(workspacePieceSize.width() * board.cols() / workspaceWidth)),
                Math.max(1, (int) Math.round(workspacePieceSize.height() * board.rows() / workspaceHeight)));
    }

    private static double distance(Point first, Point second) {
        return Math.hypot(first.x - second.x, first.y - second.y);
    }

    private static Mat polygonMask(
            int rows, int columns, MatOfPoint includedContour, MatOfPoint excludedContour) {
        Mat mask = Mat.zeros(rows, columns, CvType.CV_8UC1);
        try {
            Imgproc.fillPoly(mask, List.of(includedContour), new Scalar(255));
            if (excludedContour != null) {
                Imgproc.fillPoly(mask, List.of(excludedContour), new Scalar(0));
            }
            return mask;
        } catch (RuntimeException | Error exception) {
            mask.release();
            throw exception;
        }
    }

    private static Mat transparentImage(Mat image, Mat alpha) {
        List<Mat> channels = new ArrayList<>();
        Mat alphaChannel = null;
        Mat rgba = null;
        try {
            Core.split(image, channels);
            alphaChannel = alpha.clone();
            channels.add(alphaChannel);
            rgba = new Mat();
            Core.merge(channels, rgba);
            Mat result = rgba;
            rgba = null;
            return result;
        } finally {
            if (rgba != null) {
                rgba.release();
            }
            if (alphaChannel != null) {
                channels.remove(alphaChannel);
                alphaChannel.release();
            }
            channels.forEach(Mat::release);
        }
    }

    private static void clearOcclusionAlpha(Mat rgba, Mat occlusionMask) {
        Mat alpha = new Mat();
        try {
            Core.extractChannel(rgba, alpha, 3);
            alpha.setTo(new Scalar(0), occlusionMask);
            Core.insertChannel(alpha, rgba, 3);
        } finally {
            alpha.release();
        }
    }

    private static List<AnnotationData.PixelPoint> toPixelPoints(Point[] points) {
        return java.util.Arrays.stream(points)
                .map(point -> new AnnotationData.PixelPoint(
                        (int) Math.round(point.x), (int) Math.round(point.y)))
                .toList();
    }

    private static MatOfPoint scaledContour(
            List<AnnotationData.PixelPoint> points, double scaleX, double scaleY) {
        return new MatOfPoint(points.stream()
                .map(point -> new Point(point.x() * scaleX, point.y() * scaleY))
                .toArray(Point[]::new));
    }

    private static Rect scaledBounds(
            AnnotationData.PixelBounds bounds, double scaleX, double scaleY) {
        int left = (int) Math.round(bounds.x() * scaleX);
        int top = (int) Math.round(bounds.y() * scaleY);
        int right = (int) Math.round((bounds.x() + bounds.width()) * scaleX);
        int bottom = (int) Math.round((bounds.y() + bounds.height()) * scaleY);
        return new Rect(left, top, Math.max(1, right - left), Math.max(1, bottom - top));
    }

    private static Rect toOpenCvRectangle(AnnotationData.PixelBounds bounds) {
        return new Rect(bounds.x(), bounds.y(), bounds.width(), bounds.height());
    }

    /**
     * Cuts the board out on a new thread, so it can overlap piece slicing. A new thread also starts with OpenCV's
     * default random state, which GrabCut depends on.
     */
    static PendingBoardCut startBoardCut(
            Mat photo,
            List<AnnotationData.PixelPoint> board,
            PerspectiveCropper.RectifiedRegion rectified,
            AnnotationData.EstimatedPieceSize estimatedPieceSize,
            Point[] objectCorners) {
        Point[] boardCorners = DatasetAnnotationTool.toOpenCvPoints(board);
        Point[] boardInWorkspace = rectified.excludedPolygon();
        FutureTask<BoardCut> task = new FutureTask<>(() -> {
            Mat cropped = PerspectiveCropper.rectify(photo, boardCorners);
            Mat occlusionMask = null;
            Mat withoutBackground = null;
            try {
                LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize = boardPieceSize(cropped, boardInWorkspace,
                        estimatedPieceSize);
                if (objectCorners != null) {
                    occlusionMask = BoardOcclusionMask.project(
                            boardCorners, objectCorners, cropped.cols(), cropped.rows());
                }
                withoutBackground = new BoardBackgroundRemover()
                        .remove(cropped, photo, boardCorners, pieceSize, objectCorners);
                BoardCut result = new BoardCut(cropped, pieceSize, withoutBackground, occlusionMask);
                withoutBackground = null;
                occlusionMask = null;
                return result;
            } catch (RuntimeException | Error exception) {
                cropped.release();
                if (withoutBackground != null) {
                    withoutBackground.release();
                }
                if (occlusionMask != null) {
                    occlusionMask.release();
                }
                throw exception;
            }
        });
        Thread thread = new Thread(task, "board-cut");
        thread.start();
        return new PendingBoardCut(thread, task);
    }

    /** The pending cut owns these images; accessors borrow them until it is closed. */
    record BoardCut(Mat board, LoosePieceDetectionPipeline.PieceSizeEstimate pieceSize, Mat withoutBackground,
            Mat occlusionMask) {
    }

    /** Closing waits for the thread, which reads the photo, and releases the result. */
    record PendingBoardCut(Thread thread, FutureTask<BoardCut> task) implements AutoCloseable {
        // Propagate the original worker failure unchanged.
        @SuppressWarnings("PMD.PreserveStackTrace")
        @SuppressFBWarnings(value = "THROWS_METHOD_THROWS_RUNTIMEEXCEPTION", justification = "Runtime worker failures are rethrown unchanged; checked causes are wrapped below.")
        BoardCut await() {
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        return task.get();
                    } catch (InterruptedException exception) {
                        interrupted = true;
                    } catch (ExecutionException exception) {
                        Throwable cause = exception.getCause();
                        if (cause instanceof Error error) {
                            throw error;
                        }
                        if (cause instanceof RuntimeException runtimeException) {
                            throw runtimeException;
                        }
                        throw new IllegalStateException("Board-cut worker failed.", cause);
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }

        @Override
        public void close() {
            boolean interrupted = false;
            while (thread.isAlive()) {
                try {
                    thread.join();
                } catch (InterruptedException exception) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            try {
                BoardCut cut = await();
                cut.board().release();
                cut.withoutBackground().release();
                if (cut.occlusionMask() != null) {
                    cut.occlusionMask().release();
                }
            } catch (RuntimeException | Error ignored) {
                // Already reported by await(), or superseded by the failure that skipped it.
            }
        }
    }

    record BoardStageInput(
            Mat photo,
            AnnotationData.Annotations annotations,
            PerspectiveCropper.RectifiedRegion rectified,
            Mat foregroundMask,
            Path outputDirectory,
            PendingBoardCut boardCut,
            Set<String> confirmedLooseIds,
            JigsawImageService.BoardOutlineAlgorithm outlineAlgorithm) {
        BoardStageInput {
            Objects.requireNonNull(photo, "photo");
            Objects.requireNonNull(annotations, "annotations");
            Objects.requireNonNull(rectified, "rectified");
            Objects.requireNonNull(foregroundMask, "foregroundMask");
            Objects.requireNonNull(outputDirectory, "outputDirectory");
            Objects.requireNonNull(outlineAlgorithm, "outlineAlgorithm");
        }
    }
}
