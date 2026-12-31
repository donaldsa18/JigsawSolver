package com.jigsaw.solver.image.internal.experiment;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.imgproc.Imgproc;

final class ExperimentColorConversions {
    private ExperimentColorConversions() {
    }

    static float[] toLab(byte[] bgrBytes, int rows, int columns) {
        Mat bgr = new Mat(rows, columns, CvType.CV_8UC3);
        Mat bgrFloat = new Mat();
        Mat lab = new Mat();
        try {
            bgr.put(0, 0, bgrBytes);
            bgr.convertTo(bgrFloat, CvType.CV_32FC3, 1.0 / 255.0);
            Imgproc.cvtColor(bgrFloat, lab, Imgproc.COLOR_BGR2Lab);
            float[] result = new float[rows * columns * 3];
            lab.get(0, 0, result);
            return result;
        } finally {
            lab.release();
            bgrFloat.release();
            bgr.release();
        }
    }

    static byte[] fromLab(float[] labValues, int rows, int columns) {
        Mat lab = new Mat(rows, columns, CvType.CV_32FC3);
        Mat bgrFloat = new Mat();
        Mat bgr = new Mat();
        try {
            lab.put(0, 0, labValues);
            Imgproc.cvtColor(lab, bgrFloat, Imgproc.COLOR_Lab2BGR);
            bgrFloat.convertTo(bgr, CvType.CV_8UC3, 255);
            byte[] result = new byte[rows * columns * 3];
            bgr.get(0, 0, result);
            return result;
        } finally {
            bgr.release();
            bgrFloat.release();
            lab.release();
        }
    }
}
