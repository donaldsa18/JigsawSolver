package com.jigsaw.solver.image.internal.synthetic;

import java.util.List;

/** Real-world sizes, in centimetres, of everything in a generated scene. */
final class SceneDimensions {
    /** Common rectangular desktops, smallest first; the smallest that holds everything is used. */
    static final List<Desk> DESKS = List.of(new Desk(120, 60), new Desk(140, 70), new Desk(160, 80),
            new Desk(180, 80), new Desk(200, 80));
    // Modelled on the IKEA LAGKAPTEN top with ADILS round legs.
    static final double DESK_HEIGHT = 73;
    static final double DESK_THICKNESS = 3;
    static final double DESK_CORNER_RADIUS = 4;
    static final double LEG_DIAMETER = 4;
    static final double LEG_INSET = 7;
    static final double PIECE_THICKNESS = 0.2;
    static final double PIECE_EDGE_MARGIN = 4;
    static final double PIECE_GAP = 0.15;

    private SceneDimensions() {
    }

    static int photoWidth(double megapixels) {
        return 4 * (int) Math.round(Math.sqrt(megapixels * 1_000_000 / 12));
    }

    /** Side of one piece's grid cell, so that finished sizes match retail puzzles (500 pieces: about 49 x 36). */
    static double piecePitch(int pieces) {
        if (pieces <= 100) {
            return 4.2;
        }
        if (pieces <= 200) {
            return 3.0;
        }
        return pieces <= 300 ? 2.4 : 1.9;
    }

    /** Retail box lid, long side first. */
    static Box box(int pieces) {
        if (pieces <= 500) {
            return new Box(33.5, 23, 3.7);
        }
        return pieces <= 1000 ? new Box(37, 27, 5.5) : new Box(43, 30, 6);
    }

    record Desk(double width, double depth) {
    }

    record Box(double length, double width, double height) {
    }
}
