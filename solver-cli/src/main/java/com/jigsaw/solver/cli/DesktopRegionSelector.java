package com.jigsaw.solver.cli;

import com.jigsaw.solver.image.JigsawImageService.AnnotationPoint;
import com.jigsaw.solver.image.JigsawImageService.AnnotationPreview;
import com.jigsaw.solver.image.JigsawImageService.AnnotationRegions;
import com.jigsaw.solver.image.JigsawImageService.RegionSelector;

import javax.imageio.ImageIO;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

final class DesktopRegionSelector implements RegionSelector {
    @Override
    public AnnotationRegions select(AnnotationPreview selectionPreview, Optional<AnnotationRegions> previous)
            throws IOException {
        BufferedImage preview = ImageIO.read(new ByteArrayInputStream(selectionPreview.png()));
        if (preview == null) {
            throw new IOException("Could not decode the annotation preview.");
        }
        AnnotationRegions saved = previous.orElse(null);
        List<Point> initialReference = saved == null || saved.referenceCorners() == null ? null
                : toPreview(saved.referenceCorners(), preview, selectionPreview);
        List<Point> initialBoard = saved == null ? null : toPreview(saved.board(), preview, selectionPreview);
        List<Point> initialLoose = saved == null ? null : toPreview(saved.loosePieceRegion(), preview, selectionPreview);
        List<Point> reference = ImageAnnotationDialog.selectQuadrilateral(
                preview, "Select reference artwork",
                initialReference == null
                        ? "Drag a rough box around the puzzle reference artwork, then drag the four numbered "
                                + "corners to its edges. Click Submit when the outline fits the artwork."
                        : "Adjust the saved reference-artwork corners if needed, then click Submit.",
                null, initialReference);
        List<Point> board = ImageAnnotationDialog.selectQuadrilateral(
                preview, "Select puzzle board",
                initialBoard == null
                        ? "Drag a rough box around the board, then drag the four numbered corners onto its corners. "
                                + "Click Auto-fix corners to snap toward nearby edges, review or adjust the result, "
                                + "then click Submit."
                        : "Adjust the saved board corners if needed, then click Submit.",
                corners -> new BoardCornerRefiner().refine(preview, corners), initialBoard);
        List<Point> loose = ImageAnnotationDialog.selectQuadrilateral(
                preview, "Select loose-piece area",
                initialLoose == null
                        ? "Drag a rough box around all loose pieces, including pieces lying on the board, then "
                                + "adjust its four corners. Include a margin around the pieces. Click Submit."
                        : "Adjust the saved loose-piece area if needed, then click Submit.",
                null, initialLoose);
        return new AnnotationRegions(
                toSource(board, preview, selectionPreview), toSource(loose, preview, selectionPreview),
                toSource(reference, preview, selectionPreview));
    }

    private static List<Point> toPreview(
            List<AnnotationPoint> points, BufferedImage preview, AnnotationPreview photo) {
        return points.stream().map(point -> new Point(
                (int) Math.round((double) point.x() * preview.getWidth() / photo.sourceWidth()),
                (int) Math.round((double) point.y() * preview.getHeight() / photo.sourceHeight()))).toList();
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
