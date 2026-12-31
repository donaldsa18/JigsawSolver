package com.jigsaw.solver.image;

import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPreview;
import com.jigsaw.solver.image.JigsawImageService.AnnotationRegions;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer.BoundaryTrace;
import com.jigsaw.solver.image.internal.board.BoardForegroundRefiner;
import com.jigsaw.solver.image.internal.board.PlacedPieceOutliner;
import org.junit.jupiter.api.Test;
import org.opencv.core.Point;
import org.opencv.core.Rect;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MutableValueImmutabilityTest {
    @Test
    void annotationInputsAndPngBytesAreCopied() {
        List<AnnotationPoint> board = new ArrayList<>(List.of(new AnnotationPoint(1, 2)));
        AnnotationRegions regions = new AnnotationRegions(board, List.of(new AnnotationPoint(3, 4)), null);
        byte[] source = {1, 2, 3};
        AnnotationPreview preview = new AnnotationPreview(source, 12, 8);

        board.clear();
        source[0] = 9;
        byte[] returned = preview.png();
        returned[1] = 9;

        assertEquals(List.of(new AnnotationPoint(1, 2)), regions.board());
        assertThrows(UnsupportedOperationException.class,
                () -> regions.board().add(new AnnotationPoint(5, 6)));
        assertEquals(1, preview.png()[0]);
        assertEquals(2, preview.png()[1]);
    }

    @Test
    void geometryValuesCopyMutablePointsAndBounds() {
        Point[] polygon = {new Point(1, 2)};
        Rect bounds = new Rect(1, 2, 3, 4);
        BoundaryTrace trace = new BoundaryTrace(polygon, bounds, 0.8);
        PlacedPieceOutliner.Result seams =
                new PlacedPieceOutliner.Result(1, 1, 1, List.<Point[]>of(polygon));

        polygon[0].x = 10;
        bounds.x = 10;
        trace.polygon()[0].y = 10;
        trace.bounds().y = 10;
        seams.seams().get(0)[0].x = 10;

        assertEquals(1, trace.polygon()[0].x);
        assertEquals(2, trace.polygon()[0].y);
        assertEquals(1, trace.bounds().x);
        assertEquals(2, trace.bounds().y);
        assertEquals(1, seams.seams().get(0)[0].x);
    }

    @Test
    void resultMapsCopyNestedCollections() {
        List<Map<String, Object>> attempts = new ArrayList<>();
        Map<String, Object> attempt = new LinkedHashMap<>();
        attempt.put("accepted", true);
        attempts.add(attempt);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("calibrationAttempts", attempts);
        BoardForegroundRefiner.Result result = new BoardForegroundRefiner.Result(null, null, "", report);

        attempts.clear();
        attempt.put("accepted", false);

        List<?> copiedAttempts = (List<?>) result.report().get("calibrationAttempts");
        Map<?, ?> copiedAttempt = (Map<?, ?>) copiedAttempts.get(0);
        assertEquals(true, copiedAttempt.get("accepted"));
        assertThrows(UnsupportedOperationException.class, copiedAttempts::clear);
        assertThrows(UnsupportedOperationException.class, copiedAttempt::clear);
    }
}
