package com.jigsaw.solver.image.internal.solve;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.image.PuzzleReadiness;
import com.jigsaw.solver.image.internal.board.GridOccupancy;
import com.jigsaw.solver.image.internal.model.AnnotationData;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReadinessViewTest {
    @Test
    void onlyAttributesUncertainCellsToTheReferenceObjectWhenItsMaskOverlapsTheBoard() {
        var source = new PreparedPuzzle.Readiness(null, List.of(), 0, 0, 1, -1, 0,
                new PreparedPuzzle.Capabilities(false, false, false, false, false, false),
                List.of(new PreparedPuzzle.Issue(
                        PreparedPuzzle.IssueCode.UNCERTAIN_OCCUPANCY, "1 grid cells have uncertain occupancy")));
        var annotations = new AnnotationData.Annotations(null, 0, 0, null, null, null, null, null, null);

        var outside = ReadinessView.from(source, annotations, false, false, null, List.of(), null);
        var inside = ReadinessView.from(source, annotations, true, false, null, List.of(), null);
        String outsideMessage = outside.issues().get(0).message();
        String insideMessage = inside.issues().get(0).message();

        assertFalse(outsideMessage.contains("selected reference object hides cells"));
        assertTrue(insideMessage.contains("selected reference object hides cells"));
    }

    @Test
    void confirmedPieceCountThatDisagreesWithSavedGridMakesOccupancyUnknown() {
        var source = new PreparedPuzzle.Readiness(
                new PreparedPuzzle.Grid(10, 10, 100, 0),
                List.of(new GridOccupancy.Cell(0, 0, GridOccupancy.State.EMPTY, 0)),
                0, 100, 0, 100, 0,
                new PreparedPuzzle.Capabilities(false, false, false, false, false, false), List.of());
        var annotations = new AnnotationData.Annotations(
                null, 0, 0, null, null, null, null, null, null,
                0, null, null, null, null, null, null, null, null, null, null, null, 500);

        var readiness = ReadinessView.from(source, annotations, false, false, null, List.of(), null);

        var issue = readiness.issues().stream()
                .filter(candidate -> candidate.code() == PuzzleReadiness.IssueCode.UNRELIABLE_GRID)
                .findFirst().orElseThrow();
        assertEquals(PuzzleReadiness.CellState.UNCERTAIN, readiness.cells().stream()
                .findFirst().orElseThrow().state());
        assertTrue(issue.message().contains("user-confirmed puzzle piece count 500"));
    }
}
