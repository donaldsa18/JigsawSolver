package com.jigsaw.solver.image;

import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Matches and fits pieces against the saved board; input images and piece masks are borrowed. */
final class BoardMatchingStage {
    private BoardMatchingStage() {
    }

    static Result process(Input input, Consumer<String> progress) throws IOException {
        Path boardPath = input.artifacts().resolve("board-region.jpg");
        String referencePath = input.referencePath() == null ? null : input.referencePath().toAbsolutePath().toString();
        if (!Files.isRegularFile(boardPath)) {
            if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                throw new IOException("Zolver requires the saved board image: " + boardPath);
            }
            String note = "Algorithm: " + input.algorithm().cliName()
                    + ". Board-slot matching was skipped because required annotation output is missing: "
                    + boardPath.getFileName()
                    + (referencePath == null ? " No reference image is available." : "")
                    + " " + input.acceptanceThresholds().note();
            var report = new JigsawImageService.BoardSlotReport(
                    null, referencePath, 0, false, note, List.of());
            progress.accept(note);
            return new Result(report, null);
        }

        Mat board = OpenCvImages.readColor(boardPath);
        try {
            if (input.algorithm() == JigsawImageService.SolveAlgorithm.ZOLVER) {
                return ZolverSolveStage.process(input, board, progress);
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
            BoardTraceStage.Result traces = BoardTraceStage.process(input.boardTrace(), input.artifacts(), board);
            BoardSlotMatcher.Result result = new BoardSlotMatcher(input.algorithm()).match(
                    board, input.workspace(), input.reference(), traces.gaps(), input.pieces(),
                    input.canonicalPieces(), input.allowFlipped(), input.acceptanceThresholds(),
                    verifiedAlignment, !input.artworkAvailable() || input.reference() == null);
            List<BoardSlotMatcher.BoardSlotMatch> matches = result.matches();
            List<BoardSlotMatcher.BoardSlotMatch> suggestions = matches.stream()
                    .filter(BoardSlotMatcher.BoardSlotMatch::globallyAssigned).toList();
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
            var report = new JigsawImageService.BoardSlotReport(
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

    record Input(Path artifacts, DatasetAnnotationTool.BoardPieceTraceReport boardTrace,
            Path referencePath, Mat reference, boolean referenceAlreadyAligned,
            DatasetAnnotationTool.ReferenceAlignment alignment, Mat workspace, List<PieceCandidate> pieces,
            Map<String, Mat> canonicalPieces, DatasetAnnotationTool.EstimatedPieceSize workspacePieceSize,
            boolean allowFlipped, BoardSlotMatcher.AcceptanceThresholds acceptanceThresholds,
            JigsawImageService.SolveAlgorithm algorithm, boolean synthetic, boolean artworkAvailable) {
    }

    record Result(JigsawImageService.BoardSlotReport report, BoardTraceStage.Result traces,
            List<BoardSlotMatcher.BoardSlotMatch> suggestions) {
        Result(JigsawImageService.BoardSlotReport report, BoardTraceStage.Result traces) {
            this(report, traces, report.matches().stream()
                    .filter(BoardSlotMatcher.BoardSlotMatch::globallyAssigned).toList());
        }
    }
}
