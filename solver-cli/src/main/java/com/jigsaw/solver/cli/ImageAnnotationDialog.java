package com.jigsaw.solver.cli;

import org.opencv.core.CvException;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.Polygon;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.UnaryOperator;

final class ImageAnnotationDialog {
    private ImageAnnotationDialog() {
    }

    static Rectangle selectRectangle(BufferedImage image, String title, String instruction)
            throws IOException {
        return selectRectangle(image, title, instruction, null);
    }

    static Rectangle selectRectangle(
            BufferedImage image, String title, String instruction, Rectangle initialSelection)
            throws IOException {
        DialogResult<Rectangle> result = show(title, instruction, image, panel -> {
            RectangleSelectionPanel selectionPanel =
                    new RectangleSelectionPanel(image, initialSelection);
            panel.add(selectionPanel, BorderLayout.CENTER);
            return selectionPanel;
        });
        if (!result.submitted() || result.value() == null
                || result.value().width < 10 || result.value().height < 10) {
            throw new IOException("Rectangle selection was cancelled or too small.");
        }
        return result.value();
    }

    static List<java.awt.Point> selectQuadrilateral(
            BufferedImage image, String title, String instruction) throws IOException {
        return selectQuadrilateral(image, title, instruction, null);
    }

    static List<java.awt.Point> selectQuadrilateral(
            BufferedImage image,
            String title,
            String instruction,
            UnaryOperator<List<java.awt.Point>> autoFix) throws IOException {
        return selectQuadrilateral(image, title, instruction, autoFix, null);
    }

    static List<java.awt.Point> selectQuadrilateral(
            BufferedImage image,
            String title,
            String instruction,
            UnaryOperator<List<java.awt.Point>> autoFix,
            List<java.awt.Point> initialCorners) throws IOException {
        DialogResult<List<java.awt.Point>> result = show(title, instruction, image, panel -> {
            QuadrilateralSelectionPanel selectionPanel = new QuadrilateralSelectionPanel(image, initialCorners);
            panel.add(selectionPanel, BorderLayout.CENTER);
            if (autoFix != null) {
                JPanel controls = new JPanel();
                JLabel status = new JLabel("Auto-fix suggests nearby image edges; review before submitting.");
                JButton fixCorners = new JButton("Auto-fix corners");
                JButton undoFix = new JButton("Undo auto-fix");
                undoFix.setEnabled(false);
                AtomicReference<List<java.awt.Point>> previousCorners = new AtomicReference<>();
                fixCorners.addActionListener(event -> {
                    List<java.awt.Point> current = selectionPanel.value();
                    if (current == null || !QuadrilateralSelectionPanel.isValid(current)) {
                        status.setText("Draw a rough board selection first.");
                        return;
                    }
                    List<java.awt.Point> adjusted = autoFix.apply(current);
                    if (adjusted == null || !QuadrilateralSelectionPanel.isValid(adjusted)) {
                        status.setText("No valid edge adjustment found; the current corners are unchanged.");
                    } else if (current.equals(adjusted)) {
                        status.setText("No stronger nearby edges found; the current corners are unchanged.");
                    } else {
                        previousCorners.set(current);
                        selectionPanel.setCorners(adjusted);
                        undoFix.setEnabled(true);
                        status.setText("Corners adjusted. Review them, drag to correct, or undo.");
                    }
                });
                undoFix.addActionListener(event -> {
                    List<java.awt.Point> previous = previousCorners.getAndSet(null);
                    if (previous != null) {
                        selectionPanel.setCorners(previous);
                        undoFix.setEnabled(false);
                        status.setText("Auto-fix undone.");
                    }
                });
                controls.add(fixCorners);
                controls.add(undoFix);
                controls.add(status);
                panel.add(controls, BorderLayout.SOUTH);
            }
            return selectionPanel;
        });
        if (!result.submitted() || result.value() == null || result.value().size() != 4
                || !QuadrilateralSelectionPanel.isValid(result.value())) {
            throw new IOException("Quadrilateral selection was cancelled or is not a valid region.");
        }
        return result.value();
    }

    static List<Rectangle> selectPieceBoxes(
            BufferedImage image, List<java.awt.Point> boardCorners, String title, String instruction)
            throws IOException {
        DialogResult<List<Rectangle>> result = show(title, instruction, image, panel -> {
            JLabel status = new JLabel("Loose pieces labeled: 0");
            BoxSelectionPanel selectionPanel = new BoxSelectionPanel(image, boardCorners, status);
            JPanel controls = new JPanel();
            JButton undo = new JButton("Undo last box");
            undo.addActionListener(event -> selectionPanel.undo());
            controls.add(status);
            controls.add(undo);
            panel.add(selectionPanel, BorderLayout.CENTER);
            panel.add(controls, BorderLayout.SOUTH);
            return selectionPanel;
        });
        if (!result.submitted() || result.value() == null || result.value().isEmpty()) {
            throw new IOException("Piece annotation was cancelled or contains no labeled pieces.");
        }
        return result.value();
    }

    static List<GroundTruthAnnotationTool.Outline> reviewPieceOutlines(
            BufferedImage image,
            List<GroundTruthAnnotationTool.Outline> outlines,
            Function<java.awt.Point, List<java.awt.Point>> clickProposer,
            Function<Rectangle, List<java.awt.Point>> rectangleProposer) throws IOException {
        DialogResult<List<GroundTruthAnnotationTool.Outline>> result = show(
                "Review piece outlines",
                "Yellow outlines are pending. Left-click to confirm green; right-click to remove/reject. "
                        + "Click a missed piece or drag a rectangle around it to propose its boundary. "
                        + "Edit a real but inaccurate border instead of rejecting it. "
                        + "Edit outlines drags vertices; Show removed can restore red outlines.",
                image,
                panel -> {
                    JLabel status = new JLabel();
                    PieceOutlineSelectionPanel selectionPanel =
                            new PieceOutlineSelectionPanel(
                                    image, outlines, clickProposer, rectangleProposer, status);
                    JPanel controls = new JPanel();
                    JToggleButton edit = new JToggleButton("Edit outlines");
                    edit.addActionListener(event -> selectionPanel.setEditMode(edit.isSelected()));
                    JButton undo = new JButton("Undo");
                    undo.addActionListener(event -> selectionPanel.undo());
                    JToggleButton showRemoved = new JToggleButton("Show removed");
                    showRemoved.addActionListener(event ->
                            selectionPanel.setShowRemoved(showRemoved.isSelected()));
                    controls.add(edit);
                    controls.add(undo);
                    controls.add(showRemoved);
                    controls.add(status);
                    panel.add(selectionPanel, BorderLayout.CENTER);
                    panel.add(controls, BorderLayout.SOUTH);
                    return selectionPanel;
                });
        if (!result.submitted() || result.value() == null) {
            throw new IOException("Piece-outline review was cancelled.");
        }
        return result.value();
    }

    private static <T, P extends ScalableImagePanel<T>> DialogResult<T> show(
            String title,
            String instruction,
            BufferedImage image,
            PanelFactory<P> panelFactory) throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Image annotation needs a desktop environment.");
        }
        AtomicReference<DialogResult<T>> result = new AtomicReference<>(new DialogResult<>(false, null));
        CountDownLatch windowClosed = new CountDownLatch(1);
        try {
            SwingUtilities.invokeAndWait(() -> {
                JPanel content = new JPanel(new BorderLayout(0, 8));
                content.add(new JLabel(instruction), BorderLayout.NORTH);
                P selectionPanel = panelFactory.create(content);

                JFrame window = new JFrame(title);
                window.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
                window.setLayout(new BorderLayout(8, 8));
                window.add(content, BorderLayout.CENTER);
                window.addWindowListener(new WindowAdapter() {
                    @Override
                    public void windowClosed(WindowEvent event) {
                        windowClosed.countDown();
                    }
                });
                JPanel buttons = new JPanel();
                JButton submit = new JButton("Submit");
                JButton cancel = new JButton("Cancel");
                submit.addActionListener(event -> {
                    result.set(new DialogResult<>(true, selectionPanel.value()));
                    window.dispose();
                });
                cancel.addActionListener(event -> window.dispose());
                buttons.add(submit);
                buttons.add(cancel);
                window.add(buttons, BorderLayout.SOUTH);
                window.setResizable(true);
                window.setMinimumSize(new Dimension(640, 480));
                window.setSize(initialDialogSize(image));
                window.setLocationRelativeTo(null);
                window.setVisible(true);
            });
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Image annotation was interrupted.", exception);
        } catch (InvocationTargetException exception) {
            throw new IOException("Could not open the image annotation window.", exception);
        }
        try {
            windowClosed.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Image annotation was interrupted.", exception);
        }
        return result.get();
    }

    private static Dimension initialDialogSize(BufferedImage image) {
        Rectangle screen = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
        double scale = Math.min(1, Math.min(
                (double) (screen.width * 0.9) / Math.max(720, image.getWidth() + 40),
                (double) (screen.height * 0.88) / Math.max(520, image.getHeight() + 150)));
        int width = Math.min(screen.width, Math.max(640, (int) Math.round((image.getWidth() + 40) * scale)));
        int height = Math.min(screen.height, Math.max(480, (int) Math.round((image.getHeight() + 150) * scale)));
        return new Dimension(width, height);
    }

    private record DialogResult<T>(boolean submitted, T value) {
    }

    @FunctionalInterface
    private interface PanelFactory<P extends ScalableImagePanel<?>> {
        P create(JPanel content);
    }

    private abstract static class ScalableImagePanel<T> extends JPanel {
        final BufferedImage image;

        private ScalableImagePanel(BufferedImage image) {
            this.image = image;
            setPreferredSize(new Dimension(image.getWidth(), image.getHeight()));
            setBackground(new Color(32, 32, 32));
            setOpaque(true);
        }

        final Rectangle2D imageBounds() {
            double availableWidth = Math.max(1, getWidth());
            double availableHeight = Math.max(1, getHeight());
            double scale = Math.min(availableWidth / image.getWidth(), availableHeight / image.getHeight());
            double width = image.getWidth() * scale;
            double height = image.getHeight() * scale;
            return new Rectangle2D.Double(
                    (availableWidth - width) / 2,
                    (availableHeight - height) / 2,
                    width,
                    height);
        }

        final java.awt.Point toImage(java.awt.Point point) {
            Rectangle2D bounds = imageBounds();
            int x = (int) Math.round((point.x - bounds.getX()) * image.getWidth() / bounds.getWidth());
            int y = (int) Math.round((point.y - bounds.getY()) * image.getHeight() / bounds.getHeight());
            return new java.awt.Point(
                    Math.max(0, Math.min(image.getWidth() - 1, x)),
                    Math.max(0, Math.min(image.getHeight() - 1, y)));
        }

        final java.awt.Point toView(java.awt.Point point) {
            Rectangle2D bounds = imageBounds();
            return new java.awt.Point(
                    (int) Math.round(bounds.getX() + point.x * bounds.getWidth() / image.getWidth()),
                    (int) Math.round(bounds.getY() + point.y * bounds.getHeight() / image.getHeight()));
        }

        @Override
        protected final void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                Rectangle2D bounds = imageBounds();
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(image, (int) bounds.getX(), (int) bounds.getY(),
                        (int) Math.round(bounds.getWidth()), (int) Math.round(bounds.getHeight()), this);
                paintAnnotations(g);
            } finally {
                g.dispose();
            }
        }

        abstract T value();

        abstract void paintAnnotations(Graphics2D graphics);
    }

    static final class RectangleSelectionPanel extends ScalableImagePanel<Rectangle> {
        private java.awt.Point start;
        private Rectangle selection;

        RectangleSelectionPanel(BufferedImage image, Rectangle initialSelection) {
            super(image);
            selection = initialSelection == null ? null : new Rectangle(initialSelection);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    start = toImage(event.getPoint());
                    selection = new Rectangle(start);
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    if (start != null) {
                        selection = rectangle(start, toImage(event.getPoint()));
                        start = null;
                        repaint();
                    }
                }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseDragged(MouseEvent event) {
                    if (start != null) {
                        selection = rectangle(start, toImage(event.getPoint()));
                        repaint();
                    }
                }
            });
        }

        @Override
        Rectangle value() {
            return selection == null ? null : new Rectangle(selection);
        }

        @Override
        void paintAnnotations(Graphics2D graphics) {
            if (selection != null) {
                graphics.setColor(Color.GREEN);
                graphics.setStroke(new BasicStroke(3));
                graphics.draw(viewRectangle(selection));
            }
        }

        private Rectangle2D viewRectangle(Rectangle source) {
            java.awt.Point first = toView(new java.awt.Point(source.x, source.y));
            java.awt.Point second = toView(new java.awt.Point(source.x + source.width, source.y + source.height));
            return new Rectangle2D.Double(first.x, first.y, second.x - first.x, second.y - first.y);
        }
    }

    static final class QuadrilateralSelectionPanel
            extends ScalableImagePanel<List<java.awt.Point>> {
        private List<java.awt.Point> corners;
        private java.awt.Point start;
        private java.awt.Point current;
        private int activeCorner = -1;

        QuadrilateralSelectionPanel(BufferedImage image, List<java.awt.Point> initialCorners) {
            super(image);
            if (initialCorners != null) {
                setCorners(initialCorners);
            }
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    java.awt.Point point = toImage(event.getPoint());
                    if (corners == null) {
                        start = point;
                        current = point;
                        return;
                    }
                    activeCorner = nearestCorner(event.getPoint());
                    if (activeCorner >= 0) {
                        corners.set(activeCorner, point);
                        repaint();
                    }
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    if (corners == null && start != null) {
                        current = toImage(event.getPoint());
                        Rectangle initial = rectangle(start, current);
                        if (initial.width >= 10 && initial.height >= 10) {
                            corners = new ArrayList<>(List.of(
                                    new java.awt.Point(initial.x, initial.y),
                                    new java.awt.Point(initial.x + initial.width, initial.y),
                                    new java.awt.Point(initial.x + initial.width, initial.y + initial.height),
                                    new java.awt.Point(initial.x, initial.y + initial.height)));
                        }
                        start = null;
                        current = null;
                    } else if (activeCorner >= 0) {
                        corners.set(activeCorner, toImage(event.getPoint()));
                        activeCorner = -1;
                    }
                    repaint();
                }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseDragged(MouseEvent event) {
                    java.awt.Point point = toImage(event.getPoint());
                    if (corners == null && start != null) {
                        current = point;
                    } else if (activeCorner >= 0) {
                        corners.set(activeCorner, point);
                    }
                    repaint();
                }
            });
        }

        @Override
        List<java.awt.Point> value() {
            return corners == null ? null : corners.stream().map(java.awt.Point::new).toList();
        }

        private void setCorners(List<java.awt.Point> points) {
            corners = new ArrayList<>(points.stream().map(java.awt.Point::new).toList());
            repaint();
        }

        @Override
        void paintAnnotations(Graphics2D graphics) {
            graphics.setStroke(new BasicStroke(3));
            if (corners == null) {
                if (start != null && current != null) {
                    graphics.setColor(Color.ORANGE);
                    Rectangle selection = rectangle(start, current);
                    java.awt.Point topLeft = toView(new java.awt.Point(selection.x, selection.y));
                    java.awt.Point bottomRight = toView(
                            new java.awt.Point(selection.x + selection.width, selection.y + selection.height));
                    graphics.drawRect(topLeft.x, topLeft.y,
                            bottomRight.x - topLeft.x, bottomRight.y - topLeft.y);
                }
                return;
            }
            Polygon polygon = viewPolygon(corners.stream().map(this::toView).toList());
            graphics.setColor(Color.ORANGE);
            graphics.drawPolygon(polygon);
            for (int index = 0; index < corners.size(); index++) {
                java.awt.Point handle = toView(corners.get(index));
                graphics.fillOval(handle.x - 9, handle.y - 9, 18, 18);
                graphics.setColor(Color.BLACK);
                graphics.drawString(Integer.toString(index + 1), handle.x - 4, handle.y + 5);
                graphics.setColor(Color.ORANGE);
            }
        }

        private int nearestCorner(java.awt.Point viewPoint) {
            int selected = -1;
            double nearestDistance = 18 * 18;
            for (int index = 0; index < corners.size(); index++) {
                java.awt.Point handle = toView(corners.get(index));
                double dx = handle.x - viewPoint.x;
                double dy = handle.y - viewPoint.y;
                double distance = dx * dx + dy * dy;
                if (distance <= nearestDistance) {
                    nearestDistance = distance;
                    selected = index;
                }
            }
            return selected;
        }

        private static Polygon viewPolygon(List<java.awt.Point> points) {
            Polygon polygon = new Polygon();
            for (java.awt.Point point : points) {
                polygon.addPoint(point.x, point.y);
            }
            return polygon;
        }

        private static boolean isValid(List<java.awt.Point> points) {
            double area = 0;
            int direction = 0;
            for (int index = 0; index < points.size(); index++) {
                java.awt.Point first = points.get(index);
                java.awt.Point second = points.get((index + 1) % points.size());
                java.awt.Point third = points.get((index + 2) % points.size());
                area += (double) first.x * second.y - (double) second.x * first.y;
                long cross = (long) (second.x - first.x) * (third.y - second.y)
                        - (long) (second.y - first.y) * (third.x - second.x);
                if (cross == 0) {
                    return false;
                }
                int currentDirection = Long.signum(cross);
                if (direction != 0 && direction != currentDirection) {
                    return false;
                }
                direction = currentDirection;
            }
            return Math.abs(area) >= 200;
        }
    }

    static final class PieceOutlineSelectionPanel
            extends ScalableImagePanel<List<GroundTruthAnnotationTool.Outline>> {
        private final Function<java.awt.Point, List<java.awt.Point>> clickProposer;
        private final Function<Rectangle, List<java.awt.Point>> rectangleProposer;
        private final JLabel status;
        private final List<List<GroundTruthAnnotationTool.Outline>> undoHistory = new ArrayList<>();
        private List<GroundTruthAnnotationTool.Outline> outlines;
        private boolean editMode;
        private boolean showRemoved;
        private java.awt.Point pressPoint;
        private int pressedButton;
        private Rectangle dragRectangle;
        private int selectedOutline = -1;
        private int activeOutline = -1;
        private int activeVertex = -1;

        PieceOutlineSelectionPanel(
                BufferedImage image,
                List<GroundTruthAnnotationTool.Outline> outlines,
                Function<java.awt.Point, List<java.awt.Point>> clickProposer,
                Function<Rectangle, List<java.awt.Point>> rectangleProposer,
                JLabel status) {
            super(image);
            this.outlines = copyOutlines(outlines);
            this.clickProposer = clickProposer;
            this.rectangleProposer = rectangleProposer;
            this.status = status;
            refreshStatus(null);
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    java.awt.Point imagePoint = toImage(event.getPoint());
                    pressedButton = event.getButton();
                    if (editMode && event.getButton() == MouseEvent.BUTTON1) {
                        int[] vertex = nearestVertex(event.getPoint());
                        if (vertex != null) {
                            selectedOutline = vertex[0];
                            activeOutline = vertex[0];
                            activeVertex = vertex[1];
                            rememberState();
                            repaint();
                        } else {
                            selectedOutline = outlineAt(imagePoint);
                            status.setText(selectedOutline < 0
                                    ? "Select an outline or turn off Edit outlines to add a missed piece."
                                    : "Selected outline; drag a vertex handle to adjust its border.");
                            repaint();
                        }
                        return;
                    }
                    pressPoint = imagePoint;
                    dragRectangle = new Rectangle(imagePoint);
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    if (!editMode && pressPoint != null) {
                        java.awt.Point imagePoint = toImage(event.getPoint());
                        Rectangle selection = rectangle(pressPoint, imagePoint);
                        boolean dragged = selection.width >= 8 || selection.height >= 8;
                        if (pressedButton == MouseEvent.BUTTON1) {
                            if (dragged) {
                                handleRectangleDrag(selection);
                            } else {
                                handleLeftClick(imagePoint);
                            }
                        } else if (pressedButton == MouseEvent.BUTTON3) {
                            handleRightClick(imagePoint);
                        }
                        pressPoint = null;
                        dragRectangle = null;
                        repaint();
                    }
                    activeOutline = -1;
                    activeVertex = -1;
                }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseDragged(MouseEvent event) {
                    if (editMode && activeOutline >= 0 && activeVertex >= 0) {
                        GroundTruthAnnotationTool.Outline outline = outlines.get(activeOutline);
                        List<GroundTruthAnnotationTool.PixelPoint> polygon =
                                new ArrayList<>(outline.polygon());
                        java.awt.Point point = toImage(event.getPoint());
                        polygon.set(activeVertex, new GroundTruthAnnotationTool.PixelPoint(point.x, point.y));
                        outlines.set(activeOutline, new GroundTruthAnnotationTool.Outline(
                                outline.id(), outline.source(), outline.status(), List.copyOf(polygon)));
                        refreshStatus("Adjusting " + outline.id() + ".");
                        repaint();
                        return;
                    }
                    if (!editMode && pressPoint != null && pressedButton == MouseEvent.BUTTON1) {
                        dragRectangle = rectangle(pressPoint, toImage(event.getPoint()));
                        repaint();
                    }
                }
            });
        }

        @Override
        List<GroundTruthAnnotationTool.Outline> value() {
            return copyOutlines(outlines);
        }

        @Override
        void paintAnnotations(Graphics2D graphics) {
            if (dragRectangle != null && (dragRectangle.width >= 8 || dragRectangle.height >= 8)) {
                java.awt.Point first = toView(new java.awt.Point(dragRectangle.x, dragRectangle.y));
                java.awt.Point second = toView(new java.awt.Point(
                        dragRectangle.x + dragRectangle.width, dragRectangle.y + dragRectangle.height));
                graphics.setColor(Color.ORANGE);
                graphics.setStroke(new BasicStroke(2));
                graphics.drawRect(first.x, first.y, second.x - first.x, second.y - first.y);
            }
            for (int index = 0; index < outlines.size(); index++) {
                GroundTruthAnnotationTool.Outline outline = outlines.get(index);
                if (outline.polygon().size() < 3
                        || (outline.status() == GroundTruthAnnotationTool.Status.REJECTED && !showRemoved)) {
                    continue;
                }
                List<java.awt.Point> points = outline.polygon().stream()
                        .map(point -> toView(new java.awt.Point(point.x(), point.y())))
                        .toList();
                Polygon polygon = new Polygon();
                points.forEach(point -> polygon.addPoint(point.x, point.y));
                graphics.setColor(switch (outline.status()) {
                    case PENDING -> Color.YELLOW;
                    case CONFIRMED -> Color.GREEN;
                    case REJECTED -> Color.RED;
                });
                graphics.setStroke(outline.status() == GroundTruthAnnotationTool.Status.REJECTED
                        ? new BasicStroke(1, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER,
                                10, new float[]{6, 6}, 0)
                        : new BasicStroke(index == selectedOutline ? 3 : 2));
                graphics.drawPolygon(polygon);
                java.awt.Rectangle bounds = polygon.getBounds();
                graphics.drawString(outline.id(), bounds.x, Math.max(12, bounds.y - 4));
                if (index == selectedOutline) {
                    for (java.awt.Point point : points) {
                        graphics.fillOval(point.x - 4, point.y - 4, 8, 8);
                    }
                }
            }
        }

        private void handleLeftClick(java.awt.Point point) {
            int index = outlineAt(point);
            if (index >= 0) {
                rememberState();
                GroundTruthAnnotationTool.Outline outline = outlines.get(index);
                GroundTruthAnnotationTool.Status status =
                        outline.status() == GroundTruthAnnotationTool.Status.PENDING
                                ? GroundTruthAnnotationTool.Status.CONFIRMED
                                : GroundTruthAnnotationTool.Status.PENDING;
                outlines.set(index, new GroundTruthAnnotationTool.Outline(
                        outline.id(), outline.source(), status, outline.polygon()));
                refreshStatus(outline.id() + (status == GroundTruthAnnotationTool.Status.CONFIRMED
                        ? " confirmed." : " returned to pending."));
                repaint();
                return;
            }

            List<java.awt.Point> polygon;
            try {
                polygon = clickProposer.apply(point);
            } catch (CvException exception) {
                refreshStatus("Boundary proposal failed: " + exception.getMessage());
                return;
            }
            if (polygon == null || polygon.size() < 3) {
                refreshStatus("No boundary proposal found; click closer to the piece center.");
                return;
            }
            addManualOutline(polygon);
        }

        private void handleRectangleDrag(Rectangle selection) {
            if (selection.width < 8 || selection.height < 8) {
                return;
            }
            List<java.awt.Point> polygon;
            try {
                polygon = rectangleProposer.apply(selection);
            } catch (CvException exception) {
                refreshStatus("Boundary proposal failed: " + exception.getMessage());
                return;
            }
            addManualOutline(polygon);
        }

        private void addManualOutline(List<java.awt.Point> polygon) {
            if (polygon == null || polygon.size() < 3) {
                refreshStatus("No boundary proposal found; try a tighter rectangle or click closer to the piece center.");
                return;
            }
            rememberState();
            int nextId = nextManualId();
            List<GroundTruthAnnotationTool.PixelPoint> points = polygon.stream()
                    .map(value -> new GroundTruthAnnotationTool.PixelPoint(value.x, value.y))
                    .toList();
            outlines.add(new GroundTruthAnnotationTool.Outline(
                    String.format("manual-%04d", nextId),
                    GroundTruthAnnotationTool.Source.MANUAL,
                    GroundTruthAnnotationTool.Status.PENDING,
                    points));
            refreshStatus("Added a yellow proposal. Left-click its outline to confirm or right-click to remove.");
            repaint();
        }

        private void handleRightClick(java.awt.Point point) {
            int index = outlineAt(point);
            if (index < 0) {
                refreshStatus("No outline at that point.");
                return;
            }
            rememberState();
            GroundTruthAnnotationTool.Outline outline = outlines.get(index);
            outlines.set(index, new GroundTruthAnnotationTool.Outline(
                    outline.id(),
                    outline.source(),
                    GroundTruthAnnotationTool.Status.REJECTED,
                    outline.polygon()));
            selectedOutline = -1;
            refreshStatus(outline.id() + " removed/rejected. Use Undo to restore it.");
            repaint();
        }

        private void setEditMode(boolean enabled) {
            editMode = enabled;
            selectedOutline = -1;
            status.setText(enabled
                    ? "Edit mode: click an outline, then drag its vertex handles."
                    : "Left-click confirms/adds; right-click removes/rejects.");
            repaint();
        }

        private void setShowRemoved(boolean enabled) {
            showRemoved = enabled;
            status.setText(enabled
                    ? "Removed outlines are red; left-click one to restore it as pending."
                    : "Left-click confirms/adds; right-click removes/rejects.");
            repaint();
        }

        private void undo() {
            if (undoHistory.isEmpty()) {
                refreshStatus("Nothing to undo.");
                return;
            }
            outlines = undoHistory.remove(undoHistory.size() - 1);
            selectedOutline = -1;
            refreshStatus("Last change undone.");
            repaint();
        }

        private void rememberState() {
            undoHistory.add(copyOutlines(outlines));
        }

        private int nextManualId() {
            for (int id = 1; ; id++) {
                String candidateId = String.format("manual-%04d", id);
                if (outlines.stream().noneMatch(outline -> outline.id().equals(candidateId))) {
                    return id;
                }
            }
        }

        private int outlineAt(java.awt.Point point) {
            int selected = -1;
            double smallestArea = Double.POSITIVE_INFINITY;
            for (int index = 0; index < outlines.size(); index++) {
                GroundTruthAnnotationTool.Outline outline = outlines.get(index);
                if ((outline.status() == GroundTruthAnnotationTool.Status.REJECTED && !showRemoved)
                        || outline.polygon().size() < 3) {
                    continue;
                }
                Polygon polygon = new Polygon();
                outline.polygon().forEach(vertex -> polygon.addPoint(vertex.x(), vertex.y()));
                double area = Math.abs(polygon.getBounds2D().getWidth() * polygon.getBounds2D().getHeight());
                if (polygon.contains(point) && area < smallestArea) {
                    selected = index;
                    smallestArea = area;
                }
            }
            return selected;
        }

        private int[] nearestVertex(java.awt.Point viewPoint) {
            int selectedIndex = -1;
            int selectedVertex = -1;
            double nearestDistance = 12 * 12;
            for (int index = 0; index < outlines.size(); index++) {
                GroundTruthAnnotationTool.Outline outline = outlines.get(index);
                if (outline.status() == GroundTruthAnnotationTool.Status.REJECTED && !showRemoved) {
                    continue;
                }
                for (int vertexIndex = 0; vertexIndex < outline.polygon().size(); vertexIndex++) {
                    GroundTruthAnnotationTool.PixelPoint vertex = outline.polygon().get(vertexIndex);
                    java.awt.Point view = toView(new java.awt.Point(vertex.x(), vertex.y()));
                    double dx = view.x - viewPoint.x;
                    double dy = view.y - viewPoint.y;
                    double distance = dx * dx + dy * dy;
                    if (distance <= nearestDistance) {
                        nearestDistance = distance;
                        selectedIndex = index;
                        selectedVertex = vertexIndex;
                    }
                }
            }
            return selectedIndex < 0 ? null : new int[]{selectedIndex, selectedVertex};
        }

        private void refreshStatus(String message) {
            long pending = outlines.stream()
                    .filter(outline -> outline.status() == GroundTruthAnnotationTool.Status.PENDING)
                    .count();
            long confirmed = outlines.stream()
                    .filter(outline -> outline.status() == GroundTruthAnnotationTool.Status.CONFIRMED)
                    .count();
            long rejected = outlines.stream()
                    .filter(outline -> outline.status() == GroundTruthAnnotationTool.Status.REJECTED)
                    .count();
            status.setText((message == null ? "" : message + " ")
                    + "Pending: " + pending + " | Confirmed: " + confirmed + " | Removed: " + rejected);
        }

        private static List<GroundTruthAnnotationTool.Outline> copyOutlines(
                List<GroundTruthAnnotationTool.Outline> source) {
            return source.stream()
                    .map(outline -> new GroundTruthAnnotationTool.Outline(
                            outline.id(), outline.source(), outline.status(), List.copyOf(outline.polygon())))
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        }
    }

    private static final class BoxSelectionPanel extends ScalableImagePanel<List<Rectangle>> {
        private final List<java.awt.Point> boardCorners;
        private final JLabel status;
        private final List<Rectangle> boxes = new ArrayList<>();
        private java.awt.Point start;
        private Rectangle activeBox;

        private BoxSelectionPanel(BufferedImage image, List<java.awt.Point> boardCorners, JLabel status) {
            super(image);
            this.boardCorners = boardCorners.stream().map(java.awt.Point::new).toList();
            this.status = status;
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    start = toImage(event.getPoint());
                    activeBox = new Rectangle(start);
                    repaint();
                }

                @Override
                public void mouseReleased(MouseEvent event) {
                    if (start == null) {
                        return;
                    }
                    Rectangle box = rectangle(start, toImage(event.getPoint()));
                    start = null;
                    activeBox = null;
                    Rectangle2D viewBox = viewRectangle(box);
                    if (box.width < 6 || box.height < 6) {
                        repaint();
                        return;
                    }
                    Polygon board = boardInView();
                    if (board.intersects(viewBox.getX(), viewBox.getY(),
                            viewBox.getWidth(), viewBox.getHeight())
                            || board.contains(viewBox.getCenterX(), viewBox.getCenterY())) {
                        status.setText("Box overlaps the board; skipped.");
                        repaint();
                        return;
                    }
                    boxes.add(box);
                    status.setText("Loose pieces labeled: " + boxes.size());
                    repaint();
                }
            });
            addMouseMotionListener(new MouseAdapter() {
                @Override
                public void mouseDragged(MouseEvent event) {
                    if (start != null) {
                        activeBox = rectangle(start, toImage(event.getPoint()));
                        repaint();
                    }
                }
            });
        }

        @Override
        List<Rectangle> value() {
            return boxes.stream().map(Rectangle::new).toList();
        }

        @Override
        void paintAnnotations(Graphics2D graphics) {
            graphics.setColor(Color.ORANGE);
            graphics.setStroke(new BasicStroke(3));
            graphics.drawPolygon(boardInView());
            graphics.setColor(Color.GREEN);
            graphics.setStroke(new BasicStroke(2));
            for (Rectangle box : boxes) {
                graphics.draw(viewRectangle(box));
            }
            if (activeBox != null) {
                graphics.draw(viewRectangle(activeBox));
            }
        }

        private void undo() {
            if (!boxes.isEmpty()) {
                boxes.remove(boxes.size() - 1);
                status.setText("Loose pieces labeled: " + boxes.size());
                repaint();
            }
        }

        private Rectangle2D viewRectangle(Rectangle source) {
            java.awt.Point first = toView(new java.awt.Point(source.x, source.y));
            java.awt.Point second = toView(new java.awt.Point(source.x + source.width, source.y + source.height));
            return new Rectangle2D.Double(first.x, first.y, second.x - first.x, second.y - first.y);
        }

        private Polygon boardInView() {
            return QuadrilateralSelectionPanel.viewPolygon(boardCorners.stream().map(this::toView).toList());
        }
    }

    private static Rectangle rectangle(java.awt.Point first, java.awt.Point second) {
        int x = Math.min(first.x, second.x);
        int y = Math.min(first.y, second.y);
        return new Rectangle(x, y, Math.abs(first.x - second.x), Math.abs(first.y - second.y));
    }
}
