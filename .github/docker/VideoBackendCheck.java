package com.jigsaw.ci;

import java.nio.file.Files;
import java.nio.file.Path;

import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.videoio.VideoCapture;
import org.opencv.videoio.VideoWriter;

import nu.pattern.OpenCV;

public final class VideoBackendCheck {
    private VideoBackendCheck() {
    }

    public static void main(String[] args) throws Exception {
        OpenCV.loadLocally();
        Path video = Files.createTempFile("opencv-backend-", ".mp4");
        VideoWriter writer = new VideoWriter();
        VideoCapture capture = new VideoCapture();
        Mat frame = new Mat(48, 64, CvType.CV_8UC3, new Scalar(20, 100, 200));
        Mat decoded = new Mat();
        try {
            if (!writer.open(video.toString(), VideoWriter.fourcc('m', 'p', '4', 'v'),
                    15, new Size(64, 48))) {
                throw new IllegalStateException("The container OpenCV cannot encode mp4v.");
            }
            for (int index = 0; index < 3; index++) {
                writer.write(frame);
            }
            writer.release();
            if (!capture.open(video.toString())) {
                throw new IllegalStateException("The container OpenCV cannot decode MP4.");
            }
            int frames = 0;
            while (capture.read(decoded)) {
                if (decoded.cols() != 64 || decoded.rows() != 48) {
                    throw new IllegalStateException("MP4 round trip changed the frame dimensions.");
                }
                frames++;
            }
            if (frames != 3) {
                throw new IllegalStateException("Expected 3 decoded frames, got " + frames);
            }
            System.out.println("OpenCV mp4v encode/decode check passed.");
        } finally {
            writer.release();
            capture.release();
            frame.release();
            decoded.release();
            Files.deleteIfExists(video);
        }
    }
}
