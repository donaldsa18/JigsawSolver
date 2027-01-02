package com.jigsaw.solver.image.internal.annotation;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationStrategyOutcomeTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void emptySuccessStopsFallbackAndUnavailableReasonsAccumulate() throws Exception {
        List<String> visited = new ArrayList<>();
        try (var result = AnnotationStrategy.ranked(List.of(
                new AnnotationStrategy.NamedAttempt(AnnotationStrategy.Method.GRABCUT,
                        () -> new AnnotationStrategy.Unavailable("no seeds")),
                new AnnotationStrategy.NamedAttempt(AnnotationStrategy.Method.FOREST, () -> {
                    visited.add("second");
                    return new AnnotationStrategy.Candidates(List.of());
                }),
                new AnnotationStrategy.NamedAttempt(AnnotationStrategy.Method.WARM_TABLE, () -> {
                    visited.add("third");
                    return new AnnotationStrategy.Unavailable("unsuitable");
                })))) {
            assertEquals(List.of("second"), visited);
            assertEquals(AnnotationStrategy.Method.FOREST, result.method());
            assertEquals("grabcut: no seeds", result.fallbackReason());
            assertTrue(((AnnotationStrategy.Candidates) result.outcome()).contours().isEmpty());
        }
    }

    @Test
    void failureStopsFallbackAndPreservesException() throws Exception {
        IOException error = new IOException("invalid input");
        List<String> visited = new ArrayList<>();
        try (var result = AnnotationStrategy.ranked(List.of(
                new AnnotationStrategy.NamedAttempt(AnnotationStrategy.Method.GRABCUT,
                        () -> new AnnotationStrategy.Failed(error)),
                new AnnotationStrategy.NamedAttempt(AnnotationStrategy.Method.FOREST, () -> {
                    visited.add("second");
                    return new AnnotationStrategy.Candidates(List.of());
                })))) {
            assertSame(error, ((AnnotationStrategy.Failed) result.outcome()).failure());
            assertTrue(visited.isEmpty());
        }
    }

    @Test
    void resultOwnsContoursUntilClosedOrTransferred() {
        MatOfPoint owned = new MatOfPoint(new Point(1, 2));
        var candidates = new AnnotationStrategy.Candidates(List.of(owned));
        var result = new AnnotationStrategy.Result(AnnotationStrategy.Method.GRABCUT, candidates, null);
        assertFalse(owned.empty());
        result.close();
        result.close();
        assertTrue(owned.empty());
        assertThrows(IllegalStateException.class, candidates::contours);

        MatOfPoint transferred = new MatOfPoint(new Point(3, 4));
        try {
            var other = new AnnotationStrategy.Candidates(List.of(transferred));
            try (var owner = new AnnotationStrategy.Result(AnnotationStrategy.Method.GRABCUT, other, null)) {
                assertSame(transferred, other.takeContours().get(0));
            }
            assertFalse(transferred.empty());
        } finally {
            transferred.release();
        }
    }

    @Test
    void closesContoursWhenConsumerFails() {
        MatOfPoint contour = new MatOfPoint(new Point(1, 2));
        assertThrows(IllegalStateException.class, () -> {
            try (var result = new AnnotationStrategy.Result(AnnotationStrategy.Method.GRABCUT,
                    new AnnotationStrategy.Candidates(List.of(contour)), null)) {
                assertFalse(((AnnotationStrategy.Candidates) result.outcome()).contours().isEmpty());
                throw new IllegalStateException("consumer failed");
            }
        });
        assertTrue(contour.empty());
    }
}
