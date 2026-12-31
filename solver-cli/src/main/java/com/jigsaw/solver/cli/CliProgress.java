package com.jigsaw.solver.cli;

import java.io.PrintStream;
import java.util.Locale;
import java.util.function.LongSupplier;

import com.jigsaw.solver.image.JigsawImageService.ProcessingStage;

final class CliProgress {
    private final PrintStream output;
    private final LongSupplier clock;
    private ProcessingStage current;
    private long started;
    private long processingNanos;
    private long selectionNanos;
    private boolean selectionObserved;

    CliProgress(PrintStream output) {
        this(output, System::nanoTime);
    }

    CliProgress(PrintStream output, LongSupplier clock) {
        this.output = output;
        this.clock = clock;
    }

    void start(ProcessingStage stage) {
        long now = clock.getAsLong();
        finishStage(now, true);
        current = stage;
        started = now;
        if (stage == ProcessingStage.REGION_SELECTION) {
            selectionObserved = true;
        }
        output.println("[stage] " + label(stage));
        output.flush();
    }

    void finish(boolean success) {
        finishStage(clock.getAsLong(), success);
        output.println((success ? "Finished in " : "Processing time before failure: ")
                + duration(processingNanos) + (selectionObserved ? " (excluding interactive selection)" : ""));
        if (selectionObserved) {
            output.println("Interactive selection: " + duration(selectionNanos)
                    + " (includes preview preparation)");
        }
        output.flush();
    }

    private void finishStage(long now, boolean success) {
        if (current == null) {
            return;
        }
        long elapsed = now - started;
        if (current == ProcessingStage.REGION_SELECTION) {
            selectionNanos += elapsed;
        } else {
            processingNanos += elapsed;
        }
        output.println((success ? "[done] " : "[failed] ") + label(current) + " (" + duration(elapsed) + ")");
        current = null;
    }

    private static String duration(long nanos) {
        double seconds = nanos / 1e9;
        long minutes = (long) seconds / 60;
        return (minutes > 0 ? minutes + "m " : "")
                + String.format(Locale.ROOT, "%.1fs", seconds - minutes * 60);
    }

    private static String label(ProcessingStage stage) {
        return switch (stage) {
            case ANNOTATION_INPUT -> "Load and fingerprint photo";
            case REGION_SELECTION -> "Select regions";
            case SAVED_REGIONS -> "Load saved regions";
            case ANNOTATION_CACHE -> "Check annotation cache";
            case RECTIFY_WORKSPACE -> "Rectify workspace";
            case DETECT_PIECES -> "Detect loose pieces";
            case CUT_PIECES -> "Extract piece cutouts";
            case PREPARE_BOARD -> "Prepare board and reference";
            case REFINE_BOARD -> "Refine board and reference";
            case TRACE_BOARD -> "Trace board and gaps";
            case WRITE_PREVIEWS -> "Write annotation previews";
            case PUBLISH_ANNOTATION -> "Verify and publish annotation";
            case SOLVE_INPUTS -> "Load inputs and check solve cache";
            case LOAD_SOLVE_DATA -> "Load piece and reference images";
            case MATCH_SLOTS -> "Match pieces to board slots";
            case WRITE_ANIMATION -> "Create suggestion animation";
            case PUBLISH_SOLVE -> "Verify and publish solve results";
        };
    }
}
