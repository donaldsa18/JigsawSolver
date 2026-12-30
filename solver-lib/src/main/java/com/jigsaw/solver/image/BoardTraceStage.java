package com.jigsaw.solver.image;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Validates saved board geometry and extracts edge-adjacent slots. The board image is borrowed. */
final class BoardTraceStage {
    private BoardTraceStage() {
    }

    static Result process(DatasetAnnotationTool.BoardPieceTraceReport report, Path artifacts, Mat board)
            throws IOException {
        if (report == null || report.boardWidth() != board.cols() || report.boardHeight() != board.rows()) {
            throw new IOException("Board-piece trace dimensions do not match board-region.jpg.");
        }
        int columns = 0;
        int rows = 0;
        if (report.progress() != null) {
            columns = report.progress().columns();
            rows = report.progress().rows();
            if (columns <= 0 || rows <= 0 || columns > board.cols() || rows > board.rows()) {
                throw new IOException("Board-piece trace contains invalid grid dimensions.");
            }
        }
        DatasetAnnotationTool.EstimatedPieceSize pieceSize = report.estimatedPieceSize();
        if (pieceSize != null) {
            if (pieceSize.width() <= 0 || pieceSize.height() <= 0) {
                throw new IOException("Board-piece trace contains an invalid estimated piece size.");
            }
        } else if (columns > 0) {
            pieceSize = new DatasetAnnotationTool.EstimatedPieceSize(
                    Math.max(1, (int) Math.round((double) board.cols() / columns)),
                    Math.max(1, (int) Math.round((double) board.rows() / rows)));
        }
        if (report.gaps() == null) {
            return new Result(List.of(), List.of(), pieceSize, columns, rows);
        }
        List<BoardPieceTracer.BoundaryTrace> gaps = new ArrayList<>();
        for (DatasetAnnotationTool.BoardPieceTraceAnnotation gap : report.gaps()) {
            if (gap == null || gap.bounds() == null || gap.polygon() == null || gap.polygon().size() < 4) {
                throw new IOException("Board-piece trace contains an incomplete candidate gap.");
            }
            DatasetAnnotationTool.PixelBounds bounds = gap.bounds();
            int x = bounds.x();
            int y = bounds.y();
            int width = bounds.width();
            int height = bounds.height();
            if (x < 0 || y < 0 || width <= 0 || height <= 0
                    || (long) x + width > board.cols() || (long) y + height > board.rows()) {
                throw new IOException("Board-piece trace contains a gap outside the board image.");
            }
            Point[] polygon = new Point[gap.polygon().size()];
            for (int index = 0; index < polygon.length; index++) {
                DatasetAnnotationTool.PixelPoint point = gap.polygon().get(index);
                if (point == null) {
                    throw new IOException("Board-piece trace contains an invalid gap polygon point.");
                }
                if (point.x() < 0 || point.x() >= board.cols() || point.y() < 0 || point.y() >= board.rows()) {
                    throw new IOException("Board-piece trace contains an out-of-bounds gap polygon point.");
                }
                polygon[index] = new Point(point.x(), point.y());
            }
            double confidence = gap.confidence();
            if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) {
                throw new IOException("Board-piece trace contains an invalid gap confidence.");
            }
            gaps.add(new BoardPieceTracer.BoundaryTrace(polygon, new Rect(x, y, width, height), confidence));
        }
        List<BoardPieceTracer.BoundaryTrace> originalGaps = List.copyOf(gaps);
        if (columns == 0) {
            return new Result(List.of(), originalGaps, pieceSize, columns, rows);
        }
        Mat foreground = readForeground(artifacts, board);
        try {
            List<BoardPieceTracer.BoundaryTrace> slots = foreground == null ? List.of()
                    : BoardGridSlots.split(board.cols(), board.rows(), columns, rows, originalGaps, foreground);
            return new Result(slots, originalGaps, pieceSize, columns, rows);
        } finally {
            if (foreground != null) {
                foreground.release();
            }
        }
    }

    /** Returns an owned foreground mask, or null when the outline is absent. */
    static Mat readForeground(Path artifacts, Mat board) throws IOException {
        Path path = artifacts.resolve("board-gap-outline.png");
        if (!Files.isRegularFile(path)) {
            return null;
        }
        Mat image = Imgcodecs.imread(path.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
        try {
            if (image.empty() || image.channels() != 4
                    || image.cols() != board.cols() || image.rows() != board.rows()) {
                throw new IOException("Completed-puzzle outline must match board-region.jpg and have alpha: "
                        + path);
            }
            Mat foreground = new Mat();
            Core.extractChannel(image, foreground, 3);
            return foreground;
        } finally {
            image.release();
        }
    }

    record Result(List<BoardPieceTracer.BoundaryTrace> gaps,
            List<BoardPieceTracer.BoundaryTrace> originalGaps,
            DatasetAnnotationTool.EstimatedPieceSize pieceSize, int columns, int rows) {
        Result {
            gaps = List.copyOf(gaps);
            originalGaps = List.copyOf(originalGaps);
        }
    }
}
