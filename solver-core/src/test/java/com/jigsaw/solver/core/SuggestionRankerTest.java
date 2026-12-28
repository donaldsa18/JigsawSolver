package com.jigsaw.solver.core;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SuggestionRankerTest {
    private final SuggestionRanker ranker = new SuggestionRanker();

    @Test
    void ranksHigherConfidenceFirstAndBreaksTiesDeterministically() {
        PuzzlePiece low = piece("piece-c");
        PuzzlePiece tieLater = piece("piece-b");
        PuzzlePiece tieEarlier = piece("piece-a");

        List<PieceMatch> ranked = ranker.rank(List.of(
                match(low, 0.6, 8),
                match(tieLater, 0.9, 5),
                match(tieEarlier, 0.9, 5)));

        assertEquals(List.of("piece-a", "piece-b", "piece-c"),
                ranked.stream().map(match -> match.piece().id()).toList());
    }

    @Test
    void rejectsCoordinatesOutsideTheImage() {
        assertThrows(IllegalArgumentException.class,
                () -> new NormalizedBounds(0.8, 0, 0.3, 0.2));
    }

    private static PuzzlePiece piece(String id) {
        return new PuzzlePiece(id, new NormalizedBounds(0.1, 0.1, 0.1, 0.1), 12, 0.8);
    }

    private static PieceMatch match(PuzzlePiece piece, double confidence, int inliers) {
        return new PieceMatch(piece, 0.5, 0.5, confidence, inliers);
    }
}
