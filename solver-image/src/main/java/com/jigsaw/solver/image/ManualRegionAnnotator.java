package com.jigsaw.solver.image;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.awt.GraphicsEnvironment;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.List;

final class ManualRegionAnnotator {
    private static final int MAXIMUM_PREVIEW_DIMENSION = 1400;

    Regions select(Mat source) throws IOException {
        if (GraphicsEnvironment.isHeadless()) {
            throw new IOException("Manual selection needs a desktop. Use an explicit reference image in headless mode.");
        }
        BufferedImage preview = createPreview(source);
        double scale = (double) source.cols() / preview.getWidth();
        Rectangle referenceSelection = ImageAnnotationDialog.selectRectangle(
                preview, "Select reference artwork",
                "Drag a rectangle around the printed puzzle image (for example, the box artwork).");
        Rect reference = toSourceRectangle(new Rect(
                        referenceSelection.x, referenceSelection.y,
                        referenceSelection.width, referenceSelection.height),
                scale, source.cols(), source.rows());
        List<java.awt.Point> boardCorners = ImageAnnotationDialog.selectQuadrilateral(
                preview, "Select puzzle board",
                "Drag a rough box around the partly assembled board, then drag the four corners onto its edges. "
                        + "Click Submit when the outline follows the board.");
        List<Point> sourceCorners = boardCorners.stream()
                .map(point -> new Point(
                        (double) point.x * source.cols() / preview.getWidth(),
                        (double) point.y * source.rows() / preview.getHeight()))
                .toList();
        return new Regions(reference, sourceCorners);
    }

    void writeSelections(Mat source, Regions regions, java.nio.file.Path outputDirectory) throws IOException {
        Mat reference = source.submat(regions.reference());
        Point[] corners = regions.boardCorners().toArray(Point[]::new);
        MatOfPoint boardContour = new MatOfPoint(corners);
        Mat board = PerspectiveCropper.rectify(source, corners);
        Mat loosePieces = source.clone();
        Mat annotated = source.clone();
        try {
            Imgproc.fillPoly(loosePieces, List.of(boardContour), new Scalar(127, 127, 127));
            Imgproc.rectangle(annotated, regions.reference(), new Scalar(0, 220, 0), 8);
            Imgproc.polylines(annotated, List.of(boardContour), true, new Scalar(0, 140, 255), 8);
            Imgproc.putText(annotated, "Reference", new org.opencv.core.Point(
                            regions.reference().x, Math.max(40, regions.reference().y - 15)),
                    Imgproc.FONT_HERSHEY_SIMPLEX, 2, new Scalar(0, 220, 0), 5);
            Imgproc.putText(annotated, "Board", new org.opencv.core.Point(
                            (int) corners[0].x, Math.max(40, (int) corners[0].y - 15)),
                    Imgproc.FONT_HERSHEY_SIMPLEX, 2, new Scalar(0, 140, 255), 5);

            OpenCvImages.writeImage(outputDirectory.resolve("reference-manual.jpg"), reference);
            OpenCvImages.writeImage(outputDirectory.resolve("board-region.jpg"), board);
            OpenCvImages.writeImage(outputDirectory.resolve("loose-pieces-excluding-board.jpg"), loosePieces);
            OpenCvImages.writeImage(outputDirectory.resolve("manual-regions.jpg"), annotated);
        } finally {
            reference.release();
            board.release();
            boardContour.release();
            loosePieces.release();
            annotated.release();
        }
    }

    static BufferedImage createPreview(Mat source) {
        Mat preview = createPreviewMat(source);
        try {
            int width = preview.cols();
            int height = preview.rows();
            byte[] pixels = new byte[width * height * 3];
            preview.get(0, 0, pixels);
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR);
            byte[] imagePixels = ((java.awt.image.DataBufferByte) image.getRaster()
                    .getDataBuffer()).getData();
            System.arraycopy(pixels, 0, imagePixels, 0, pixels.length);
            return image;
        } finally {
            preview.release();
        }
    }

    static Mat createPreviewMat(Mat source) {
        double scale = Math.min(1, (double) MAXIMUM_PREVIEW_DIMENSION
                / Math.max(source.cols(), source.rows()));
        Mat preview = new Mat();
        Imgproc.resize(source, preview, new Size(source.cols() * scale, source.rows() * scale));
        return preview;
    }

    static Rect toSourceRectangle(Rect rectangle, double scale, int sourceWidth, int sourceHeight) {
        int x = Math.min(sourceWidth - 1, (int) Math.round(rectangle.x * scale));
        int y = Math.min(sourceHeight - 1, (int) Math.round(rectangle.y * scale));
        int right = Math.min(sourceWidth, (int) Math.round((rectangle.x + rectangle.width) * scale));
        int bottom = Math.min(sourceHeight, (int) Math.round((rectangle.y + rectangle.height) * scale));
        return new Rect(
                x, y, Math.max(1, right - x), Math.max(1, bottom - y));
    }

    record Regions(Rect reference, List<Point> boardCorners) {
    }
}
