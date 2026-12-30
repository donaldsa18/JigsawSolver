package com.jigsaw.solver.image.internal.solve;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import com.jigsaw.solver.image.internal.model.AnnotationData;
import com.jigsaw.solver.image.internal.opencv.OpenCvImages;
import com.jigsaw.solver.image.internal.run.RunCache;
import com.jigsaw.solver.image.internal.solve.puzzlesolver.PuzzleSolverSolveStage;
import com.jigsaw.solver.image.internal.solve.slot.BoardPlacementRefiner;
import com.jigsaw.solver.image.internal.solve.slot.BoardSlotMatcher;
import com.jigsaw.solver.image.internal.solve.zolver.ZolverSolveStage;
import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Matches and fits pieces against the saved board; input images and piece masks are borrowed. */
public final class BoardMatchingStage {
    private BoardMatchingStage() {
    }

    public static Result process(Input input, Consumer<String> progress) throws IOException {
        return process(input, progress, false);
    }

    public static Result process(Input input, Consumer<String> progress, boolean individualGaps) throws IOException {
        Path boardPath = input.artifacts().resolve("board-region.jpg");
        String referencePath = input.referencePath() == null ? null : input.referencePath().toAbsolutePath().toString();
        if (!Files.isRegularFile(boardPath)) {
            if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                throw new IOException("Zolver requires the saved board image: " + boardPath);
            }
            if (input.algorithm().isContourAssembly()) {
                String label = input.algorithm() == JigsawImageService.SolveAlgorithm.PUZZLESOLVER
                        ? "PuzzleSolver" : input.algorithm().cliName();
                throw new IOException(label + " requires the saved board image: " + boardPath);
            }
            String note = "Algorithm: " + input.algorithm().cliName()
                    + ". Board-slot matching was skipped because required annotation output is missing: "
                    + boardPath.getFileName()
                    + (referencePath == null ? " No reference image is available." : "")
                    + " " + input.acceptanceThresholds().note();
            var report = new BoardSlotReport(
                    null, referencePath, 0, false, note, List.of());
            progress.accept(note);
            return new Result(report, null);
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                return ZolverSolveStage.process(input, board, progress);
            }
            if (input.algorithm().isContourAssembly()) {
                return PuzzleSolverSolveStage.process(input, board, progress);
            }
            var alignment = input.alignment();
            boolean verifiedAlignment = input.referenceAlreadyAligned() && alignment != null
                    && alignment.boardFingerprint() != null && alignment.referenceFingerprint() != null
                    && alignment.boardFingerprint().equals(RunCache.fileFingerprint(boardPath))
                    && alignment.referenceFingerprint().equals(RunCache.fileFingerprint(input.referencePath()));
            if (input.referenceAlreadyAligned() && !verifiedAlignment && input.artworkAvailable()) {
                progress.accept("The saved corrected-reference alignment could not be verified; "
                        + "registering the reference again.");
            }
            if (verifiedAlignment
                    && (board.cols() != input.reference().cols() || board.rows() != input.reference().rows())) {
                throw new IOException("The board-aligned reference dimensions do not match board-region.jpg: "
                        + input.referencePath());
            }
            BoardTraceStage.Result traces = BoardTraceStage.process(
                    input.boardTrace(), input.artifacts(), board, individualGaps);
            BoardSlotMatcher.Result result = new BoardSlotMatcher(input.algorithm()).match(
                    board, input.workspace(), input.reference(), traces.gaps(), input.pieces(),
                    input.canonicalPieces(), input.allowFlipped(), input.acceptanceThresholds(),
                    verifiedAlignment, !input.artworkAvailable() || input.reference() == null);
            List<BoardSlotMatch> matches = result.matches();
            List<BoardSlotMatch> suggestions = matches.stream()
                    .filter(BoardSlotMatch::globallyAssigned).toList();
            String note = "Algorithm: " + input.algorithm().cliName() + ". " + result.note();
            if (traces.columns() == 0) {
                note += " No saved grid is available; edge-only placement matching was skipped.";
            } else if (!Files.isRegularFile(input.artifacts().resolve("board-gap-outline.png"))) {
                note += " The completed-puzzle outline is missing; edge-only placement matching was skipped.";
            } else if (!matches.isEmpty()) {
                Mat foreground = BoardTraceStage.readForeground(input.artifacts(), board);
                try {
                    if (foreground == null) {
                        throw new IOException("The completed-puzzle outline disappeared while solving.");
                    }
                    BoardPlacementRefiner.Result refined = BoardPlacementRefiner.refine(
                            board.cols(), board.rows(), traces.columns(), traces.rows(),
                            traces.originalGaps(), foreground, traces.gaps(), traces.pieceSize(),
                            input.workspacePieceSize(), input.pieces(), input.canonicalPieces(), matches,
                            input.synthetic());
                    matches = refined.matches();
                    suggestions = refined.suggestions();
                    note += " Grid-aligned placement fitting rejected " + refined.rejected()
                            + " suggestions that could not touch a completed edge without overlap.";
                } finally {
                    if (foreground != null) {
                        foreground.release();
                    }
                }
            } else if (traces.gaps().isEmpty()) {
                note += " No empty grid cells adjacent to a completed-puzzle edge were detected.";
            }
            var report = new BoardSlotReport(
                    boardPath.toAbsolutePath().toString(), referencePath,
                    result.slotCount(), result.colorAvailable(), note, matches);
            progress.accept(String.format(
                    "Board-slot matches: %d slots, %d ranked piece/angle candidates; %s",
                    result.slotCount(), matches.size(), note));
            return new Result(report, traces, suggestions);
        } finally {
            board.release();
        }
    }

    public record Input(Path artifacts, AnnotationData.BoardPieceTraceReport boardTrace,
            Path referencePath, Mat reference, boolean referenceAlreadyAligned,
            AnnotationData.ReferenceAlignment alignment, Mat workspace, List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces, AnnotationData.EstimatedPieceSize workspacePieceSize,
            boolean allowFlipped, AcceptanceThresholds acceptanceThresholds,
            JigsawImageService.SolveAlgorithm algorithm, boolean synthetic, boolean artworkAvailable) {
    }

    public record Result(BoardSlotReport report, BoardTraceStage.Result traces,
            List<BoardSlotMatch> suggestions) {
        public Result(BoardSlotReport report, BoardTraceStage.Result traces) {
            this(report, traces, report.matches().stream()
                    .filter(BoardSlotMatch::globallyAssigned).toList());
        }
    }
}
