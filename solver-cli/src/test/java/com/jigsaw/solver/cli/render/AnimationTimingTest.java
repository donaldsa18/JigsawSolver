package com.jigsaw.solver.cli.render;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnimationTimingTest {
    @Test
    void reportsFramesPercentAndMeasuredRenderingRate() {
        AtomicLong clock = new AtomicLong();
        List<String> messages = new ArrayList<>();
        var progress = new SolveAnimation.FrameProgress(messages::add, 4, clock::get);
        progress.written();
        progress.written();
        clock.set(1_000_000_000L);
        progress.written();
        progress.written();
        assertEquals(3, messages.size());
        assertTrue(messages.get(0).contains("0/4 frames (0.0%), 0.0 fps"));
        assertTrue(messages.get(1).contains("3/4 frames (75.0%), 3.0 fps"));
        assertTrue(messages.get(2).contains("4/4 frames (100.0%), 4.0 fps"));
    }

}
