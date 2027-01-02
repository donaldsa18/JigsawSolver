package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.imgproc.Imgproc;

/** Classifies the central quarter of each grid cell, ignoring translucent overlay pixels. */
public final class GridOccupancy {
    private GridOccupancy() {
    }

    public enum State {
        EMPTY, OCCUPIED, UNCERTAIN
    }

    public record Cell(int row, int column, State state, double coverage) {
    }

    public static List<Cell> classify(Mat foreground, int columns, int rows) {
        return classify(foreground, null, columns, rows);
    }

    public static List<Cell> classify(Mat foreground, Mat occlusion, int columns, int rows) {
        if (foreground == null || foreground.empty() || foreground.channels() != 1
                || columns <= 0 || rows <= 0 || columns > foreground.cols() || rows > foreground.rows()) {
            throw new IllegalArgumentException("Occupancy requires a matching foreground and valid grid.");
        }
        if (occlusion != null && (occlusion.empty() || occlusion.type() != CvType.CV_8UC1
                || occlusion.cols() != foreground.cols() || occlusion.rows() != foreground.rows())) {
            throw new IllegalArgumentException("Occupancy requires a board-sized 8-bit occlusion mask.");
        }
        var slots = BoardGridSlots.fullGrid(foreground.cols(), foreground.rows(), columns, rows);
        List<Cell> cells = new ArrayList<>(slots.size());
        for (int index = 0; index < slots.size(); index++) {
            Rect bounds = slots.get(index).bounds();
            int width = Math.max(1, bounds.width / 4);
            int height = Math.max(1, bounds.height / 4);
            Rect centerBounds = centerSizeBounds(bounds, width, height);
            Mat center = foreground.submat(centerBounds);
            Mat centerOcclusion = occlusion == null ? null : occlusion.submat(centerBounds);
            Mat known = null;
            Mat binary = new Mat();
            try {
                double knownPixels = center.total();
                if (centerOcclusion != null) {
                    knownPixels -= Core.countNonZero(centerOcclusion);
                    if (knownPixels < center.total() * 0.5) {
                        cells.add(new Cell(index / columns, index % columns, State.UNCERTAIN, 0));
                        continue;
                    }
                    known = new Mat();
                    Core.bitwise_not(centerOcclusion, known);
                }
                Imgproc.threshold(center, binary, 127, 255, Imgproc.THRESH_BINARY);
                if (known != null) {
                    Core.bitwise_and(binary, known, binary);
                }
                double coverage = Core.countNonZero(binary) / knownPixels;
                State state = coverage <= 0.25
                        ? State.EMPTY
                        : coverage >= 0.75 ? State.OCCUPIED : State.UNCERTAIN;
                cells.add(new Cell(index / columns, index % columns, state, coverage));
            } finally {
                center.release();
                if (centerOcclusion != null) {
                    centerOcclusion.release();
                }
                if (known != null) {
                    known.release();
                }
                binary.release();
            }
        }
        return List.copyOf(cells);
    }

    private static Rect centerSizeBounds(Rect bounds, int width, int height) {
        return new Rect(bounds.x + (bounds.width - width) / 2,
                bounds.y + (bounds.height - height) / 2, width, height);
    }
}
