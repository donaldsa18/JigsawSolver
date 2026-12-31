package com.jigsaw.solver.client;

import java.io.IOException;

import com.jigsaw.solver.image.SolveRenderer;

public final class ExternalRendererProbe implements SolveRenderer {
    private Geometry geometry;

    @Override
    public void render(Request request) throws IOException {
        geometry = request.geometry();
        if (geometry.pieces().get(0).workspaceContour().isEmpty()
                || geometry.pieces().get(0).canonicalImage().isEmpty()
                || geometry.board().orElseThrow().slots().isEmpty()
                || geometry.board().orElseThrow().toWorkspace().isEmpty()) {
            throw new AssertionError("Renderer geometry is incomplete");
        }
        throw new IOException("Renderer contract inspected");
    }

    public Geometry geometry() {
        return geometry;
    }
}
