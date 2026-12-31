package com.jigsaw.solver.cli.desktop;

import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JFileChooser;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

public final class ReferenceImageChooser {
    private ReferenceImageChooser() {
    }

    public static Path choose() throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Choose a reference image by passing its path, or use 'auto' in headless mode.");
        }
        AtomicReference<File> selected = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                JFileChooser chooser = new JFileChooser();
                chooser.setDialogTitle("Choose puzzle reference image");
                chooser.setFileFilter(new FileNameExtensionFilter(
                        "Image files", "jpg", "jpeg", "png", "bmp", "webp", "tif", "tiff"));
                if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) {
                    selected.set(chooser.getSelectedFile());
                }
            });
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Reference-image selection was interrupted.", exception);
        } catch (InvocationTargetException exception) {
            throw new IOException("Could not open the reference-image chooser.", exception);
        }
        if (selected.get() == null) {
            throw new IOException("Reference-image selection was cancelled.");
        }
        return selected.get().toPath();
    }
}
