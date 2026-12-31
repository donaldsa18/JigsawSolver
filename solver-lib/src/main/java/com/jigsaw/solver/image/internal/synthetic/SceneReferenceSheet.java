package com.jigsaw.solver.image.internal.synthetic;

import java.util.Random;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/** Renders one matte, loose reference print on the tabletop plane. */
final class SceneReferenceSheet {
    private SceneReferenceSheet() {
    }

    static void draw(Mat photo, Mat artwork, Rect image, Rect sheet, Size planeSize,
            Mat plane, SyntheticScene.PointLight light, long seed) {
        if (sheet.x < 0 || sheet.y < 0 || sheet.width <= 0 || sheet.height <= 0
                || sheet.x + sheet.width > planeSize.width || sheet.y + sheet.height > planeSize.height
                || image.x < sheet.x || image.y < sheet.y
                || image.x + image.width > sheet.x + sheet.width
                || image.y + image.height > sheet.y + sheet.height) {
            throw new IllegalArgumentException("Reference sheet and printed image must fit the tabletop plane.");
        }
        Mat face = new Mat(planeSize, CvType.CV_8UC3, Scalar.all(0));
        Mat mask = Mat.zeros(planeSize, CvType.CV_8UC1);
        Mat warped = new Mat();
        Mat warpedMask = new Mat();
        try {
            Mat paper = face.submat(sheet);
            try {
                texture(paper, seed);
                Rect print = new Rect(image.x - sheet.x, image.y - sheet.y, image.width, image.height);
                Imgproc.rectangle(paper, new Point(print.x - 1, print.y - 1),
                        new Point(print.x + print.width, print.y + print.height),
                        new Scalar(105, 110, 112), 1, Imgproc.LINE_AA);
                Mat printed = paper.submat(print);
                Mat resized = new Mat();
                try {
                    Imgproc.resize(artwork, resized, print.size(), 0, 0, Imgproc.INTER_AREA);
                    resized.copyTo(printed);
                } finally {
                    printed.release();
                    resized.release();
                }
                SyntheticScene.applyIllumination(paper, light, 0, sheet.x, sheet.y);
            } finally {
                paper.release();
            }
            Imgproc.rectangle(mask, sheet, new Scalar(255), Imgproc.FILLED);
            Imgproc.warpPerspective(face, warped, plane, photo.size(), Imgproc.INTER_LINEAR);
            Imgproc.warpPerspective(mask, warpedMask, plane, photo.size(), Imgproc.INTER_NEAREST);
            warped.copyTo(photo, warpedMask);
        } finally {
            face.release();
            mask.release();
            warped.release();
            warpedMask.release();
        }
    }

    @SuppressFBWarnings(value = "DMI_RANDOM_USED_ONLY_ONCE", justification = "The seed-local random stream supplies independent paper-grain samples.")
    private static void texture(Mat paper, long seed) {
        Random random = new Random(seed ^ 0x5245464552454e43L);
        byte[] row = new byte[paper.cols() * 3];
        for (int y = 0; y < paper.rows(); y++) {
            for (int x = 0; x < paper.cols(); x++) {
                int offset = x * 3;
                int grain = random.nextInt(5) - 2;
                row[offset] = (byte) (226 + grain);
                row[offset + 1] = (byte) (231 + grain);
                row[offset + 2] = (byte) (235 + grain);
            }
            paper.put(y, 0, row);
        }
    }
}
