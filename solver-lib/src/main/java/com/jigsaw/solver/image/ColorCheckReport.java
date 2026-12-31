package com.jigsaw.solver.image;

import java.util.List;

/** Post-solve artwork measurements, not probabilities or evidence of puzzle correctness. */
public record ColorCheckReport(Status status, String reason, long sampledPixels, Double meanAbsoluteBgrError,
        List<Piece> pieces) {
    public ColorCheckReport {
        pieces = List.copyOf(pieces);
    }

    public enum Status {
        AVAILABLE, UNAVAILABLE
    }

    /** Error is the mean absolute difference per 8-bit BGR channel, in the range 0 to 255. */
    public record Piece(String pieceId, String slotId, Status status, String reason,
            int sampledPixels, Double coverage, Double meanAbsoluteBgrError) {
    }
}
