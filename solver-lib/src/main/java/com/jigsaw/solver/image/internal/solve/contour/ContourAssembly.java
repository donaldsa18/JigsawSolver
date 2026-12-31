package com.jigsaw.solver.image.internal.solve.contour;

import com.jigsaw.solver.core.AssemblySummary;

import java.util.List;

/** Shared contour inputs and outputs, independent of the assembly strategy. */
@SuppressWarnings("PMD.MissingStaticMethodInNonInstantiatableClass") // Namespace for related immutable values.
public final class ContourAssembly {
    private ContourAssembly() {
    }

    public record Anchor(int row, int column) {
    }

    public record Piece(String id, List<ContourEdge> edges, Anchor anchor, boolean[] knownEdges) {
        public Piece {
            if (id == null || id.isBlank() || edges == null || edges.size() != 4
                    || edges.stream().anyMatch(java.util.Objects::isNull)
                    || knownEdges == null || knownEdges.length != 4) {
                throw new IllegalArgumentException("A contour piece needs an id and four edges.");
            }
            edges = List.copyOf(edges);
            knownEdges = knownEdges.clone();
        }

        @Override
        public boolean[] knownEdges() {
            return knownEdges.clone();
        }

        public Piece(String id, List<ContourEdge> edges) {
            this(id, edges, null, new boolean[] {true, true, true, true});
        }
    }

    public record Placement(String pieceId, int row, int column, int rotation, double distance) {
    }

    public record Result(List<Placement> placements, AssemblySummary summary) {
        public Result {
            placements = List.copyOf(placements);
        }
    }
}
