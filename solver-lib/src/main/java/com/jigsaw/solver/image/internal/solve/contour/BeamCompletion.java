package com.jigsaw.solver.image.internal.solve.contour;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Consumer;

/**
 * Recovers from dead ends of the irreversible greedy assemblers. A bounded beam search fills cells in one
 * shared order, so partial assemblies compare the same contacts by total contour distance.
 */
final class BeamCompletion {
    private static final int MAX_PIECES = 64;
    private static final int WIDTH = 256;

    private record State(AssemblySearch search, double cost) {
    }

    private record Child(State parent, int parentIndex, AssemblySearch.Move move, double cost) {
    }

    private BeamCompletion() {
    }

    /** Returns a complete assembly grown from {@code initial}, or {@code greedy} if none is found. */
    static AssemblySearch completeIfPartial(AssemblySearch initial, AssemblySearch greedy,
                                            Consumer<String> progress) {
        if (greedy.remaining() == 0 || greedy.pieces().size() > MAX_PIECES) {
            return greedy;
        }
        progress.accept("Greedy assembly stalled; searching alternative placements.");
        List<State> beam = List.of(new State(initial, 0));
        for (int depth = initial.remaining(); depth > 0; depth--) {
            List<Child> children = expand(beam);
            if (children.isEmpty()) {
                return greedy;
            }
            children.sort(Comparator.comparingDouble(Child::cost)
                    .thenComparingInt(Child::parentIndex)
                    .thenComparingInt(child -> child.move().piece())
                    .thenComparingInt(child -> child.move().rotation()));
            beam = children.stream().limit(WIDTH).map(child -> {
                AssemblySearch search = child.parent().search().copy();
                search.place(child.move());
                return new State(search, child.cost());
            }).toList();
        }
        return beam.get(0).search();
    }

    private static List<Child> expand(List<State> beam) {
        // Every state occupies the same cells, so they share the next cell.
        AssemblySearch first = beam.get(0).search();
        int cell = first.mostConstrainedCell();
        if (cell < 0) {
            return List.of();
        }
        int row = cell / first.columns();
        int column = cell % first.columns();
        boolean empty = first.remaining() == first.pieces().size();
        List<Child> children = new ArrayList<>();
        for (int index = 0; index < beam.size(); index++) {
            State state = beam.get(index);
            for (AssemblySearch.Move move : state.search().movesAt(row, column)) {
                if (empty || move.neighbors() > 0) {
                    double added = move.neighbors() == 0 ? 0 : move.cost() * move.neighbors();
                    children.add(new Child(state, index, move, state.cost() + added));
                }
            }
        }
        return children;
    }
}
