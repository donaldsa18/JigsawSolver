package com.jigsaw.solver.image.internal.solve;

public record AcceptanceThresholds(double minimumScore, double minimumMargin) {
    public static final AcceptanceThresholds PROVISIONAL_DEFAULTS =
            new AcceptanceThresholds(0.55, 0.01);

    public AcceptanceThresholds {
        if (!Double.isFinite(minimumScore) || minimumScore < 0 || minimumScore > 1
                || !Double.isFinite(minimumMargin) || minimumMargin < 0 || minimumMargin > 1) {
            throw new IllegalArgumentException("Minimum score and margin must be between 0 and 1.");
        }
    }

    public String note() {
        return "Provisional, uncalibrated abstention thresholds: minimum score "
                + minimumScore + ", minimum slot margin " + minimumMargin
                + ". A slot with only one candidate is checked against the score threshold only.";
    }
}
