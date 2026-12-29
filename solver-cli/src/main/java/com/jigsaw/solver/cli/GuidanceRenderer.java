package com.jigsaw.solver.cli;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PieceMatch;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.util.List;

final class GuidanceRenderer {
    private static final int MAX_PREVIEW_MATCHES = 40;
    private static final int MAX_PREVIEW_HEIGHT = 900;

    Mat render(Mat photo, Mat reference, List<PieceCandidate> pieces, List<PieceMatch> matches) {
        return render(photo, reference, pieces, matches, "No reliable image matches found");
    }

    Mat render(
            Mat photo,
            Mat reference,
            List<PieceCandidate> pieces,
            List<PieceMatch> matches,
            String emptyMatchMessage) {
        int previewHeight = Math.min(MAX_PREVIEW_HEIGHT, Math.max(photo.rows(), reference.rows()));
        double photoScale = (double) previewHeight / photo.rows();
        double referenceScale = (double) previewHeight / reference.rows();
        Mat photoPreview = new Mat();
        Mat referencePreview = new Mat();
        Mat combined = new Mat();
        try {
            Imgproc.resize(photo, photoPreview,
                    new Size(photo.cols() * photoScale, previewHeight));
            Imgproc.resize(reference, referencePreview,
                    new Size(reference.cols() * referenceScale, previewHeight));
            Core.hconcat(List.of(photoPreview, referencePreview), combined);

            for (PieceCandidate candidate : pieces) {
                NormalizedBounds bounds = candidate.piece().bounds();
                Point topLeft = new Point(bounds.x() * photoPreview.cols(), bounds.y() * photoPreview.rows());
                Point bottomRight = new Point(
                        (bounds.x() + bounds.width()) * photoPreview.cols(),
                        (bounds.y() + bounds.height()) * photoPreview.rows());
                Imgproc.rectangle(combined, topLeft, bottomRight, new Scalar(150, 150, 150), 1);
            }

            for (int index = 0; index < Math.min(MAX_PREVIEW_MATCHES, matches.size()); index++) {
                PieceMatch match = matches.get(index);
                NormalizedBounds bounds = match.piece().bounds();
                Point pieceCenter = new Point(
                        (bounds.x() + bounds.width() / 2) * photoPreview.cols(),
                        (bounds.y() + bounds.height() / 2) * photoPreview.rows());
                Point target = new Point(
                        photoPreview.cols() + match.targetX() * referencePreview.cols(),
                        match.targetY() * referencePreview.rows());
                Scalar color = confidenceColor(match.confidence());
                Imgproc.line(combined, pieceCenter, target, color, 2);
                Imgproc.circle(combined, pieceCenter, 14, color, 3);
                Imgproc.circle(combined, target, 14, color, 3);
                Imgproc.putText(combined, String.format("%d %.0f%%", index + 1, match.confidence() * 100),
                        new Point(pieceCenter.x + 10, pieceCenter.y - 8),
                        Imgproc.FONT_HERSHEY_SIMPLEX, 0.65, color, 2);
            }
            if (matches.isEmpty()) {
                Imgproc.putText(combined, emptyMatchMessage,
                        new Point(20, 40), Imgproc.FONT_HERSHEY_SIMPLEX, 0.8, new Scalar(0, 0, 255), 2);
            }
            return combined;
        } finally {
            photoPreview.release();
            referencePreview.release();
        }
    }

    private static Scalar confidenceColor(double confidence) {
        if (confidence >= 0.8) {
            return new Scalar(0, 220, 0);
        }
        if (confidence >= 0.55) {
            return new Scalar(0, 165, 255);
        }
        return new Scalar(0, 0, 255);
    }
}
