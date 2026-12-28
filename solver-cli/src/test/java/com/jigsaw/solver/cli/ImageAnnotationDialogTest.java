package com.jigsaw.solver.cli;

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
        assertThrows(java.io.IOException.class, () ->
                ImageAnnotationDialog.reviewPieceOutlines(image, List.of(), point -> List.of(), rectangle -> List.of()));
    }

    @Test
    void clickAddsManualOutlineAndClickingItConfirmsIt() throws Exception {
        AtomicReference<java.awt.Point> proposedAt = new AtomicReference<>();
        AtomicReference<List<GroundTruthAnnotationTool.Outline>> result = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
            ImageAnnotationDialog.PieceOutlineSelectionPanel panel =
                    new ImageAnnotationDialog.PieceOutlineSelectionPanel(
                            image,
                            List.of(),
                            point -> {
                                proposedAt.set(new java.awt.Point(point));
                                return square(40, 40, 60, 60);
                            },
                            rectangle -> square(
                                    rectangle.x, rectangle.y,
                                    rectangle.x + rectangle.width, rectangle.y + rectangle.height),
                            new JLabel());
            panel.setSize(100, 100);

            click(panel, 50, 50);
            assertEquals(new java.awt.Point(50, 50), proposedAt.get());
            assertEquals(GroundTruthAnnotationTool.Status.PENDING, panel.value().get(0).status());

            click(panel, 50, 50);
            result.set(panel.value());
        });

        assertEquals(1, result.get().size());
        assertEquals(GroundTruthAnnotationTool.Source.MANUAL, result.get().get(0).source());
        assertEquals(GroundTruthAnnotationTool.Status.CONFIRMED, result.get().get(0).status());
    }

    @Test
    void draggingRectangleUsesRectangleProposalInsteadOfClickProposal() throws Exception {
        AtomicReference<Rectangle> proposedRectangle = new AtomicReference<>();
        AtomicReference<Integer> clickCalls = new AtomicReference<>(0);
        AtomicReference<List<GroundTruthAnnotationTool.Outline>> result = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            BufferedImage image = new BufferedImage(100, 100, BufferedImage.TYPE_INT_RGB);
            ImageAnnotationDialog.PieceOutlineSelectionPanel panel =
                    new ImageAnnotationDialog.PieceOutlineSelectionPanel(
                            image,
                            List.of(),
                            point -> {
                                clickCalls.set(clickCalls.get() + 1);
                                return square(1, 1, 5, 5);
                            },
                            rectangle -> {
                                proposedRectangle.set(new Rectangle(rectangle));
                                return square(rectangle.x, rectangle.y,
                                        rectangle.x + rectangle.width, rectangle.y + rectangle.height);
                            },
                            new JLabel());
            panel.setSize(100, 100);
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_PRESSED, 20, 25, 0, MouseEvent.BUTTON1));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_DRAGGED, 70, 65,
                    InputEvent.BUTTON1_DOWN_MASK, MouseEvent.NOBUTTON));
            panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_RELEASED, 70, 65, 0, MouseEvent.BUTTON1));
            result.set(panel.value());
        });

        assertEquals(new Rectangle(20, 25, 50, 40), proposedRectangle.get());
        assertEquals(0, clickCalls.get());
        assertEquals(1, result.get().size());
        assertEquals(GroundTruthAnnotationTool.Status.PENDING, result.get().get(0).status());
    }

    private static List<java.awt.Point> square(int left, int top, int right, int bottom) {
        return List.of(
                new java.awt.Point(left, top),
                new java.awt.Point(right, top),
                new java.awt.Point(right, bottom),
                new java.awt.Point(left, bottom));
    }

    private static void click(
            ImageAnnotationDialog.PieceOutlineSelectionPanel panel, int x, int y) {
        panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_PRESSED, x, y, 0, MouseEvent.BUTTON1));
        panel.dispatchEvent(mouseEvent(panel, MouseEvent.MOUSE_RELEASED, x, y, 0, MouseEvent.BUTTON1));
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
