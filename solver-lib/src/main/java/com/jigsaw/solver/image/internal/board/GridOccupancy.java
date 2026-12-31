package com.jigsaw.solver.image.internal.board;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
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
        if (foreground == null || foreground.empty() || foreground.channels() != 1
                || columns <= 0 || rows <= 0 || columns > foreground.cols() || rows > foreground.rows()) {
            throw new IllegalArgumentException("Occupancy requires a matching foreground and valid grid.");
        }
        var slots = BoardGridSlots.fullGrid(foreground.cols(), foreground.rows(), columns, rows);
        List<Cell> cells = new ArrayList<>(slots.size());
        for (int index = 0; index < slots.size(); index++) {
            Rect bounds = slots.get(index).bounds();
            int width = Math.max(1, bounds.width / 4);
            int height = Math.max(1, bounds.height / 4);
            Mat center = foreground.submat(new Rect(bounds.x + (bounds.width - width) / 2,
                    bounds.y + (bounds.height - height) / 2, width, height));
            Mat binary = new Mat();
            try {
                Imgproc.threshold(center, binary, 127, 255, Imgproc.THRESH_BINARY);
                double coverage = Core.countNonZero(binary) / (double) binary.total();
                State state = coverage <= 0.25
                        ? State.EMPTY
                        : coverage >= 0.75 ? State.OCCUPIED : State.UNCERTAIN;
                cells.add(new Cell(index / columns, index % columns, state, coverage));
            } finally {
                center.release();
                binary.release();
            }
        }
        return List.copyOf(cells);
    }
}
