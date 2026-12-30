package com.jigsaw.solver.cli.runtime;

import com.jigsaw.solver.image.OpenCvRuntime;
import nu.pattern.OpenCV;

public final class DesktopOpenCvRuntime implements OpenCvRuntime {
    @Override
    public void load() {
        OpenCV.loadLocally();
    }
}
