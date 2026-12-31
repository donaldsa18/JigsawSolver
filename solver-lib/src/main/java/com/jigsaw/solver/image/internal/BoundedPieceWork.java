package com.jigsaw.solver.image.internal;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

public final class BoundedPieceWork {
    private static final ForkJoinPool WORKERS = new ForkJoinPool(
            workerCount(Runtime.getRuntime().availableProcessors()));

    private BoundedPieceWork() {
    }

    // Half the logical processors, up to 14: matching was slower with 28 workers than with 14.
    private static int workerCount(int processors) {
        return Math.max(Math.min(4, processors), Math.min(14, processors / 2));
    }

    @SuppressFBWarnings(value = "THROWS_METHOD_THROWS_RUNTIMEEXCEPTION",
            justification = "Worker failures are rethrown unchanged so callers retain the original failure type.")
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
