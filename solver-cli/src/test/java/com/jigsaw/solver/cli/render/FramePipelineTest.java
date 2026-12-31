package com.jigsaw.solver.cli.render;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FramePipelineTest {
    @Test
    void deliversEveryFrameInOrderFromReusedBuffers() throws Exception {
        AtomicInteger buffers = new AtomicInteger();
        List<Integer> delivered = new ArrayList<>();
        try (FramePipeline<int[]> pipeline = new FramePipeline<>(100, () -> {
            buffers.incrementAndGet();
            return new int[1];
        }, (buffer, frame) -> {
            LockSupport.parkNanos((frame % 3) * 1_000_000L);
            buffer[0] = frame;
        })) {
            pipeline.forEach(buffer -> delivered.add(buffer[0]));
        }

        assertEquals(IntStream.range(0, 100).boxed().toList(), delivered);
        assertTrue(buffers.get() < 100);
    }

    @Test
    void reportsRenderingFailure() {
        IllegalStateException failure = new IllegalStateException("broken frame");
        try (FramePipeline<int[]> pipeline = new FramePipeline<>(3, () -> new int[1], (buffer, frame) -> {
            throw failure;
        })) {
            IOException thrown = assertThrows(IOException.class, () -> pipeline.forEach(buffer -> {
            }));
            assertSame(failure, thrown.getCause().getCause());
        }
    }
}
