package com.jigsaw.solver.cli.desktop;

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
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;

import com.jigsaw.solver.image.CoordinatePoint;
import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.JigsawImageService.BoardSample;
import com.jigsaw.solver.image.JigsawImageService.BoardSampleWarning;

final class ImageAnnotationDialog {
    private ImageAnnotationDialog() {
    }

    static void selectRectangle(BufferedImage image, String title, String instruction)
            throws IOException {
        selectRectangle(image, title, instruction, null);
    }

    static Integer selectPuzzlePieceCount(Integer previousCount) throws IOException {
        return selectPuzzlePieceCount(previousCount, new BoxPieceCountReader.Suggestion(null, 0, ""));
    }

    static Integer selectPuzzlePieceCount(Integer previousCount, BoxPieceCountReader.Suggestion suggestion)
            throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Puzzle piece count confirmation needs a desktop session.");
        }
        AtomicReference<Integer> selected = new AtomicReference<>();
        AtomicReference<Boolean> completed = new AtomicReference<>(false);
        try {
            SwingUtilities.invokeAndWait(() -> {
                String[] choices = {suggestion.count() == null ? "Enter approximate count" : "Review box suggestion",
                        "I don't know", "Cancel"};
                String message = suggestion.message();
                if (suggestion.count() != null) {
                    message += "\nSuggested count: " + suggestion.count()
                            + ". OCR score: " + String.format(java.util.Locale.ROOT, "%.2f", suggestion.confidence())
                            + " (not a probability of correctness)."
                            + "\nThis is a nominal box count, not verified grid dimensions. Review or correct it.";
                }
                int choice = JOptionPane.showOptionDialog(null,
                        message + "\nDo you know the approximate number of pieces (for example, the number on the box)?",
                        "Puzzle piece count", JOptionPane.DEFAULT_OPTION, JOptionPane.QUESTION_MESSAGE,
                        null, choices, choices[1]);
                if (choice == 1) {
                    completed.set(true);
                    return;
                }
                if (choice != 0) {
                    return;
                }
                Integer initialCount = previousCount == null ? suggestion.count() : previousCount;
                Object initialValue = initialCount == null ? "" : initialCount.toString();
                while (selected.get() == null) {
                    Object response = JOptionPane.showInputDialog(null, "Enter the approximate puzzle piece count.",
                            "Puzzle piece count",
                            JOptionPane.QUESTION_MESSAGE, null, null, initialValue);
                    if (response == null) {
                        return;
                    }
                    Integer count = parsePuzzlePieceCount(response.toString());
                    if (count != null) {
                        selected.set(count);
                        completed.set(true);
                    } else {
                        JOptionPane.showMessageDialog(null, "Enter a positive whole number.",
                                "Invalid puzzle piece count", JOptionPane.ERROR_MESSAGE);
                        initialValue = response;
                    }
                }
            });
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Puzzle piece count confirmation was interrupted.", exception);
        } catch (InvocationTargetException exception) {
            throw new IOException("Could not open puzzle piece count confirmation.", exception);
        }
        if (!completed.get()) {
            throw new IOException("Puzzle piece count confirmation was cancelled; annotation was not published.");
        }
        return selected.get();
    }

    static DesktopRegionSelector.WarningAction confirmBoardSampleWarning(
            BufferedImage preview, BoardSampleWarning warning) throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Board sample confirmation needs a desktop session.");
        }
        AtomicReference<DesktopRegionSelector.WarningAction> result = new AtomicReference<>(
                DesktopRegionSelector.WarningAction.CANCEL);
        try {
            SwingUtilities.invokeAndWait(() -> {
                JPanel content = new JPanel(new BorderLayout(4, 4));
                content.add(new JLabel("<html>Background removal may remove puzzle artwork. "
                        + "Solid outline: board; dashed outline: sampling area; shaded area: outside photo.<br>"
                        + "Review the numbered patches and keep the selection corners on the actual board.</html>"),
                        BorderLayout.NORTH);
                content.add(new BoardSamplePanel(preview, warning), BorderLayout.CENTER);
                content.add(new JLabel(sampleDetails(warning)), BorderLayout.SOUTH);
                String[] choices = {"Continue anyway", "Reselect board", "Cancel"};
                int choice = JOptionPane.showOptionDialog(null,
                        content,
                        "Board background samples may be unreliable", JOptionPane.DEFAULT_OPTION,
                        JOptionPane.WARNING_MESSAGE, null, choices, choices[1]);
                if (choice == 0) {
                    result.set(DesktopRegionSelector.WarningAction.CONTINUE);
                } else if (choice == 1) {
                    result.set(DesktopRegionSelector.WarningAction.RETRY);
                }
            });
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IOException("Board sample confirmation was interrupted.", exception);
        } catch (InvocationTargetException exception) {
            throw new IOException("Could not open board sample confirmation.", exception);
        }
        return result.get();
    }

    static String sampleDetails(BoardSampleWarning warning) {
        String[] names = {"1 Top left", "2 Top right", "3 Bottom right", "4 Bottom left"};
        StringBuilder text = new StringBuilder("<html>");
        if (warning.outsidePhoto()) {
            text.append("Too much of the sampling area extends beyond the photo to check the table.<br>");
        }
        for (int i = 0; i < warning.samples().size(); i++) {
            BoardSample sample = warning.samples().get(i);
            List<String> reasons = new ArrayList<>();
            addOffPhotoReason(reasons, "left", sample.offLeft());
            addOffPhotoReason(reasons, "top", sample.offTop());
            addOffPhotoReason(reasons, "right", sample.offRight());
            addOffPhotoReason(reasons, "bottom", sample.offBottom());
            if (sample.tooVaried()) {
                reasons.add("too varied");
            }
            if (sample.differentColor()) {
                reasons.add("differs in color from other corners");
            }
            String status = sample.failed() ? "FAIL" : sample.checked() ? "PASS" : "NOT CHECKED";
            text.append(names[i]).append(": ").append(status)
                    .append(reasons.isEmpty() ? "" : " - " + String.join(", ", reasons))
                    .append("<br>");
        }
        return text.append("Samples are heuristic; clear obstructions or retake the photo if needed.</html>")
                .toString();
    }

    private static void addOffPhotoReason(List<String> reasons, String edge, double distance) {
        if (distance > 0) {
            reasons.add("off photo " + edge + " by about " + Math.max(1, Math.round(distance)) + " source px");
        }
    }

    static final class BoardSamplePanel extends JPanel {
        private final transient BufferedImage image;
        private final transient BoardSampleWarning warning;

        BoardSamplePanel(BufferedImage image, BoardSampleWarning warning) {
            this.image = image;
            this.warning = warning;
            setPreferredSize(new Dimension(760, 420));
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g.setColor(new Color(80, 80, 80));
                g.fillRect(0, 0, getWidth(), getHeight());
                double padding = Math.max(image.getWidth(), image.getHeight()) * 0.05;
                double minX = -padding;
                double minY = -padding;
                double maxX = image.getWidth() + padding;
                double maxY = image.getHeight() + padding;
                for (CoordinatePoint point : warning.expandedOutline()) {
                    minX = Math.min(minX, point.x() - padding);
                    minY = Math.min(minY, point.y() - padding);
                    maxX = Math.max(maxX, point.x() + padding);
                    maxY = Math.max(maxY, point.y() + padding);
                }
                double scale = Math.min(getWidth() / (maxX - minX), getHeight() / (maxY - minY));
                double ox = (getWidth() - (maxX - minX) * scale) / 2 - minX * scale;
                double oy = (getHeight() - (maxY - minY) * scale) / 2 - minY * scale;
                g.drawImage(image, (int) Math.round(ox), (int) Math.round(oy),
                        (int) Math.round(image.getWidth() * scale),
                        (int) Math.round(image.getHeight() * scale), null);
                drawOutline(g, warning.board(), ox, oy, scale, Color.WHITE, false);
                drawOutline(g, warning.expandedOutline(), ox, oy, scale, Color.YELLOW, true);
                for (int i = 0; i < warning.samples().size(); i++) {
                    BoardSample sample = warning.samples().get(i);
                    Color color = sample.failed() ? Color.RED : sample.checked() ? Color.GREEN : Color.LIGHT_GRAY;
                    drawOutline(g, sample.outline(), ox, oy, scale, color, sample.failed() || !sample.checked());
                    double x = sample.outline().stream().mapToDouble(CoordinatePoint::x).average().orElseThrow();
                    double y = sample.outline().stream().mapToDouble(CoordinatePoint::y).average().orElseThrow();
                    int px = (int) Math.round(ox + x * scale);
                    int py = (int) Math.round(oy + y * scale);
                    int labelX = px + (i == 0 || i == 3 ? 20 : -20);
                    int labelY = py + (i < 2 ? 20 : -20);
                    g.setColor(Color.BLACK);
                    g.setStroke(new BasicStroke(2));
                    g.drawLine(px, py, labelX, labelY);
                    g.setColor(Color.BLACK);
                    g.fillOval(labelX - 10, labelY - 10, 20, 20);
                    g.setColor(Color.WHITE);
                    g.drawString(Integer.toString(i + 1), labelX - 4, labelY + 5);
                }
            } finally {
                g.dispose();
            }
        }

        private static void drawOutline(Graphics2D g, List<CoordinatePoint> points, double ox, double oy,
                double scale, Color color, boolean dashed) {
            if (points.isEmpty()) {
                return;
            }
            Path2D path = new Path2D.Double();
            path.moveTo(ox + points.get(0).x() * scale, oy + points.get(0).y() * scale);
            for (int i = 1; i < points.size(); i++) {
                path.lineTo(ox + points.get(i).x() * scale, oy + points.get(i).y() * scale);
            }
            path.closePath();
            g.setStroke(new BasicStroke(4));
            g.setColor(Color.BLACK);
            g.draw(path);
            g.setStroke(dashed
                    ? new BasicStroke(2, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10,
                            new float[]{6, 4}, 0)
                    : new BasicStroke(2));
            g.setColor(color);
            g.draw(path);
        }
    }

    static Integer parsePuzzlePieceCount(String value) {
        if (value == null) {
            return null;
        }
        try {
            int count = Integer.parseInt(value.trim());
            return count > 0 ? count : null;
        } catch (NumberFormatException exception) {
            return null;
        }
    }

    static Rectangle selectRectangle(
            BufferedImage image, String title, String instruction, Rectangle initialSelection)
            throws IOException {
        DialogResult<Rectangle> result = show(title, instruction, image, panel -> {
            RectangleSelectionPanel selectionPanel = new RectangleSelectionPanel(image, initialSelection);
            panel.add(selectionPanel, BorderLayout.CENTER);
            return selectionPanel;
        });
        if (result.action() != DialogAction.SUBMIT || result.value() == null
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
        return selectQuadrilateral(image, title, instruction, autoFix, initialCorners, false, false);
    }

    static List<java.awt.Point> selectOptionalQuadrilateral(
            BufferedImage image, String title, String instruction,
            List<java.awt.Point> initialCorners, boolean savedWithoutReference) throws IOException {
        return selectQuadrilateral(image, title, instruction, null, initialCorners, true, savedWithoutReference);
    }

    static List<java.awt.Point> selectLoosePolygon(BufferedImage image, String title, String instruction,
            List<java.awt.Point> initialCorners) throws IOException {
        DialogResult<List<java.awt.Point>> result = show(title, instruction, image, panel -> {
            QuadrilateralSelectionPanel selectionPanel = new QuadrilateralSelectionPanel(image, initialCorners, true);
            panel.add(selectionPanel, BorderLayout.CENTER);
            return selectionPanel;
        }, false, points -> validLoosePolygon(points, image.getWidth(), image.getHeight()));
        return loosePolygonResult(result, image.getWidth(), image.getHeight());
    }

    static List<java.awt.Point> loosePolygonResult(DialogResult<List<java.awt.Point>> result, int width, int height)
            throws IOException {
        if (result.action() != DialogAction.SUBMIT) {
            throw new IOException("Loose-piece area selection was cancelled.");
        }
        if (!validLoosePolygon(result.value(), width, height)) {
            throw new IOException("Loose-piece area is not a valid polygon.");
        }
        return result.value();
    }

    static boolean validLoosePolygon(List<java.awt.Point> points, int width, int height) {
        try {
            JigsawImageService.validateLoosePieceRegion(points == null
                    ? null
                    : points.stream().map(point -> new AnnotationPoint(point.x, point.y)).toList(), width, height);
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    private static List<java.awt.Point> selectQuadrilateral(
            BufferedImage image, String title, String instruction,
            UnaryOperator<List<java.awt.Point>> autoFix, List<java.awt.Point> initialCorners,
            boolean optional, boolean savedWithoutReference) throws IOException {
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
                        status.setText("Draw a rough quadrilateral first.");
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
        }, optional);
        return quadrilateralResult(result, optional, savedWithoutReference);
    }

    static List<java.awt.Point> quadrilateralResult(
            DialogResult<List<java.awt.Point>> result, boolean optional, boolean savedWithoutReference)
            throws IOException {
        if (optional && (result.action() == DialogAction.SKIP
                || (savedWithoutReference && result.action() == DialogAction.SUBMIT && result.value() == null))) {
            return null;
        }
        if (result.action() != DialogAction.SUBMIT || result.value() == null || result.value().size() != 4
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
        if (result.action() != DialogAction.SUBMIT || result.value() == null || result.value().isEmpty()) {
            throw new IOException("Piece annotation was cancelled or contains no labeled pieces.");
        }
        return result.value();
    }

    private static <T, P extends ScalableImagePanel<T>> DialogResult<T> show(
            String title,
            String instruction,
            BufferedImage image,
            PanelFactory<P> panelFactory) throws IOException {
        return show(title, instruction, image, panelFactory, false);
    }

    private static <T, P extends ScalableImagePanel<T>> DialogResult<T> show(
            String title,
            String instruction,
            BufferedImage image,
            PanelFactory<P> panelFactory,
            boolean optional) throws IOException {
        return show(title, instruction, image, panelFactory, optional, value -> true);
    }

    private static <T, P extends ScalableImagePanel<T>> DialogResult<T> show(
            String title, String instruction, BufferedImage image, PanelFactory<P> panelFactory,
            boolean optional, Predicate<T> valid) throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Image annotation needs a desktop environment.");
        }
        AtomicReference<DialogResult<T>> result = new AtomicReference<>(new DialogResult<>(DialogAction.CANCEL, null));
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
                JLabel validation = new JLabel();
                submit.addActionListener(event -> {
                    T value = selectionPanel.value();
                    if (!valid.test(value)) {
                        validation.setText("Draw a non-crossing boundary with at least three distinct points.");
                        return;
                    }
                    result.set(new DialogResult<>(DialogAction.SUBMIT, value));
                    window.dispose();
                });
                cancel.addActionListener(event -> window.dispose());
                buttons.add(validation);
                buttons.add(submit);
                if (optional) {
                    JButton skip = new JButton("Skip region");
                    skip.addActionListener(event -> {
                        result.set(new DialogResult<>(DialogAction.SKIP, null));
                        window.dispose();
                    });
                    buttons.add(skip);
                }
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

    enum DialogAction {
        SUBMIT, SKIP, CANCEL
    }

    record DialogResult<T>(DialogAction action, T value) {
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

        final Rectangle2D viewRectangle(Rectangle source) {
            java.awt.Point first = toView(new java.awt.Point(source.x, source.y));
            java.awt.Point second = toView(new java.awt.Point(source.x + source.width, source.y + source.height));
            return new Rectangle2D.Double(first.x, first.y, second.x - first.x, second.y - first.y);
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
    }

    static final class QuadrilateralSelectionPanel
            extends
                ScalableImagePanel<List<java.awt.Point>> {
        private List<java.awt.Point> corners;
        private java.awt.Point start;
        private java.awt.Point current;
        private int activeCorner = -1;

        QuadrilateralSelectionPanel(BufferedImage image, List<java.awt.Point> initialCorners) {
            this(image, initialCorners, false);
        }

        QuadrilateralSelectionPanel(BufferedImage image, List<java.awt.Point> initialCorners, boolean allowPolygon) {
            super(image);
            if (initialCorners != null) {
                setCorners(initialCorners);
            }
            addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent event) {
                    java.awt.Point point = toImage(event.getPoint());
                    if (allowPolygon && corners != null && SwingUtilities.isRightMouseButton(event)) {
                        int corner = nearestCorner(event.getPoint());
                        if (corner >= 0 && corners.size() > 3) {
                            corners.remove(corner);
                            repaint();
                        }
                        return;
                    }
                    if (!SwingUtilities.isLeftMouseButton(event)) {
                        return;
                    }
                    if (corners == null) {
                        start = point;
                        current = point;
                        return;
                    }
                    if (allowPolygon && event.isShiftDown()) {
                        int edge = nearestEdge(event.getPoint());
                        if (edge >= 0) {
                            corners.add(edge + 1, point);
                            activeCorner = edge + 1;
                            repaint();
                        }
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

        private int nearestEdge(java.awt.Point viewPoint) {
            int selected = -1;
            double nearestDistance = 12 * 12;
            for (int index = 0; index < corners.size(); index++) {
                java.awt.Point a = toView(corners.get(index));
                java.awt.Point b = toView(corners.get((index + 1) % corners.size()));
                double distance = Line2D.ptSegDistSq(a.x, a.y, b.x, b.y, viewPoint.x, viewPoint.y);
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

    static final class BoxSelectionPanel extends ScalableImagePanel<List<Rectangle>> {
        private final List<java.awt.Point> boardCorners;
        private final JLabel status;
        private final List<Rectangle> boxes = new ArrayList<>();
        private java.awt.Point start;
        private Rectangle activeBox;

        BoxSelectionPanel(BufferedImage image, List<java.awt.Point> boardCorners, JLabel status) {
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

        void undo() {
            if (!boxes.isEmpty()) {
                boxes.remove(boxes.size() - 1);
                status.setText("Loose pieces labeled: " + boxes.size());
                repaint();
            }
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
