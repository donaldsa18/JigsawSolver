package com.jigsaw.solver.image.internal.synthetic;

import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** A boxed reference print and generic identification, independent of image geometry. */
final class SceneBoxPrint {
    private SceneBoxPrint() {
    }

    @SuppressFBWarnings(value = "RV_RETURN_VALUE_IGNORED_INFERRED", justification = "OpenCV Mat.setTo mutates the lid in place; no returned matrix is needed.")
    static void lid(Mat lid, Mat artwork, Rect image, int pieces) {
        lid.setTo(new Scalar(48, 57, 57));
        int border = Math.max(3, (int) Math.ceil(lid.cols() * 0.002));
        Imgproc.rectangle(lid, new Point(image.x - border, image.y - border),
                new Point(image.x + image.width + border - 1, image.y + image.height + border - 1),
                new Scalar(25, 30, 30), Imgproc.FILLED);
        Mat resized = new Mat();
        Mat area = lid.submat(image);
        try {
            Imgproc.resize(artwork, resized, image.size(), 0, 0, Imgproc.INTER_AREA);
            resized.copyTo(area);
        } finally {
            resized.release();
            area.release();
        }
        if (image.y >= 12) {
            Imgproc.rectangle(lid, new Point(0, 0), new Point(lid.cols(), image.y - 1),
                    new Scalar(48, 57, 57), Imgproc.FILLED);
            text(lid, "JIGSAW PUZZLE   " + pieces + " PIECES", lid.cols(), image.y);
        }
    }

    static void side(Mat photo, Point[] corners, int width, int height, int pieces, double shade) {
        int w = Math.max(40, width);
        int h = Math.max(16, height);
        Mat face = new Mat(h, w, photo.type(), new Scalar(48 * shade, 57 * shade, 57 * shade));
        Mat mask = new Mat(h, w, org.opencv.core.CvType.CV_8UC1, Scalar.all(255));
        Mat warped = new Mat();
        Mat warpedMask = new Mat();
        MatOfPoint2f source = new MatOfPoint2f(new Point(0, 0), new Point(w - 1, 0),
                new Point(w - 1, h - 1), new Point(0, h - 1));
        Point[] ordered = corners[0].x <= corners[1].x
                ? corners
                : new Point[]{corners[1], corners[0], corners[3], corners[2]};
        MatOfPoint2f destination = new MatOfPoint2f(ordered);
        Mat transform = Imgproc.getPerspectiveTransform(source, destination);
        try {
            text(face, "JIGSAW PUZZLE   " + pieces + " PIECES", w, h);
            Imgproc.warpPerspective(face, warped, transform, photo.size(), Imgproc.INTER_LINEAR);
            Imgproc.warpPerspective(mask, warpedMask, transform, photo.size(), Imgproc.INTER_NEAREST);
            warped.copyTo(photo, warpedMask);
        } finally {
            face.release();
            mask.release();
            warped.release();
            warpedMask.release();
            source.release();
            destination.release();
            transform.release();
        }
    }

    private static void text(Mat image, String value, int width, int height) {
        double scale = Math.min(height * 0.42 / 22,
                width * 0.9 / Imgproc.getTextSize(value, Imgproc.FONT_HERSHEY_SIMPLEX, 1, 1, null).width);
        Imgproc.putText(image, value, new Point(width * 0.05, height * 0.7),
                Imgproc.FONT_HERSHEY_SIMPLEX, scale, new Scalar(225, 228, 225), 1, Imgproc.LINE_AA);
    }
}
