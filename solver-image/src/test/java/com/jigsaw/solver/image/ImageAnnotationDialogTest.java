package com.jigsaw.solver.image;

import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class ImageAnnotationDialogTest {
    @Test
    void referenceRectanglePanelStartsFromSavedSelection() throws Exception {
        AtomicReference<Rectangle> result = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            ImageAnnotationDialog.RectangleSelectionPanel panel =
                    new ImageAnnotationDialog.RectangleSelectionPanel(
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
            ImageAnnotationDialog.QuadrilateralSelectionPanel panel =
                    new ImageAnnotationDialog.QuadrilateralSelectionPanel(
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
    void boxSelectionPanelSkipsBoardOverlapsAndSupportsUndo() throws Exception {
        AtomicReference<List<Rectangle>> result = new AtomicReference<>();
        AtomicReference<String> statusText = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            JLabel status = new JLabel();
            ImageAnnotationDialog.BoxSelectionPanel panel =
                    new ImageAnnotationDialog.BoxSelectionPanel(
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

        assertThrows(java.io.IOException.class, () ->
                ImageAnnotationDialog.selectRectangle(image, "rectangle", "instruction"));
        assertThrows(java.io.IOException.class, () ->
                ImageAnnotationDialog.selectQuadrilateral(image, "quadrilateral", "instruction"));
        assertThrows(java.io.IOException.class, () ->
                ImageAnnotationDialog.selectPieceBoxes(image, square(10, 10, 20, 20), "boxes", "instruction"));
    }

    private static List<java.awt.Point> square(int left, int top, int right, int bottom) {
        return List.of(
                new java.awt.Point(left, top),
                new java.awt.Point(right, top),
                new java.awt.Point(right, bottom),
                new java.awt.Point(left, bottom));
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
