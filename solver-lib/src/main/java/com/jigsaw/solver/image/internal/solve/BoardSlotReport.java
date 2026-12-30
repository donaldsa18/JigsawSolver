package com.jigsaw.solver.image.internal.solve;

import java.util.List;

public record BoardSlotReport(
        String boardImage,
        String referenceImage,
        int slotCount,
        boolean colorAvailable,
        String note,
        List<BoardSlotMatch> matches) {
}
