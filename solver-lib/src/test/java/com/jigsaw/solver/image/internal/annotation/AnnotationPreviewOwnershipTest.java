package com.jigsaw.solver.image.internal.annotation;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvException;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.internal.opencv.OpenCvImages;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnnotationPreviewOwnershipTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void polygonMaskBorrowsContoursWhenAllocationFails() throws Exception {
        CountingContour included = new CountingContour();
        CountingContour excluded = new CountingContour();
        try {
            assertThrows(InvocationTargetException.class, () -> polygonMask(-1, 4, included, excluded));
            assertEquals(0, included.releases);
            assertEquals(0, excluded.releases);
        } finally {
            if (included.releases == 0) {
                included.release();
            }
            if (excluded.releases == 0) {
                excluded.release();
            }
        }
    }

    @Test
    void polygonMaskBorrowsContoursWhenFillFails() throws Exception {
        CountingContour included = new CountingContour();
        CountingContour excluded = new CountingContour();
        included.create(3, 1, CvType.CV_32FC1);
        try {
            assertThrows(InvocationTargetException.class, () -> polygonMask(4, 4, included, excluded));
            assertEquals(0, included.releases);
            assertEquals(0, excluded.releases);
        } finally {
            if (included.releases == 0) {
                included.release();
            }
            if (excluded.releases == 0) {
                excluded.release();
            }
        }
    }

    @Test
    void polygonMaskPreservesIncludedAndExcludedAreas() throws Exception {
        MatOfPoint included = new MatOfPoint(new Point(0, 0), new Point(3, 0), new Point(3, 3), new Point(0, 3));
        MatOfPoint excluded = new MatOfPoint(new Point(1, 1), new Point(2, 1), new Point(2, 2), new Point(1, 2));
        try {
            Mat mask = polygonMask(4, 4, included, excluded);
            try {
                assertEquals(255, mask.get(0, 0)[0]);
                assertEquals(0, mask.get(1, 1)[0]);
                assertFalse(included.empty());
                assertFalse(excluded.empty());
            } finally {
                mask.release();
            }
        } finally {
            included.release();
            excluded.release();
        }
    }

    @Test
    void transparentImagePreservesPixelsAndBorrowsInputs() throws Exception {
        Mat image = new Mat(2, 2, CvType.CV_8UC3, new Scalar(10, 20, 30));
        Mat alpha = new Mat(2, 2, CvType.CV_8UC1, new Scalar(42));
        try {
            Mat result = transparentImage(image, alpha);
            try {
                assertArrayEquals(new double[]{10, 20, 30, 42}, result.get(0, 0));
                assertFalse(image.empty());
                assertFalse(alpha.empty());
            } finally {
                result.release();
            }
        } finally {
            image.release();
            alpha.release();
        }
    }

    @Test
    void transparentImageFailuresDoNotReleaseBorrowedInputs() throws Exception {
        Mat image = new Mat(2, 2, CvType.CV_8UC3, new Scalar(10, 20, 30));
        Mat wrongSize = new Mat(1, 1, CvType.CV_8UC1, new Scalar(42));
        Mat throwingAlpha = new Mat(2, 2, CvType.CV_8UC1, new Scalar(42)) {
            @Override
            public Mat clone() {
                throw new IllegalStateException("clone failure");
            }
        };
        try {
            var failure = assertThrows(InvocationTargetException.class, () -> transparentImage(image, throwingAlpha));
            assertEquals("clone failure", failure.getCause().getMessage());
            assertThrows(InvocationTargetException.class, () -> transparentImage(image, wrongSize));
            assertFalse(image.empty());
            assertFalse(wrongSize.empty());
            assertFalse(throwingAlpha.empty());
        } finally {
            image.release();
            wrongSize.release();
            throwingAlpha.release();
        }
    }

    @Test
    void previewFactoryBorrowsSourceOnSuccessAndResizeFailure() {
        Mat image = new Mat(2, 2, CvType.CV_8UC3, new Scalar(10, 20, 30));
        Mat empty = new Mat();
        try {
            Mat preview = OpenCvImages.createPreview(image);
            try {
                assertArrayEquals(image.get(0, 0), preview.get(0, 0));
                assertFalse(image.empty());
            } finally {
                preview.release();
            }
            assertThrows(CvException.class, () -> OpenCvImages.createPreview(empty));
            assertTrue(empty.empty());
        } finally {
            image.release();
            empty.release();
        }
    }

    private static Mat polygonMask(int rows, int columns, MatOfPoint included, MatOfPoint excluded) throws Exception {
        Method method = DatasetAnnotationImageStages.class.getDeclaredMethod(
                "polygonMask", int.class, int.class, MatOfPoint.class, MatOfPoint.class);
        method.setAccessible(true);
        return (Mat) method.invoke(null, rows, columns, included, excluded);
    }

    private static Mat transparentImage(Mat image, Mat alpha) throws Exception {
        Method method = DatasetAnnotationImageStages.class.getDeclaredMethod("transparentImage", Mat.class, Mat.class);
        method.setAccessible(true);
        return (Mat) method.invoke(null, image, alpha);
    }

    private static final class CountingContour extends MatOfPoint {
        private int releases;

        CountingContour() {
            super(new Point(0, 0), new Point(2, 0), new Point(2, 2));
            assertTrue(!empty());
        }

        @Override
        public void release() {
            releases++;
            super.release();
        }
    }
}
