package com.jigsaw.solver.image;

import java.io.IOException;
import java.util.Objects;

/** A solve was rejected before assembly; the report explains how to reconcile its inputs. */
public final class PuzzleNotReadyException extends IOException {
    private static final long serialVersionUID = 1L;

    private final PuzzleReadiness readiness;

    public PuzzleNotReadyException(PuzzleReadiness readiness) {
        super(message(Objects.requireNonNull(readiness, "readiness")));
        this.readiness = readiness;
    }

    private static String message(PuzzleReadiness readiness) {
        return "Puzzle not ready: " + readiness.issues().stream()
                .map(issue -> issue.message() + " " + issue.action())
                .collect(java.util.stream.Collectors.joining("; "));
    }

    public PuzzleReadiness readiness() {
        return readiness;
    }
}
