package com.jigsaw.solver.image.internal.solve.genetic;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.Consumer;

import com.jigsaw.solver.image.internal.solve.contour.ContourAssembly;
import com.jigsaw.solver.image.internal.solve.search.AssemblySearch;

/**
 * A bounded, reproducible genetic search over legal contour-piece assemblies.
 * Recombination favours local-side adjacencies shared by both parents, so segments
 * can survive even when their absolute position or orientation changes.
 */
public final class GeneticAssembly {
    private static final int[] DR = {0, 1, 0, -1};
    private static final int[] DC = {-1, 0, 1, 0};
    private static final long SEED = 0x4a69677361774cL;
    private static final Comparator<Candidate> FITNESS = Comparator
            .comparingInt((Candidate candidate) -> candidate.search().remaining())
            .thenComparingDouble(Candidate::cost);

    private GeneticAssembly() {
    }

    public static ContourAssembly.Result solve(List<ContourAssembly.Piece> pieces, int rows, int columns,
            Consumer<String> progress) throws IOException {
        AssemblySearch initial = new AssemblySearch(pieces, rows, columns);
        Random random = new Random(SEED);
        int size = pieces.size() <= 16 ? 12 : pieces.size() <= 64 ? 8 : pieces.size() <= 256 ? 4 : 2;
        int generations = pieces.size() <= 16 ? 8 : pieces.size() <= 64 ? 4 : 1;
        progress.accept("Genetic assembly: creating " + size + " initial candidates.");
        List<Candidate> population = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            population.add(build(initial, null, null, random));
        }
        for (int generation = 0; generation < generations; generation++) {
            population.sort(FITNESS);
            List<Candidate> next = new ArrayList<>(size);
            next.add(population.get(0));
            while (next.size() < size) {
                Candidate first = tournament(population, random);
                Candidate second = tournament(population, random);
                next.add(build(initial, first, second, random));
            }
            population = next;
            progress.accept("Genetic assembly: generation " + (generation + 1) + "/" + generations + ".");
        }
        Candidate best = population.stream().min(FITNESS).orElseThrow();
        return best.search().result("Genetic", progress);
    }

    private static Candidate tournament(List<Candidate> population, Random random) {
        Candidate best = population.get(random.nextInt(population.size()));
        for (int i = 1; i < 3; i++) {
            Candidate challenger = population.get(random.nextInt(population.size()));
            if (FITNESS.compare(challenger, best) < 0) {
                best = challenger;
            }
        }
        return best;
    }

    private static Candidate build(AssemblySearch initial, Candidate first, Candidate second, Random random) {
        AssemblySearch search = initial.copy();
        int[] firstLinks = first == null ? null : links(first.search());
        int[] secondLinks = second == null ? null : links(second.search());
        while (search.remaining() > 0) {
            List<AssemblySearch.Move> moves = search.moves();
            if (moves.isEmpty()) {
                break;
            }
            AssemblySearch.Move selected;
            if (first == null || random.nextDouble() < 0.12) {
                selected = randomTournament(moves, random);
            } else {
                selected = recombine(search, moves, firstLinks, secondLinks, random);
            }
            search.place(selected);
        }
        return new Candidate(search, fitness(search));
    }

    private static AssemblySearch.Move randomTournament(List<AssemblySearch.Move> moves, Random random) {
        AssemblySearch.Move best = moves.get(random.nextInt(moves.size()));
        for (int i = 1; i < 8; i++) {
            AssemblySearch.Move candidate = moves.get(random.nextInt(moves.size()));
            if (Double.compare(candidate.cost(), best.cost()) < 0) {
                best = candidate;
            }
        }
        return best;
    }

    private static AssemblySearch.Move recombine(AssemblySearch search, List<AssemblySearch.Move> moves,
            int[] firstLinks, int[] secondLinks, Random random) {
        AssemblySearch.Move best = null;
        int bestShared = -1;
        int bestInherited = -1;
        int ties = 0;
        for (AssemblySearch.Move move : moves) {
            int shared = 0;
            int inherited = 0;
            for (int direction = 0; direction < 4; direction++) {
                int row = move.row() + DR[direction];
                int column = move.column() + DC[direction];
                if (row < 0 || row >= search.rows() || column < 0 || column >= search.columns()) {
                    continue;
                }
                int other = search.pieceAt(row, column);
                if (other < 0) {
                    continue;
                }
                int side = Math.floorMod(direction - move.rotation(), 4);
                int otherSide = Math.floorMod(direction + 2 - search.rotationAt(row, column), 4);
                int key = move.piece() * 4 + side;
                int value = other * 4 + otherSide;
                boolean inFirst = firstLinks[key] == value;
                boolean inSecond = secondLinks[key] == value;
                if (inFirst && inSecond) {
                    shared++;
                }
                if (inFirst || inSecond) {
                    inherited++;
                }
            }
            int comparison = Integer.compare(shared, bestShared);
            if (comparison == 0) {
                comparison = Integer.compare(inherited, bestInherited);
            }
            if (comparison == 0 && best != null) {
                comparison = Double.compare(best.cost(), move.cost());
            }
            if (comparison > 0) {
                best = move;
                bestShared = shared;
                bestInherited = inherited;
                ties = 1;
            } else if (comparison == 0 && random.nextInt(++ties) == 0) {
                best = move;
            }
        }
        return best;
    }

    private static int[] links(AssemblySearch search) {
        int[] links = new int[search.pieces().size() * 4];
        java.util.Arrays.fill(links, -1);
        for (int row = 0; row < search.rows(); row++) {
            for (int column = 0; column < search.columns(); column++) {
                int piece = search.pieceAt(row, column);
                if (piece < 0) {
                    continue;
                }
                for (int direction = 0; direction < 4; direction++) {
                    int nextRow = row + DR[direction];
                    int nextColumn = column + DC[direction];
                    if (nextRow < 0 || nextRow >= search.rows()
                            || nextColumn < 0 || nextColumn >= search.columns()) {
                        continue;
                    }
                    int other = search.pieceAt(nextRow, nextColumn);
                    if (other < 0) {
                        continue;
                    }
                    int side = Math.floorMod(direction - search.rotationAt(row, column), 4);
                    int otherSide = Math.floorMod(direction + 2 - search.rotationAt(nextRow, nextColumn), 4);
                    links[piece * 4 + side] = other * 4 + otherSide;
                }
            }
        }
        return links;
    }

    private static double fitness(AssemblySearch search) {
        double sum = 0;
        int count = 0;
        for (int row = 0; row < search.rows(); row++) {
            for (int column = 0; column < search.columns(); column++) {
                int piece = search.pieceAt(row, column);
                if (piece < 0) {
                    continue;
                }
                for (int direction : new int[]{1, 2}) {
                    int nextRow = row + DR[direction];
                    int nextColumn = column + DC[direction];
                    if (nextRow >= search.rows() || nextColumn >= search.columns()) {
                        continue;
                    }
                    int other = search.pieceAt(nextRow, nextColumn);
                    if (other < 0) {
                        continue;
                    }
                    int side = Math.floorMod(direction - search.rotationAt(row, column), 4);
                    int otherSide = Math.floorMod(direction + 2 - search.rotationAt(nextRow, nextColumn), 4);
                    if (!search.pieces().get(piece).knownEdges()[side]
                            || !search.pieces().get(other).knownEdges()[otherSide]) {
                        continue;
                    }
                    double cost = search.edgeCost(piece, side, other, otherSide);
                    if (Double.isFinite(cost)) {
                        sum += cost;
                        count++;
                    }
                }
            }
        }
        return count == 0 ? Double.POSITIVE_INFINITY : sum / count;
    }

    private record Candidate(AssemblySearch search, double cost) {
    }
}
