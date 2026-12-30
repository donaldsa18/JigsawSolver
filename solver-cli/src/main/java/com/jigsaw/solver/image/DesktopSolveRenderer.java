package com.jigsaw.solver.image;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.opencv.core.Mat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class DesktopSolveRenderer implements SolveRenderer {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Override
    public void render(Request request) throws IOException {
        Path boardPath = request.artifactDirectory.resolve("board-region.jpg");
        Mat board = Files.isRegularFile(boardPath) ? OpenCvImages.readColor(boardPath) : null;
        try {
            var traces = board == null
                    ? new JigsawImageService.BoardTraceData(List.of(), null)
                    : JigsawImageService.readBoardTraces(
                            JSON.valueToTree(request.annotations.boardTrace()), request.artifactDirectory, board);
            if (!request.matches.isEmpty() && traces.pieceSize() == null) {
                request.progress.accept("Board piece size is unavailable; animation preserves the displayed "
                        + "workspace piece size instead.");
            }
            PerspectiveCropper.WorkspaceMapping mapping = null;
            if (!request.matches.isEmpty()) {
                DatasetAnnotationTool.validateCorners(request.annotations.board(),
                        request.annotations.imageWidth(), request.annotations.imageHeight(), "board");
                DatasetAnnotationTool.validateCorners(request.annotations.loosePieceRegion(),
                        request.annotations.imageWidth(), request.annotations.imageHeight(), "loose-piece area");
                mapping = PerspectiveCropper.boardToWorkspace(
                        DatasetAnnotationTool.toOpenCvPoints(request.annotations.board()),
                        DatasetAnnotationTool.toOpenCvPoints(request.annotations.loosePieceRegion()),
                        board.cols(), board.rows(), request.workspace.cols(), request.workspace.rows());
            }
            SolveAnimation.write(request.output(), request.workspace, board, traces.gaps(), mapping,
                    traces.pieceSize(), request.annotations.estimatedPieceSize(), request.pieces,
                    request.annotations.pieceCandidates(), request.canonicalPieces, request.matches,
                    request.gif() ? SolveAnimation.Format.GIF : SolveAnimation.Format.MP4, request.algorithm(),
                    "synthetic".equals(request.annotations.photo()));
        } finally {
            if (board != null) {
                board.release();
            }
        }
    }
}
