package com.jigsaw.solver.image.internal.detection;

import java.util.ArrayList;
import java.util.List;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfDouble;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.internal.detection.LoosePieceDetectionPipeline.PieceSizeEstimate;

/**
 * Finds compact, textured changes relative to a registered reference. Both images must depict
 * the same board rectangle, with the reference already geometrically aligned to the board.
 * A median Lab offset compensates for a global color shift, assuming most pixels match.
 * Size and eroded-interior texture filters reject seams and uniform gaps. Inputs are unchanged;
 * returned contours are in board pixels and belong to the caller.
 *
 * <p>This is conservative: untextured pieces, adjacent pieces, board-edge pieces, empty slots
 * with texture, and reference registration or spatial illumination errors can defeat the
 * heuristic. It is not a segmentation of the exact piece boundary.
 */
public final class BoardReferenceLoosePieceDetector {
    private static final int MAX_DIMENSION = 1600;
    private static final int MIN_PIECE_DIMENSION = 12;
    private static final int COLOR_DISTANCE = 28;
    private static final double MIN_TEXTURE_DEVIATION = 9;

    private BoardReferenceLoosePieceDetector() {
    }

    public static List<MatOfPoint> detect(Mat board, Mat reference, PieceSizeEstimate size) {
        validate(board, reference, size);
        double scale = Math.min(1.0, (double) MAX_DIMENSION / Math.max(board.cols(), board.rows()));
        int width = Math.max(1, (int) Math.round(board.cols() * scale));
        int height = Math.max(1, (int) Math.round(board.rows() * scale));
        double pieceWidth = (double) size.width() * width / board.cols();
        double pieceHeight = (double) size.height() * height / board.rows();
        if (Math.min(pieceWidth, pieceHeight) < MIN_PIECE_DIMENSION) {
            throw new IllegalArgumentException("Piece size is too small at the bounded working resolution.");
        }

        Mat boardWork = new Mat();
        Mat referenceWork = new Mat();
        Mat boardLab = new Mat();
        Mat referenceLab = new Mat();
        Mat gray = new Mat();
        Mat mask = new Mat();
        Mat hierarchy = new Mat();
        Mat openKernel = new Mat();
        Mat closeKernel = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        List<MatOfPoint> result = new ArrayList<>();
        boolean success = false;
        try {
            Imgproc.resize(board, boardWork, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
            Imgproc.resize(reference, referenceWork, new Size(width, height), 0, 0, Imgproc.INTER_AREA);
            Imgproc.cvtColor(boardWork, gray, Imgproc.COLOR_BGR2GRAY);
            Imgproc.GaussianBlur(boardWork, boardWork, new Size(5, 5), 0);
            Imgproc.GaussianBlur(referenceWork, referenceWork, new Size(5, 5), 0);
            Imgproc.cvtColor(boardWork, boardLab, Imgproc.COLOR_BGR2Lab);
            Imgproc.cvtColor(referenceWork, referenceLab, Imgproc.COLOR_BGR2Lab);
            makeDifferenceMask(boardLab, referenceLab, mask);

            int openSize = Math.min(11, Math.max(3, ((int) Math.round(Math.min(pieceWidth, pieceHeight) / 8)) | 1));
            openKernel = replaceKernel(openKernel, openSize);
            int closeSize = Math.min(15, Math.max(3, ((int) Math.round(Math.min(pieceWidth, pieceHeight) / 10)) | 1));
            closeKernel = replaceKernel(closeKernel, closeSize);
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_OPEN, openKernel);
            Imgproc.morphologyEx(mask, mask, Imgproc.MORPH_CLOSE, closeKernel);
            Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            for (MatOfPoint contour : contours) {
                Rect bounds = Imgproc.boundingRect(contour);
                double area = Imgproc.contourArea(contour);
                if (bounds.x == 0 || bounds.y == 0 || bounds.x + bounds.width >= width
                        || bounds.y + bounds.height >= height
                        || bounds.width < pieceWidth * 0.55 || bounds.width > pieceWidth * 1.6
                        || bounds.height < pieceHeight * 0.55 || bounds.height > pieceHeight * 1.6
                        || area < pieceWidth * pieceHeight * 0.2
                        || area > pieceWidth * pieceHeight * 1.8
                        || area < bounds.area() * 0.3 || !textured(gray, contour, bounds)) {
                    continue;
                }
                Point[] points = contour.toArray();
                for (Point point : points) {
                    point.x = Math.min(board.cols() - 1, point.x * board.cols() / width);
                    point.y = Math.min(board.rows() - 1, point.y * board.rows() / height);
                }
                result.add(new MatOfPoint(points));
            }
            success = true;
            return result;
        } finally {
            boardWork.release();
            referenceWork.release();
            boardLab.release();
            referenceLab.release();
            gray.release();
            mask.release();
            hierarchy.release();
            openKernel.release();
            closeKernel.release();
            contours.forEach(MatOfPoint::release);
            if (!success) {
                result.forEach(MatOfPoint::release);
            }
        }
    }

    private static Mat replaceKernel(Mat previous, int size) {
        previous.release();
        return Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(size, size));
    }

    private static void validate(Mat board, Mat reference, PieceSizeEstimate size) {
        if (board == null || reference == null || board.empty() || reference.empty()
                || board.type() != CvType.CV_8UC3 || reference.type() != CvType.CV_8UC3
                || board.rows() != reference.rows() || board.cols() != reference.cols()) {
            throw new IllegalArgumentException("Board and registered reference must be equal-sized 8-bit BGR images.");
        }
        if (size == null || size.width() <= 0 || size.height() <= 0
                || size.width() > board.cols() || size.height() > board.rows()) {
            throw new IllegalArgumentException("A valid board-space piece size is required.");
        }
    }

    private static void makeDifferenceMask(Mat board, Mat reference, Mat mask) {
        int pixels = board.rows() * board.cols();
        byte[] boardBytes = new byte[pixels * 3];
        byte[] referenceBytes = new byte[pixels * 3];
        byte[] differences = new byte[pixels];
        board.get(0, 0, boardBytes);
        reference.get(0, 0, referenceBytes);
        int[][] histogram = new int[3][511];
        for (int i = 0; i < boardBytes.length; i++) {
            int delta = (boardBytes[i] & 255) - (referenceBytes[i] & 255);
            histogram[i % 3][delta + 255]++;
        }
        int[] median = new int[3];
        for (int channel = 0; channel < 3; channel++) {
            int count = 0;
            for (int bin = 0; bin < histogram[channel].length; bin++) {
                count += histogram[channel][bin];
                if (count > pixels / 2) {
                    median[channel] = bin - 255;
                    break;
                }
            }
        }
        for (int pixel = 0; pixel < pixels; pixel++) {
            int distance = 0;
            for (int channel = 0; channel < 3; channel++) {
                int i = pixel * 3 + channel;
                int delta = (boardBytes[i] & 255) - (referenceBytes[i] & 255) - median[channel];
                distance += delta * delta;
            }
            differences[pixel] = (byte) (distance >= COLOR_DISTANCE * COLOR_DISTANCE ? 255 : 0);
        }
        mask.create(board.rows(), board.cols(), CvType.CV_8UC1);
        mask.put(0, 0, differences);
    }

    private static boolean textured(Mat gray, MatOfPoint contour, Rect bounds) {
        Mat region = gray.submat(bounds);
        Mat localMask = Mat.zeros(bounds.height, bounds.width, CvType.CV_8UC1);
        Mat hierarchy = new Mat();
        int erosionSize = Math.min(15, Math.max(3, (Math.min(bounds.width, bounds.height) / 5) | 1));
        Mat erosionKernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, new Size(erosionSize, erosionSize));
        MatOfDouble mean = new MatOfDouble();
        MatOfDouble deviation = new MatOfDouble();
        try {
            Imgproc.drawContours(localMask, List.of(contour), 0, new Scalar(255),
                    Imgproc.FILLED, Imgproc.LINE_8, hierarchy, 0, new Point(-bounds.x, -bounds.y));
            Imgproc.rectangle(localMask, new Point(0, 0), new Point(bounds.width - 1, bounds.height - 1),
                    new Scalar(0), 1);
            Imgproc.erode(localMask, localMask, erosionKernel);
            Core.meanStdDev(region, mean, deviation, localMask);
            return deviation.toArray()[0] >= MIN_TEXTURE_DEVIATION;
        } finally {
            region.release();
            localMask.release();
            hierarchy.release();
            erosionKernel.release();
            mean.release();
            deviation.release();
        }
    }
}
