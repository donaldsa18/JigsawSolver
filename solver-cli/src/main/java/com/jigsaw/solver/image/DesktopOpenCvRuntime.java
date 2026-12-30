package com.jigsaw.solver.image;

import nu.pattern.OpenCV;

public final class DesktopOpenCvRuntime implements OpenCvRuntime {
    @Override
    public void load() {
        OpenCV.loadLocally();
    }
}
