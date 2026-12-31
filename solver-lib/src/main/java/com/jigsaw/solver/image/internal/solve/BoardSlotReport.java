package com.jigsaw.solver.image.internal.solve;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.jigsaw.solver.core.AssemblySummary;
import com.jigsaw.solver.core.AssemblyValidation;

public record BoardSlotReport(
        String boardImage,
        String referenceImage,
        int slotCount,
        boolean colorAvailable,
        String note,
        List<BoardSlotMatch> matches,
        @JsonInclude(JsonInclude.Include.NON_NULL) AssemblySummary assembly,
        @JsonInclude(JsonInclude.Include.NON_NULL) AssemblyValidation validation) {
    public BoardSlotReport {
        matches = List.copyOf(matches);
    }

    public BoardSlotReport(String boardImage, String referenceImage, int slotCount, boolean colorAvailable,
            String note, List<BoardSlotMatch> matches, AssemblySummary assembly) {
        this(boardImage, referenceImage, slotCount, colorAvailable, note, matches, assembly, null);
    }

    public BoardSlotReport(String boardImage, String referenceImage, int slotCount, boolean colorAvailable,
            String note, List<BoardSlotMatch> matches) {
        this(boardImage, referenceImage, slotCount, colorAvailable, note, matches, null);
    }
}
