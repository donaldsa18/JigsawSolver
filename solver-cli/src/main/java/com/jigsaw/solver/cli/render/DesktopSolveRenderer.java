package com.jigsaw.solver.cli.render;

import com.jigsaw.solver.image.OpenCvRuntime;
import com.jigsaw.solver.image.PieceGeometry;
import com.jigsaw.solver.image.SolveRenderer;
import org.opencv.core.Core;
import org.opencv.core.Mat;
import org.opencv.imgcodecs.Imgcodecs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;

public final class DesktopSolveRenderer implements SolveRenderer {
    private static boolean loaded;

    @Override
    public void render(Request request) throws IOException {
        Mat workspace = readColor(request.result().workspaceImage());
        Map<String, Mat> canonicalPieces = new HashMap<>();
        try {
            for (PieceGeometry piece : request.geometry().pieces()) {
                if (piece.canonicalImage().isEmpty()) {
                    continue;
                }
                Path path = piece.canonicalImage().orElseThrow();
                Mat image = Imgcodecs.imread(path.toAbsolutePath().toString(), Imgcodecs.IMREAD_UNCHANGED);
                if (image.empty() || image.channels() != 4) {
                    image.release();
                    throw new IOException("Could not read canonical four-channel piece image: " + path);
                }
                Mat previous = canonicalPieces.put(piece.pieceId(), image);
                if (previous != null) {
                    previous.release();
                }
            }
            if (!request.result().suggestions().isEmpty()
                    && request.geometry().board().flatMap(BoardGeometry::pieceSize).isEmpty()) {
                request.progress().accept("Board piece size is unavailable; animation preserves the displayed "
                        + "workspace piece size instead.");
            }
            SolveAnimation.write(request, workspace, canonicalPieces);
        } finally {
            canonicalPieces.values().forEach(Mat::release);
            workspace.release();
        }
    }

    private static synchronized void loadRuntime() {
        if (!loaded) {
            try {
                Core.getBuildInformation();
            } catch (UnsatisfiedLinkError error) {
                ServiceLoader.load(OpenCvRuntime.class).findFirst()
                        .orElseThrow(() -> new IllegalStateException(
                                "OpenCV is not loaded. Initialize the platform runtime or provide an OpenCvRuntime.",
                                error)).load();
                Core.getBuildInformation();
            }
            loaded = true;
        }
    }

    private static Mat readColor(Path path) throws IOException {
        loadRuntime();
        if (!Files.isRegularFile(path)) {
            throw new IOException("Image file does not exist: " + path);
        }
        Mat image = Imgcodecs.imread(path.toAbsolutePath().toString(), Imgcodecs.IMREAD_COLOR);
        if (image.empty()) {
            image.release();
            throw new IOException("OpenCV could not read the image: " + path);
        }
        return image;
    }
}
