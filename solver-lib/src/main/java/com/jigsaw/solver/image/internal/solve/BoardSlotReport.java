package com.jigsaw.solver.image.internal.solve;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.jigsaw.solver.core.AssemblySummary;

import java.util.List;

public record BoardSlotReport(
        String boardImage,
        String referenceImage,
        int slotCount,
        boolean colorAvailable,
        String note,
        List<BoardSlotMatch> matches,
        @JsonInclude(JsonInclude.Include.NON_NULL) AssemblySummary assembly) {
    public BoardSlotReport(String boardImage, String referenceImage, int slotCount, boolean colorAvailable,
            String note, List<BoardSlotMatch> matches) {
        this(boardImage, referenceImage, slotCount, colorAvailable, note, matches, null);
    }
}
