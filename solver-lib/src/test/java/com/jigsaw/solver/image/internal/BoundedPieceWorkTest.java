package com.jigsaw.solver.image.internal;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BoundedPieceWorkTest {
    @Test
    void boundsConcurrentWorkAndCompletesAllItems() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        AtomicInteger completed = new AtomicInteger();

        BoundedPieceWork.forEach(40, index -> {
            int current = active.incrementAndGet();
            peak.accumulateAndGet(current, Math::max);
            try {
                Thread.yield();
                completed.incrementAndGet();
            } finally {
                active.decrementAndGet();
            }
        });

        assertEquals(40, completed.get());
        assertEquals(0, active.get());
        assertTrue(peak.get() <= 4);
    }

    @Test
    void propagatesFailuresAfterWorkersFinish() {
        AtomicInteger active = new AtomicInteger();
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> BoundedPieceWork.forEach(40, index -> {
                    active.incrementAndGet();
                    try {
                        if (index == 0) {
                            throw new IllegalStateException("failed");
                        }
                        Thread.yield();
                    } finally {
                        active.decrementAndGet();
                    }
                }));

        assertEquals("failed", failure.getMessage());
        assertEquals(0, active.get());
    }
}
