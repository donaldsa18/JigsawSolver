package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.imgcodecs.Imgcodecs;

import com.jigsaw.solver.image.internal.board.BoardGridSlots;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.model.AnnotationData;

/** Validates saved board geometry and extracts edge-adjacent slots. The board image is borrowed. */
public final class BoardTraceStage {
    private BoardTraceStage() {
    }

    static Result process(AnnotationData.BoardPieceTraceReport report, Path artifacts, Mat board)
            throws IOException {
        return process(report, artifacts, board, false);
    }

    static Result process(AnnotationData.BoardPieceTraceReport report, Path artifacts, Mat board,
            boolean individualGaps) throws IOException {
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
        AnnotationData.EstimatedPieceSize pieceSize = report.estimatedPieceSize();
        if (pieceSize != null) {
            if (pieceSize.width() <= 0 || pieceSize.height() <= 0) {
                throw new IOException("Board-piece trace contains an invalid estimated piece size.");
            }
        } else if (columns > 0) {
            pieceSize = new AnnotationData.EstimatedPieceSize(
                    Math.max(1, (int) Math.round((double) board.cols() / columns)),
                    Math.max(1, (int) Math.round((double) board.rows() / rows)));
        }
        if (report.gaps() == null) {
            return new Result(List.of(), List.of(), pieceSize, columns, rows);
        }
        List<BoardPieceTracer.BoundaryTrace> gaps = validateGaps(report, board);
        List<BoardPieceTracer.BoundaryTrace> originalGaps = List.copyOf(gaps);
        if (columns == 0) {
            return new Result(List.of(), originalGaps, pieceSize, columns, rows);
        }
        Mat foreground = readForeground(artifacts, board);
        try {
            List<BoardPieceTracer.BoundaryTrace> slots = foreground == null
                    ? List.of()
                    : BoardGridSlots.split(board.cols(), board.rows(), columns, rows, originalGaps, foreground);
            if (individualGaps) {
                // Individual generated gaps already describe pieces; grid clipping would remove their tabs.
                var frontier = new java.util.HashSet<Long>();
                for (var slot : slots) {
                    frontier.add(cellIndex(slot.bounds(), board.cols(), board.rows(), columns, rows));
                }
                List<BoardPieceTracer.BoundaryTrace> individualSlots = new ArrayList<>();
                for (var gap : originalGaps) {
                    if (frontier.contains(cellIndex(gap.bounds(), board.cols(), board.rows(), columns, rows))) {
                        individualSlots.add(gap);
                    }
                }
                slots = individualSlots;
            }
            return new Result(slots, originalGaps, pieceSize, columns, rows);
        } finally {
            if (foreground != null) {
                foreground.release();
            }
        }
    }

    private static List<BoardPieceTracer.BoundaryTrace> validateGaps(
            AnnotationData.BoardPieceTraceReport report, Mat board) throws IOException {
        List<BoardPieceTracer.BoundaryTrace> gaps = new ArrayList<>();
        for (AnnotationData.BoardPieceTraceAnnotation gap : report.gaps()) {
            if (gap == null || gap.bounds() == null || gap.polygon() == null || gap.polygon().size() < 4) {
                throw new IOException("Board-piece trace contains an incomplete candidate gap.");
            }
            AnnotationData.PixelBounds bounds = gap.bounds();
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
                AnnotationData.PixelPoint point = gap.polygon().get(index);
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
        return gaps;
    }

    private static long cellIndex(Rect bounds, int width, int height, int columns, int rows) {
        int column = Math.min(columns - 1, (int) ((bounds.x + bounds.width / 2.0) * columns / width));
        int row = Math.min(rows - 1, (int) ((bounds.y + bounds.height / 2.0) * rows / height));
        return (long) row * columns + column;
    }

    /** Returns an owned processing mask; legacy runs fall back to preview alpha. */
    public static Mat readForeground(Path artifacts, Mat board) throws IOException {
        Path maskPath = artifacts.resolve("board-foreground-mask.png");
        if (Files.exists(maskPath)) {
            Mat mask = Imgcodecs.imread(maskPath.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
            if (mask.empty() || mask.type() != org.opencv.core.CvType.CV_8UC1
                    || mask.cols() != board.cols() || mask.rows() != board.rows()) {
                mask.release();
                throw new IOException("Board foreground mask must be board-sized 8-bit grayscale: " + maskPath);
            }
            return mask;
        }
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

    public static Mat readOcclusion(Path artifacts, Mat board) throws IOException {
        Path maskPath = artifacts.resolve("board-occlusion-mask.png");
        if (!Files.exists(maskPath)) {
            return null;
        }
        Mat mask = Imgcodecs.imread(maskPath.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
        if (mask.empty() || mask.type() != org.opencv.core.CvType.CV_8UC1
                || mask.cols() != board.cols() || mask.rows() != board.rows()) {
            mask.release();
            throw new IOException("Board occlusion mask must be board-sized 8-bit grayscale: " + maskPath);
        }
        return mask;
    }

    public record Result(List<BoardPieceTracer.BoundaryTrace> gaps,
            List<BoardPieceTracer.BoundaryTrace> originalGaps,
            AnnotationData.EstimatedPieceSize pieceSize, int columns, int rows) {
        public Result {
            gaps = List.copyOf(gaps);
            originalGaps = List.copyOf(originalGaps);
        }
    }
}
