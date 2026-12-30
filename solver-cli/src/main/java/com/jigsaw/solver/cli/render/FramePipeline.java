package com.jigsaw.solver.cli.render;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;

/**
 * Renders frames on worker threads into a bounded set of reused buffers and hands them over in frame order.
 * Rendering starts on construction. The renderer must be safe to run concurrently with distinct buffers.
 */
final class FramePipeline<B> implements AutoCloseable {
    private static final int MAX_THREADS = 8;

    private final ExecutorService executor;
    private final Queue<Future<B>> pending = new ArrayDeque<>();
    private final ObjIntConsumer<B> renderer;
    private final int frames;
    private int submitted;

    FramePipeline(int frames, Supplier<B> buffers, ObjIntConsumer<B> renderer) {
        this.frames = frames;
        this.renderer = renderer;
        int threads = Math.min(MAX_THREADS, Runtime.getRuntime().availableProcessors());
        executor = Executors.newFixedThreadPool(threads);
        // One spare buffer keeps every worker busy while the caller consumes a frame.
        while (submitted < Math.min(frames, threads + 1)) {
            submit(buffers.get());
        }
    }

    /** Passes each frame to the consumer on the calling thread; the buffer is reused after it returns. */
    void forEach(Consumer<B> consumer) throws IOException {
        while (!pending.isEmpty()) {
            B buffer = await(pending.remove());
            consumer.accept(buffer);
            if (submitted < frames) {
                submit(buffer);
            }
        }
    }

    private void submit(B buffer) {
        int frame = submitted++;
        pending.add(executor.submit(() -> {
            renderer.accept(buffer, frame);
            return buffer;
        }));
    }

    private B await(Future<B> frame) throws IOException {
        try {
            return frame.get();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw (IOException) new InterruptedIOException("Interrupted while rendering the animation.")
                    .initCause(exception);
        } catch (ExecutionException exception) {
            throw new IOException("Could not render an animation frame.", exception);
        }
    }

    /** Stops pending work and waits for running frames, so that the caller can release what they read. */
    @Override
    public void close() {
        executor.shutdownNow();
        boolean interrupted = false;
        while (!executor.isTerminated()) {
            try {
                executor.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
