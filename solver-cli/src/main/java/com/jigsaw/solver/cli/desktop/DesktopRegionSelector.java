package com.jigsaw.solver.cli.desktop;

import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.function.UnaryOperator;

import javax.imageio.ImageIO;

import com.jigsaw.solver.image.JigsawImageService;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPreview;
import com.jigsaw.solver.image.JigsawImageService.AnnotationRegions;
import com.jigsaw.solver.image.JigsawImageService.BoardSampleWarning;
import com.jigsaw.solver.image.JigsawImageService.RegionSelector;

public final class DesktopRegionSelector implements RegionSelector {
    private static final String LOOSE_AREA_TITLE = "Select loose-piece area";
    private final QuadrilateralSelector selector;
    private final SampleInspector inspector;
    private final WarningPrompt warningPrompt;
    private final CountReader countReader;
    private final CountPrompt countPrompt;

    public DesktopRegionSelector() {
        this((image, title, instruction, autoFix, initialCorners, optional, savedWithoutReference) -> {
            if (title.equals(LOOSE_AREA_TITLE)) {
                return ImageAnnotationDialog.selectLoosePolygon(image, title, instruction, initialCorners);
            }
            return optional
                    ? ImageAnnotationDialog.selectOptionalQuadrilateral(
                            image, title, instruction, initialCorners, savedWithoutReference)
                    : ImageAnnotationDialog.selectQuadrilateral(image, title, instruction, autoFix, initialCorners);
        });
    }

    DesktopRegionSelector(QuadrilateralSelector selector) {
        this(selector, (preview, points) -> JigsawImageService.inspectBoardSamples(preview,
                points.stream().map(point -> new AnnotationPoint(point.x, point.y)).toList()),
                ImageAnnotationDialog::confirmBoardSampleWarning);
    }

    DesktopRegionSelector(QuadrilateralSelector selector, SampleInspector inspector, WarningPrompt warningPrompt) {
        this(selector, inspector, warningPrompt, BoxPieceCountReader::read,
                ImageAnnotationDialog::selectPuzzlePieceCount);
    }

    DesktopRegionSelector(QuadrilateralSelector selector, SampleInspector inspector, WarningPrompt warningPrompt,
            CountReader countReader, CountPrompt countPrompt) {
        this.selector = selector;
        this.inspector = inspector;
        this.warningPrompt = warningPrompt;
        this.countReader = countReader;
        this.countPrompt = countPrompt;
    }

    @Override
    public AnnotationRegions select(AnnotationPreview selectionPreview, Optional<AnnotationRegions> previous)
            throws IOException {
        BufferedImage preview = ImageIO.read(new ByteArrayInputStream(selectionPreview.png()));
        if (preview == null) {
            throw new IOException("Could not decode the annotation preview.");
        }
        AnnotationRegions saved = previous.orElse(null);
        List<Point> initialReference = saved != null && saved.referenceCorners() != null
                ? toPreview(saved.referenceCorners(), preview, selectionPreview)
                : null;
        List<Point> initialReferenceObject = saved != null && saved.referenceObjectCorners() != null
                ? toPreview(saved.referenceObjectCorners(), preview, selectionPreview)
                : null;
        List<Point> initialBoard = saved == null ? null : toPreview(saved.board(), preview, selectionPreview);
        List<Point> initialLoose = saved == null
                ? null
                : toPreview(saved.loosePieceRegion(), preview, selectionPreview);
        boolean savedWithoutReference = saved != null && saved.referenceCorners() == null;
        List<Point> reference = selector.select(
                preview, "Select reference artwork",
                savedWithoutReference
                        ? "No reference artwork was saved. Click Submit to keep this, or draw an outline to add one; "
                                + "Auto-fix corners can suggest nearby edges."
                        : initialReference == null
                                ? "Draw a rough box around the reference artwork, then adjust its four corners. "
                                        + "Use Auto-fix corners to suggest nearby image edges; review or adjust "
                                        + "the result, or skip if there is no reference."
                                : "Adjust the saved reference-artwork corners if needed; Auto-fix corners can "
                                        + "suggest nearby image edges. Review the result before submitting.",
                corners -> new BoardCornerRefiner().refineReference(preview, corners),
                initialReference, true, savedWithoutReference);
        List<Point> referenceObject = selector.select(
                preview, "Select reference-object footprint",
                initialReferenceObject == null
                        ? "If a physical reference box or sheet is present, outline its entire visible footprint, "
                                + "including lid borders and side surfaces. Skip if absent. This is separate from "
                                + "the printed-artwork crop."
                        : "Adjust the saved full reference-object footprint, including lid borders and visible "
                                + "sides, or skip if the object is no longer present.",
                null, initialReferenceObject, true,
                saved != null && saved.referenceObjectCorners() == null);
        List<Point> board;
        while (true) {
            board = selector.select(
                    preview, "Select puzzle board",
                    "<html>Drag a rough box, then align all four corners with the actual board. "
                            + "Leave unobstructed table visible outside the board, especially near its corners.<br>"
                            + "Use Auto-fix corners if helpful; review the corners before submitting.</html>",
                    corners -> new BoardCornerRefiner().refine(preview, corners), initialBoard, false, false);
            BoardSampleWarning warning = inspector.inspect(selectionPreview, board);
            if (!warning.unreliable()) {
                break;
            }
            WarningAction action = warningPrompt.prompt(preview, warning);
            if (action == WarningAction.CANCEL) {
                throw new IOException("Board selection was cancelled; annotation was not published.");
            }
            if (action == WarningAction.CONTINUE) {
                break;
            }
            initialBoard = board;
        }
        List<Point> loose = selector.select(
                preview, LOOSE_AREA_TITLE,
                initialLoose == null
                        ? "<html>Draw a box around all loose pieces, including those on the board, with a margin."
                                + "<br>Drag handles; Shift-click an edge to add a point, right-click to remove one.</html>"
                        : "<html>Drag saved handles; Shift-click an edge to add a point, right-click to remove one.</html>",
                null, initialLoose, false, false);
        return new AnnotationRegions(
                toSource(board, preview, selectionPreview), toSource(loose, preview, selectionPreview),
                reference == null ? null : toSource(reference, preview, selectionPreview),
                referenceObject == null ? null : toSource(referenceObject, preview, selectionPreview));
    }

    @Override
    public boolean requiresPuzzlePieceCountConfirmation() {
        return true;
    }

    @Override
    public boolean puzzlePieceCountIsNominal() {
        return true;
    }

    @Override
    public Integer confirmPuzzlePieceCount(Integer previousCount) throws IOException {
        return confirmPuzzlePieceCount(previousCount, null);
    }

    @Override
    public boolean requiresBoxPieceCountPreview() {
        return true;
    }

    @Override
    public Integer confirmPuzzlePieceCount(Integer previousCount, AnnotationPreview box) throws IOException {
        BoxPieceCountReader.Suggestion suggestion = new BoxPieceCountReader.Suggestion(null, 0,
                previousCount == null
                        ? "No box region was selected."
                        : "Keeping the saved count as the initial value.");
        if (previousCount == null && box != null) {
            try {
                suggestion = countReader.read(box.png());
            } catch (IOException exception) {
                if (Thread.currentThread().isInterrupted()) {
                    throw exception;
                }
                suggestion = new BoxPieceCountReader.Suggestion(null, 0, exception.getMessage());
            }
        }
        return countPrompt.confirm(previousCount, suggestion);
    }

    @FunctionalInterface
    interface QuadrilateralSelector {
        List<Point> select(BufferedImage image, String title, String instruction,
                UnaryOperator<List<Point>> autoFix, List<Point> initialCorners,
                boolean optional, boolean savedWithoutReference) throws IOException;
    }

    @FunctionalInterface
    interface SampleInspector {
        BoardSampleWarning inspect(AnnotationPreview preview, List<Point> board) throws IOException;
    }

    @FunctionalInterface
    interface WarningPrompt {
        WarningAction prompt(BufferedImage preview, BoardSampleWarning warning) throws IOException;
    }

    @FunctionalInterface
    interface CountReader {
        BoxPieceCountReader.Suggestion read(byte[] png) throws IOException;
    }

    @FunctionalInterface
    interface CountPrompt {
        Integer confirm(Integer previous, BoxPieceCountReader.Suggestion suggestion) throws IOException;
    }

    enum WarningAction {
        CONTINUE, RETRY, CANCEL
    }

    private static List<Point> toPreview(
            List<AnnotationPoint> points, BufferedImage preview, AnnotationPreview photo) {
        return points.stream().map(point -> new Point(
                Math.min(preview.getWidth() - 1,
                        (int) Math.round((double) point.x() * preview.getWidth() / photo.sourceWidth())),
                Math.min(preview.getHeight() - 1,
                        (int) Math.round((double) point.y() * preview.getHeight() / photo.sourceHeight()))))
                .toList();
    }

    private static List<AnnotationPoint> toSource(
            List<Point> points, BufferedImage preview, AnnotationPreview photo) {
        return points.stream().map(point -> new AnnotationPoint(
                Math.min(photo.sourceWidth() - 1,
                        (int) Math.round((double) point.x * photo.sourceWidth() / preview.getWidth())),
                Math.min(photo.sourceHeight() - 1,
                        (int) Math.round((double) point.y * photo.sourceHeight() / preview.getHeight()))))
                .toList();
    }
}
