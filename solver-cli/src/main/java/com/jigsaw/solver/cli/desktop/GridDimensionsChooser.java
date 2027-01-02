package com.jigsaw.solver.cli.desktop;

import java.awt.GraphicsEnvironment;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import com.jigsaw.solver.image.PuzzleReadiness.Grid;

public final class GridDimensionsChooser {
    private GridDimensionsChooser() {
    }

    public static String choose(String error, Grid grid) throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Grid confirmation needs a desktop session; pass -grid ROWSxCOLUMNS instead.");
        }
        AtomicReference<String> selected = new AtomicReference<>();
        try {
            SwingUtilities.invokeAndWait(() -> {
                String[] choices = {"Use estimate anyway", "Enter known dimensions", "Cancel"};
                int choice = JOptionPane.showOptionDialog(null,
                        (error == null ? "" : error + "\n\n")
                                + "Estimated dimensions: " + grid.rows() + "x" + grid.columns()
                                + " (ROWSxCOLUMNS).\nThis estimate is unverified and may be wrong. "
                                + "Other layouts may also fit. Using it can produce incorrect results.",
                        "Puzzle dimensions", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                        null, choices, choices[1]);
                if (choice == 0) {
                    selected.set("estimate");
                } else if (choice == 1) {
                    selected.set(JOptionPane.showInputDialog(null,
                            "Enter independently known puzzle dimensions as ROWSxCOLUMNS, "
                                    + "in the board image orientation.",
                            "Confirm puzzle dimensions", JOptionPane.QUESTION_MESSAGE));
                }
            });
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
