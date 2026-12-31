package com.jigsaw.solver.cli.runtime;

import java.io.IOException;
import java.nio.file.Path;

import com.jigsaw.solver.image.OpenCvRuntime;

import nu.pattern.OpenCV;

public final class DesktopOpenCvRuntime implements OpenCvRuntime {
    @Override
    public void load() {
        // OpenCV.loadLocally() re-extracts on every run and scans the whole temporary directory.
        try {
            String os = System.getProperty("os.name");
            Path library = OpenCvNativeCache.extract(
                    OpenCV.class.getResource(OpenCvNativeCache.resourceName(os, System.getProperty("os.arch"))),
                    OpenCvNativeCache.cacheRoot(os, System::getenv, Path.of(System.getProperty("user.home"))));
            System.load(library.toString());
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            System.getLogger(DesktopOpenCvRuntime.class.getName()).log(System.Logger.Level.WARNING,
                    "Cannot load cached OpenCV library; extracting a temporary copy instead.", e);
            OpenCV.loadLocally();
        }
    }
}
