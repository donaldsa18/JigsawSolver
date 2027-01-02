package com.jigsaw.solver.cli.desktop;

import java.awt.Component;
import java.awt.Container;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.event.WindowEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;

import com.jigsaw.solver.image.CoordinatePoint;
import com.jigsaw.solver.image.JigsawImageService.BoardSample;
import com.jigsaw.solver.image.JigsawImageService.BoardSampleWarning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ImageAnnotationDialogTest {
    @Test
    void sampleWarningNamesCornersAndExplainsFailures() {
        List<CoordinatePoint> outline = List.of(new CoordinatePoint(-5, -3), new CoordinatePoint(5, -3),
                new CoordinatePoint(5, 5), new CoordinatePoint(-5, 5));
        BoardSample failed = new BoardSample(outline, true, true, true, 10, 6, 0, 0);
        BoardSample passed = new BoardSample(outline, true, false, false, 0, 0, 0, 0);
        BoardSample skipped = new BoardSample(outline, false, false, false, 0, 0, 20, 0);
        var warning = new BoardSampleWarning(true, true, outline, outline,
                List.of(failed, skipped, passed, passed));
        String details = ImageAnnotationDialog.sampleDetails(warning);
        assertTrue(details.contains("1 Top left: FAIL"));
        assertTrue(details.contains("2 Top right: NOT CHECKED - off photo right by about 20 source px"));
        assertTrue(details.contains("left by about 10 source px"));
        assertTrue(details.contains("top by about 6 source px"));
        assertTrue(details.contains("too varied"));
        assertTrue(details.contains("differs in color"));
        assertTrue(details.contains("3 Bottom right: PASS"));

        var panel = new ImageAnnotationDialog.BoardSamplePanel(
                new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB), warning);
        panel.setSize(300, 200);
        BufferedImage rendered = new BufferedImage(300, 200, BufferedImage.TYPE_INT_RGB);
        var graphics = rendered.createGraphics();
        try {
            panel.paint(graphics);
        } finally {
            graphics.dispose();
        }
        assertEquals(new java.awt.Color(80, 80, 80).getRGB(), rendered.getRGB(0, 0));
    }

    @Test
    void sampleWarningButtonsPreserveAllChoices() throws Exception {
        assumeTrue(!GraphicsEnvironment.isHeadless());
        assertEquals(DesktopRegionSelector.WarningAction.CONTINUE, runSampleWarning("Continue anyway"));
        assertEquals(DesktopRegionSelector.WarningAction.RETRY, runSampleWarning("Reselect board"));
        assertEquals(DesktopRegionSelector.WarningAction.CANCEL, runSampleWarning("Cancel"));
    }

    private static DesktopRegionSelector.WarningAction runSampleWarning(String button) throws Exception {
        List<CoordinatePoint> outline = List.of(new CoordinatePoint(5, 5), new CoordinatePoint(95, 5),
                new CoordinatePoint(95, 95), new CoordinatePoint(5, 95));
        BoardSample sample = new BoardSample(outline, true, true, false, 0, 0, 0, 0);
        BoardSampleWarning warning = new BoardSampleWarning(false, true, outline, outline,
                List.of(sample, sample, sample, sample));
        FutureTask<DesktopRegionSelector.WarningAction> task = new FutureTask<>(
                () -> ImageAnnotationDialog.confirmBoardSampleWarning(
                        new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB), warning));
        Thread thread = new Thread(task, "sample-warning-test");
        thread.setDaemon(true);
        thread.start();
        AtomicReference<JDialog> dialog = new AtomicReference<>();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (dialog.get() == null && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> {
                    for (Window window : Window.getWindows()) {
                        if (window instanceof JDialog candidate
                                && "Board background samples may be unreliable".equals(candidate.getTitle())
                                && candidate.isShowing()) {
                            dialog.set(candidate);
                        }
                    }
                });
                if (dialog.get() == null) {
                    Thread.sleep(25);
                }
            }
            if (dialog.get() == null) {
                throw new AssertionError("Sample warning did not open.");
            }
            SwingUtilities.invokeAndWait(() -> {
                JButton found = findButton(dialog.get(), button);
                if (found == null) {
                    throw new AssertionError("Button not found: " + button);
                }
                found.doClick();
            });
            return task.get(10, TimeUnit.SECONDS);
        } finally {
            if (dialog.get() != null) {
                SwingUtilities.invokeAndWait(() -> dialog.get().dispose());
            }
        }
    }
    @Test
    void puzzlePieceCountParserAcceptsOnlyPositiveWholeNumbers() {
        assertEquals(750, ImageAnnotationDialog.parsePuzzlePieceCount("750"));
        assertEquals(12, ImageAnnotationDialog.parsePuzzlePieceCount(" 12 "));
        assertNull(ImageAnnotationDialog.parsePuzzlePieceCount(null));
        assertNull(ImageAnnotationDialog.parsePuzzlePieceCount(""));
        assertNull(ImageAnnotationDialog.parsePuzzlePieceCount("0"));
        assertNull(ImageAnnotationDialog.parsePuzzlePieceCount("-2"));
        assertNull(ImageAnnotationDialog.parsePuzzlePieceCount("12.5"));
        assertNull(ImageAnnotationDialog.parsePuzzlePieceCount("many"));
    }

    @Test
    void optionalReferenceDialogButtonsPreserveSkipSubmitAndCancelSemantics() throws Exception {
        assumeTrue(!GraphicsEnvironment.isHeadless());
        assertNull(runOptionalDialog("Skip region", false));
        assertNull(runOptionalDialog("Submit", true));
        assertThrows(IOException.class, () -> runOptionalDialog("Submit", false));
        assertThrows(IOException.class, () -> runOptionalDialog("Cancel", true));
        assertThrows(IOException.class, () -> runOptionalDialog(null, true));
    }

    @Test
    void optionalReferenceDistinguishesSkippingFromCancellationAndInvalidSubmission() throws Exception {
        var skip = new ImageAnnotationDialog.DialogResult<List<java.awt.Point>>(
                ImageAnnotationDialog.DialogAction.SKIP, null);
        var empty = new ImageAnnotationDialog.DialogResult<List<java.awt.Point>>(
                ImageAnnotationDialog.DialogAction.SUBMIT, null);
        var cancel = new ImageAnnotationDialog.DialogResult<List<java.awt.Point>>(
                ImageAnnotationDialog.DialogAction.CANCEL, null);
        var selected = new ImageAnnotationDialog.DialogResult<>(
                ImageAnnotationDialog.DialogAction.SUBMIT, square(10, 10, 90, 90));
        var invalid = new ImageAnnotationDialog.DialogResult<>(
                ImageAnnotationDialog.DialogAction.SUBMIT, square(10, 10, 15, 15));

        assertNull(ImageAnnotationDialog.quadrilateralResult(skip, true, false));
        assertNull(ImageAnnotationDialog.quadrilateralResult(empty, true, true));
        assertEquals(selected.value(), ImageAnnotationDialog.quadrilateralResult(selected, true, true));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.quadrilateralResult(empty, true, false));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.quadrilateralResult(cancel, true, true));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.quadrilateralResult(invalid, true, true));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.quadrilateralResult(skip, false, false));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.quadrilateralResult(empty, false, false));
    }

    @Test
    void referenceRectanglePanelStartsFromSavedSelection() throws Exception {
        AtomicReference<Rectangle> result = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ImageAnnotationDialog.RectangleSelectionPanel panel = new ImageAnnotationDialog.RectangleSelectionPanel(
                    new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB),
                    new Rectangle(12, 15, 30, 25));
            result.set(panel.value());
        });

        assertEquals(new Rectangle(12, 15, 30, 25), result.get());
    }

    @Test
    void quadrilateralPanelAllowsAdjustingSavedCorners() throws Exception {
        AtomicReference<List<java.awt.Point>> result = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ImageAnnotationDialog.QuadrilateralSelectionPanel panel = new ImageAnnotationDialog.QuadrilateralSelectionPanel(
                    new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB),
                    square(10, 10, 90, 90));
            panel.setSize(100, 100);
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_PRESSED, 90, 90, 0, MouseEvent.BUTTON1));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_DRAGGED, 80, 85,
                    InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_RELEASED, 80, 85, 0, MouseEvent.BUTTON1));
            result.set(panel.value());
        });

        assertEquals(List.of(
                new java.awt.Point(10, 10),
                new java.awt.Point(90, 10),
                new java.awt.Point(80, 85),
                new java.awt.Point(10, 90)), result.get());
    }

    @Test
    void loosePolygonPanelCanInsertMoveAndRemoveVertices() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = new ImageAnnotationDialog.QuadrilateralSelectionPanel(
                    new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB), square(10, 10, 90, 90), true);
            panel.setSize(100, 100);
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_PRESSED, 50, 10,
                    InputEvent.SHIFT_DOWN_MASK, MouseEvent.BUTTON1));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_DRAGGED, 50, 30,
                    InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_RELEASED, 50, 30, 0, MouseEvent.BUTTON1));
            assertEquals(List.of(new java.awt.Point(10, 10), new java.awt.Point(50, 30),
                    new java.awt.Point(90, 10), new java.awt.Point(90, 90), new java.awt.Point(10, 90)),
                    panel.value());
            assertTrue(ImageAnnotationDialog.validLoosePolygon(panel.value(), 100, 100));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_PRESSED, 50, 30, 0, MouseEvent.BUTTON3));
            assertEquals(square(10, 10, 90, 90), panel.value());
        });
        assertFalse(ImageAnnotationDialog.validLoosePolygon(
                List.of(new java.awt.Point(10, 10), new java.awt.Point(90, 90),
                        new java.awt.Point(10, 90), new java.awt.Point(90, 10)),
                100, 100));
    }

    @Test
    void loosePolygonCancellationAndInvalidSubmissionFail() throws Exception {
        var polygon = square(10, 10, 90, 90);
        assertEquals(polygon, ImageAnnotationDialog.loosePolygonResult(
                new ImageAnnotationDialog.DialogResult<>(ImageAnnotationDialog.DialogAction.SUBMIT, polygon),
                100, 100));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.loosePolygonResult(
                new ImageAnnotationDialog.DialogResult<>(ImageAnnotationDialog.DialogAction.CANCEL, null), 100, 100));
        assertThrows(IOException.class, () -> ImageAnnotationDialog.loosePolygonResult(
                new ImageAnnotationDialog.DialogResult<>(ImageAnnotationDialog.DialogAction.SUBMIT, List.of()), 100,
                100));
    }

    @Test
    void boxSelectionPanelSkipsBoardOverlapsAndSupportsUndo() throws Exception {
        AtomicReference<List<Rectangle>> result = new AtomicReference<>();
        AtomicReference<String> statusText = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            JLabel status = new JLabel();
            ImageAnnotationDialog.BoxSelectionPanel panel = new ImageAnnotationDialog.BoxSelectionPanel(
                    new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB),
                    square(40, 40, 60, 60),
                    status);
            panel.setSize(100, 100);
            drag(panel, 10, 10, 30, 30);
            assertEquals(List.of(new Rectangle(10, 10, 20, 20)), panel.value());

            drag(panel, 45, 45, 70, 70);
            assertEquals("Box overlaps the board; skipped.", status.getText());

            panel.undo();
            panel.undo();
            result.set(panel.value());
            statusText.set(status.getText());
        });

        assertEquals(List.of(), result.get());
        assertEquals("Loose pieces labeled: 0", statusText.get());
    }

    @Test
    void selectionDialogsExplainWhenDesktopIsUnavailable() throws Exception {
        assumeTrue(GraphicsEnvironment.isHeadless());
        BufferedImage image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);

        assertThrows(IOException.class, () -> ImageAnnotationDialog.selectRectangle(image, "rectangle", "instruction"));
        assertThrows(IOException.class,
                () -> ImageAnnotationDialog.selectQuadrilateral(image, "quadrilateral", "instruction"));
        assertThrows(IOException.class,
                () -> ImageAnnotationDialog.selectOptionalQuadrilateral(image, "reference", "instruction", null, true));
        assertThrows(IOException.class,
                () -> ImageAnnotationDialog.selectPieceBoxes(image, square(10, 10, 20, 20), "boxes", "instruction"));
    }

    private static List<java.awt.Point> square(int left, int top, int right, int bottom) {
        return List.of(
                new java.awt.Point(left, top),
                new java.awt.Point(right, top),
                new java.awt.Point(right, bottom),
                new java.awt.Point(left, bottom));
    }

    // The test must surface the original dialog IOException rather than wrap it.
    @SuppressWarnings("PMD.PreserveStackTrace")
    private static List<java.awt.Point> runOptionalDialog(String button, boolean savedWithoutReference)
            throws Exception {
        String title = "Optional reference test";
        FutureTask<List<java.awt.Point>> task = new FutureTask<>(
                () -> ImageAnnotationDialog.selectOptionalQuadrilateral(
                        new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB),
                        title, "instruction", null, savedWithoutReference));
        Thread thread = new Thread(task, "annotation-dialog-test");
        thread.setDaemon(true);
        thread.start();
        AtomicReference<JFrame> frame = new AtomicReference<>();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (frame.get() == null && System.nanoTime() < deadline) {
                SwingUtilities.invokeAndWait(() -> {
                    for (Window window : Window.getWindows()) {
                        if (window instanceof JFrame candidate && title.equals(candidate.getTitle())
                                && candidate.isShowing()) {
                            frame.set(candidate);
                        }
                    }
                });
                if (frame.get() == null) {
                    Thread.sleep(25);
                }
            }
            if (frame.get() == null) {
                throw new AssertionError("Annotation dialog did not open.");
            }
            SwingUtilities.invokeAndWait(() -> {
                if (button == null) {
                    frame.get().dispatchEvent(new WindowEvent(frame.get(), WindowEvent.WINDOW_CLOSING));
                } else {
                    JButton found = findButton(frame.get(), button);
                    if (found == null) {
                        throw new AssertionError("Button not found: " + button);
                    }
                    found.doClick();
                }
            });
            try {
                return task.get(10, TimeUnit.SECONDS);
            } catch (ExecutionException exception) {
                if (exception.getCause() instanceof IOException ioException) {
                    throw ioException;
                }
                throw exception;
            }
        } finally {
            if (frame.get() != null) {
                SwingUtilities.invokeAndWait(() -> frame.get().dispose());
            }
        }
    }

    private static JButton findButton(Container container, String text) {
        for (Component component : container.getComponents()) {
            if (component instanceof JButton button && text.equals(button.getText())) {
                return button;
            }
            if (component instanceof Container nested) {
                JButton found = findButton(nested, text);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static void drag(Component component, int startX, int startY, int endX, int endY) {
        component.dispatchEvent(mouseEvent(component, MouseEvent.MOUSE_PRESSED,
                startX, startY, 0, MouseEvent.BUTTON1));
        component.dispatchEvent(mouseEvent(component, MouseEvent.MOUSE_DRAGGED,
                endX, endY, InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON));
        component.dispatchEvent(mouseEvent(component, MouseEvent.MOUSE_RELEASED,
                endX, endY, 0, MouseEvent.BUTTON1));
    }

    private static MouseEvent mouseEvent(
            Component component,
            int id,
            int x,
            int y,
            int modifiers,
            int button) {
        return new MouseEvent(component, id, System.currentTimeMillis(), modifiers, x, y, 1, false, button);
    }
}
