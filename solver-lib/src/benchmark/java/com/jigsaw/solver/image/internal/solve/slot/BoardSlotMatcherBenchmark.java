package com.jigsaw.solver.image.internal.solve.slot;

import com.jigsaw.solver.core.NormalizedBounds;
import com.jigsaw.solver.core.PuzzlePiece;
import com.jigsaw.solver.image.internal.benchmark.BenchmarkFixtures;
import com.jigsaw.solver.image.internal.board.BoardPieceTracer;
import com.jigsaw.solver.image.internal.detection.PieceCandidate;
import nu.pattern.OpenCV;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
public class BoardSlotMatcherBenchmark {
    private final List<BoardPieceTracer.BoundaryTrace> gaps = new ArrayList<>();
    private final List<PieceCandidate> pieces = new ArrayList<>();
    private Mat board;

    @Setup(Level.Trial)
    public void setUp() {
        OpenCV.loadLocally();
        board = BenchmarkFixtures.artwork(1200, 900);
        for (int index = 0; index < 6; index++) {
            Rect bounds = new Rect(60 + 180 * index, 200 + 40 * index, 90, 70 + 5 * index);
            gaps.add(new BoardPieceTracer.BoundaryTrace(outline(bounds), bounds, 0.9));
        }
        for (int index = 0; index < 20; index++) {
            Rect bounds = new Rect(20 + 55 * index, 600 + 7 * (index % 5), 80 + index, 75);
            PuzzlePiece piece = new PuzzlePiece(
                    "piece-" + index, new NormalizedBounds(0.1, 0.1, 0.5, 0.5), 4, 0.9);
            pieces.add(new PieceCandidate(piece, new MatOfPoint(outline(bounds)), bounds));
        }
    }

    @TearDown(Level.Trial)
    public void tearDown() {
        pieces.forEach(PieceCandidate::close);
        board.release();
    }

    @Benchmark
    public int matchSlots() {
        // The board doubles as the reference, so that registration is immediate and scoring dominates.
        return new BoardSlotMatcher().match(board, board, board, gaps, pieces, Map.of()).matches().size();
    }

    /** A rectangle with a tab on the right, so that rotation matters. */
    private static Point[] outline(Rect bounds) {
        double right = bounds.x + bounds.width * 0.8;
        return new Point[] {
                new Point(bounds.x, bounds.y),
                new Point(right, bounds.y),
                new Point(right, bounds.y + bounds.height * 0.35),
                new Point(bounds.x + bounds.width - 1, bounds.y + bounds.height * 0.5),
                new Point(right, bounds.y + bounds.height * 0.65),
                new Point(right, bounds.y + bounds.height - 1),
                new Point(bounds.x, bounds.y + bounds.height - 1)
        };
    }
}
