package com.jigsaw.solver.core;

import java.util.Comparator;
import java.util.List;

public final class SuggestionRanker {
    public List<PieceMatch> rank(List<PieceMatch> matches) {
        return matches.stream()
                .sorted(Comparator.comparingDouble(PieceMatch::confidence).reversed()
                        .thenComparing(Comparator.comparingInt(PieceMatch::inlierCount).reversed())
                        .thenComparing(match -> match.piece().id()))
                .toList();
    }
}
