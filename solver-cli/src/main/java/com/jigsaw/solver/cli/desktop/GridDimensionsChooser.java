package com.jigsaw.solver.cli.desktop;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

public final class GridDimensionsChooser {
    private GridDimensionsChooser() {
    }

    public static String choose(String error) throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Grid confirmation needs a desktop session; pass -grid ROWSxCOLUMNS instead.");
        }
        AtomicReference<String> selected = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> selected.set(JOptionPane.showInputDialog(null,
                    (error == null ? "" : error + "\n\n")
                            + "Enter the independently known puzzle dimensions as ROWSxCOLUMNS, "
                            + "in the board image orientation. Do not rely on the inferred grid.",
                    "Confirm puzzle dimensions", JOptionPane.QUESTION_MESSAGE)));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Grid confirmation was interrupted.", exception);
        } catch (InvocationTargetException exception) {
            throw new IOException("Could not open grid confirmation.", exception);
        }
        if (selected.get() == null) {
            throw new IOException("Grid confirmation was cancelled; the puzzle was not solved.");
        }
        return selected.get().trim();
    }
}
