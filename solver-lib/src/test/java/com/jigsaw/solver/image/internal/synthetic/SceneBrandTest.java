package com.jigsaw.solver.image.internal.synthetic;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;

import com.jigsaw.solver.image.SyntheticPuzzle.Manufacturer;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneBrandTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void everyManufacturerPrintsADistinctLidAroundAnUntouchedPicture() {
        assertDistinctPackaging(false);
    }

    @Test
    void everyManufacturerPrintsADistinctPosterAroundAnUntouchedPicture() {
        assertDistinctPackaging(true);
    }

    @Test
    void pieceCountStaysInsideTheFrame() {
        Mat artwork = new Mat(600, 600, CvType.CV_8UC3, new Scalar(10, 140, 220));
        try {
            for (Manufacturer manufacturer : List.of(Manufacturer.EUROGRAPHICS, Manufacturer.GALISON)) {
                SceneBrand brand = SceneBrand.of(manufacturer);
                var box = brand.box(1000);
                int height = (int) (900 * box.width() / box.length());
                Mat face = new Mat(height, 900, CvType.CV_8UC3);
                Rect image = brand.imageBounds(new Rect(0, 0, 900, height), 600, 600, 20, false);
                SceneBoxPrint.lid(face, artwork, image, 1000, brand);
                // A clear strip of paper separates the count from the bottom frame line.
                int frameLine = (int) Math.round(height * 0.98);
                Mat line = face.submat(new Rect(300, frameLine - 2 - height / 100, 300, height / 100));
                Mat expected = new Mat(line.size(), line.type(), brand.base());
                try {
                    assertEquals(0, Core.norm(line, expected, Core.NORM_INF), manufacturer.name());
                } finally {
                    face.release();
                    line.release();
                    expected.release();
                }
            }
        } finally {
            artwork.release();
        }
    }

    private static void assertDistinctPackaging(boolean poster) {
        Mat artwork = new Mat(60, 90, CvType.CV_8UC3, new Scalar(10, 140, 220));
        Size lid = new Size(300, 200);
        List<Mat> faces = new ArrayList<>();
        try {
            for (Manufacturer manufacturer : Manufacturer.values()) {
                if (manufacturer == Manufacturer.RANDOM) {
                    continue;
                }
                SceneBrand brand = SceneBrand.of(manufacturer);
                Rect image = brand.imageBounds(new Rect(0, 0, (int) lid.width, (int) lid.height), 900, 600,
                        4, poster);
                Mat face = new Mat(lid, CvType.CV_8UC3, Scalar.all(poster ? 230 : 0));
                if (poster) {
                    SceneBoxPrint.poster(face, artwork, image, 300, brand);
                } else {
                    SceneBoxPrint.lid(face, artwork, image, 300, brand);
                }
                Mat print = face.submat(image);
                Mat expected = new Mat(print.size(), print.type(), new Scalar(10, 140, 220));
                try {
                    assertEquals(0, Core.norm(print, expected, Core.NORM_INF), manufacturer.name());
                    assertTrue(image.width >= lid.width * 0.4, manufacturer.name());
                } finally {
                    print.release();
                    expected.release();
                }
                for (Mat other : faces) {
                    assertTrue(!other.size().equals(face.size()) || Core.norm(other, face, Core.NORM_INF) > 0,
                            manufacturer.name());
                }
                faces.add(face);
            }
        } finally {
            artwork.release();
            faces.forEach(Mat::release);
        }
    }
}
