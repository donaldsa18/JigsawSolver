package com.jigsaw.solver.image.internal;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

public final class BoundedPieceWork {
    private static final ForkJoinPool WORKERS = new ForkJoinPool(
            Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors())));

    private BoundedPieceWork() {
    }

    public static void forEach(int count, IntConsumer task) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        WORKERS.submit(() -> IntStream.range(0, count).parallel().forEach(index -> {
            if (failure.get() == null) {
                try {
                    task.accept(index);
                } catch (RuntimeException | Error exception) {
                    failure.compareAndSet(null, exception);
                }
            }
        })).join();
        if (failure.get() instanceof RuntimeException exception) {
            throw exception;
        }
        if (failure.get() instanceof Error error) {
            throw error;
        }
    }
}
