package com.jigsaw.solver.image.internal.solve;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import com.jigsaw.solver.image.JigsawImageService.SolveAlgorithm;
import com.jigsaw.solver.image.internal.board.GridOccupancy;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

/**
 * Computational inputs, independent of artifact names. All Mats are borrowed: callers keep them alive
 * and unchanged through assembly and any validation, and release them afterwards. Scale converts a
 * cutout pixel to board pixels, using persisted transforms when available and legacy estimates otherwise.
 */
public final class PreparedPuzzle {
    private final Mat board;
    private final Mat foreground;
    private final Grid grid;
    private final List<Piece> pieces;
    private final boolean artworkAvailable;
    private final SolveAlgorithm algorithm;
    private final Readiness readiness;

    private PreparedPuzzle(Mat board, Mat foreground, Grid grid, List<Piece> pieces,
            boolean artworkAvailable, SolveAlgorithm algorithm, Readiness readiness) {
        this.board = board;
        this.foreground = foreground;
        this.grid = grid;
        this.pieces = java.util.Collections.unmodifiableList(new ArrayList<>(pieces));
        this.artworkAvailable = artworkAvailable;
        this.algorithm = algorithm;
        this.readiness = readiness;
    }

    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "PreparedPuzzle borrows the board Mat for the lifetime documented on this type.")
    public Mat board() {
        return board;
    }
    @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "PreparedPuzzle borrows the foreground Mat for the lifetime documented on this type.")
    public Mat foreground() {
        return foreground;
    }
    public Grid grid() {
        return grid;
    }
    public List<Piece> pieces() {
        return pieces;
    }
    public boolean artworkAvailable() {
        return artworkAvailable;
    }
    public SolveAlgorithm algorithm() {
        return algorithm;
    }
    public Readiness readiness() {
        return readiness;
    }
    public record Grid(int columns, int rows, int totalPieces, int savedPlacedPieces) {
    }

    public record Piece(String id, Mat cutout, double boardScale, String scaleProblem) {
        @SuppressFBWarnings(value = "EI_EXPOSE_REP2", justification = "PreparedPuzzle pieces borrow cutout Mats under the ownership contract documented on PreparedPuzzle.")
        public Piece {
        }

        public Piece(String id, Mat cutout, double boardScale) {
            this(id, cutout, boardScale, null);
        }

        @Override
        @SuppressFBWarnings(value = "EI_EXPOSE_REP", justification = "PreparedPuzzle pieces borrow cutout Mats under the ownership contract documented on PreparedPuzzle.")
        public Mat cutout() {
            return cutout;
        }

        /** Returns an owned binary board-scale mask; the caller must release it. */
        public Mat boardMask() {
            if (cutout == null || cutout.empty() || cutout.channels() != 4
                    || !Double.isFinite(boardScale) || boardScale <= 0) {
                throw new IllegalStateException("A valid cutout and board scale are required for " + id);
            }
            Mat alpha = new Mat();
            try {
                Core.extractChannel(cutout, alpha, 3);
                Imgproc.threshold(alpha, alpha, 127, 255, Imgproc.THRESH_BINARY);
                if (boardScale == 1) {
                    Mat result = alpha;
                    alpha = null;
                    return result;
                }
                Mat scaled = new Mat();
                try {
                    Imgproc.resize(alpha, scaled, new Size(), boardScale, boardScale, Imgproc.INTER_NEAREST);
                    return scaled;
                } catch (RuntimeException | Error exception) {
                    scaled.release();
                    throw exception;
                }
            } finally {
                if (alpha != null) {
                    alpha.release();
                }
            }
        }
    }

    public enum IssueCode {
        INVALID_GRID, MISSING_FOREGROUND, UNCERTAIN_OCCUPANCY, PLACED_COUNT_CONFLICT, FOREGROUND_WITHOUT_PLACEMENTS, INVENTORY_MISMATCH, DUPLICATE_ID, INVALID_ID, MISSING_CUTOUT, INVALID_CUTOUT, EMPTY_CUTOUT, INVALID_SCALE, PARTIAL_BOARD_UNSUPPORTED
    }

    public record Issue(IssueCode code, String message) {
    }

    public record Capabilities(boolean fixedPlacements, boolean partialAssembly,
            boolean artworkScoring, boolean flips, boolean referenceScoring, boolean boardSpaceMasks) {
    }

    public record Readiness(Grid grid, List<GridOccupancy.Cell> cells, int occupied, int empty,
            int uncertain, int expectedLoosePieces, int detectedLoosePieces,
            Capabilities capabilities, List<Issue> issues) {
        public Readiness {
            cells = List.copyOf(cells);
            issues = List.copyOf(issues);
        }

        public boolean ready() {
            return issues.stream().noneMatch(
                    issue -> issue.code() != IssueCode.INVENTORY_MISMATCH || !capabilities.partialAssembly());
        }

        public void requireReady() throws IOException {
            if (!ready()) {
                throw new IOException("Puzzle not ready: " + issues.stream()
                        .map(Issue::message).collect(java.util.stream.Collectors.joining("; ")));
            }
        }
    }

    /** Validates borrowed computational inputs without accessing files or taking native ownership. */
    public static PreparedPuzzle prepare(Mat board, Mat foreground, Grid grid, List<Piece> pieces,
            SolveAlgorithm algorithm, boolean artworkAvailable) {
        return prepare(board, foreground, null, grid, pieces, algorithm, artworkAvailable);
    }

    public static PreparedPuzzle prepare(Mat board, Mat foreground, Mat occlusionMask,
            Grid grid, List<Piece> pieces, SolveAlgorithm algorithm, boolean artworkAvailable) {
        java.util.Objects.requireNonNull(pieces, "pieces");
        java.util.Objects.requireNonNull(algorithm, "algorithm");
        List<Issue> issues = new ArrayList<>();
        List<GridOccupancy.Cell> cells = List.of();
        boolean validGrid = board != null && !board.empty() && grid != null
                && grid.rows() >= 2 && grid.columns() >= 2
                && grid.rows() <= board.rows() && grid.columns() <= board.cols()
                && (long) grid.rows() * grid.columns() == grid.totalPieces()
                && grid.savedPlacedPieces() >= 0 && grid.savedPlacedPieces() <= grid.totalPieces();
        if (!validGrid) {
            issues.add(new Issue(IssueCode.INVALID_GRID,
                    "A valid exact rectangular board grid and placed count are required"));
        }
        boolean validForeground = board != null && !board.empty() && foreground != null && !foreground.empty()
                && foreground.type() == CvType.CV_8UC1
                && foreground.cols() == board.cols() && foreground.rows() == board.rows();
        if (!validForeground) {
            issues.add(new Issue(IssueCode.MISSING_FOREGROUND, "An 8-bit board-sized foreground mask is required"));
        } else if (validGrid) {
            cells = GridOccupancy.classify(foreground, occlusionMask, grid.columns(), grid.rows());
        }
        int occupied = (int) cells.stream().filter(c -> c.state() == GridOccupancy.State.OCCUPIED).count();
        int empty = (int) cells.stream().filter(c -> c.state() == GridOccupancy.State.EMPTY).count();
        int uncertain = cells.size() - occupied - empty;
        if (uncertain > 0) {
            issues.add(new Issue(IssueCode.UNCERTAIN_OCCUPANCY, uncertain + " grid cells have uncertain occupancy"));
        }
        if (!cells.isEmpty() && occupied != grid.savedPlacedPieces()) {
            issues.add(new Issue(IssueCode.PLACED_COUNT_CONFLICT, occupied
                    + " occupied grid cells conflict with saved placed-piece count " + grid.savedPlacedPieces()));
        }
        if (validGrid && validForeground && grid.savedPlacedPieces() == 0) {
            Mat binary = new Mat();
            try {
                Imgproc.threshold(foreground, binary, 127, 255, Imgproc.THRESH_BINARY);
                if (Core.countNonZero(binary) != 0) {
                    issues.add(new Issue(IssueCode.FOREGROUND_WITHOUT_PLACEMENTS,
                            "Board foreground contains opaque pixels despite zero saved placements"));
                }
            } finally {
                binary.release();
            }
        }
        int expected = validGrid ? grid.totalPieces() - grid.savedPlacedPieces() : -1;
        if (validGrid && pieces.size() != expected) {
            issues.add(new Issue(IssueCode.INVENTORY_MISMATCH, "Expected " + expected
                    + " loose pieces but detected " + pieces.size()));
        }
        validatePieces(pieces, algorithm, issues);
        boolean zolver = algorithm.isZolver();
        if (zolver && validGrid && grid.savedPlacedPieces() != 0) {
            issues.add(new Issue(IssueCode.PARTIAL_BOARD_UNSUPPORTED, "Zolver supports only an unstarted puzzle"));
        }
        boolean masksAvailable = pieces.stream().allMatch(piece -> piece != null && piece.cutout() != null
                && !piece.cutout().empty() && piece.cutout().channels() == 4
                && Double.isFinite(piece.boardScale()) && piece.boardScale() > 0);
        Capabilities capabilities = new Capabilities(!zolver, !zolver,
                (zolver || algorithm == SolveAlgorithm.BEST_BUDDY_ELASTIC) && artworkAvailable,
                false, false, masksAvailable);
        Readiness report = new Readiness(grid, cells, occupied, empty, uncertain, expected,
                pieces.size(), capabilities, issues);
        return new PreparedPuzzle(board, foreground, grid, pieces, artworkAvailable, algorithm, report);
    }

    private static void validatePieces(List<Piece> pieces, SolveAlgorithm algorithm, List<Issue> issues) {
        Set<String> ids = new HashSet<>();
        for (Piece piece : pieces) {
            if (piece == null) {
                issues.add(new Issue(IssueCode.INVALID_ID, "A loose piece has no ID"));
                continue;
            }
            String id = piece.id();
            if (id == null || id.isBlank()) {
                issues.add(new Issue(IssueCode.INVALID_ID, "A loose piece has no ID"));
                id = "(unnamed)";
            } else if (!ids.add(id)) {
                issues.add(new Issue(IssueCode.DUPLICATE_ID, "Duplicate piece ID: " + id));
            }
            Mat cutout = piece.cutout();
            if (cutout == null) {
                issues.add(new Issue(IssueCode.MISSING_CUTOUT, "Missing cutout: " + id));
            } else if (cutout.empty()) {
                issues.add(new Issue(IssueCode.EMPTY_CUTOUT, "Cutout image is empty: " + id));
            } else if (cutout.channels() != 4 || cutout.depth() != CvType.CV_8U) {
                issues.add(new Issue(IssueCode.INVALID_CUTOUT, "Cutout must be an 8-bit transparent image: " + id));
            } else {
                Mat alpha = new Mat();
                try {
                    Core.extractChannel(cutout, alpha, 3);
                    Imgproc.threshold(alpha, alpha, 127, 255, Imgproc.THRESH_BINARY);
                    if (Core.countNonZero(alpha) == 0) {
                        issues.add(new Issue(IssueCode.EMPTY_CUTOUT, "Cutout has an empty alpha mask: " + id));
                    }
                } finally {
                    alpha.release();
                }
            }
            if ((!algorithm.isZolver() || piece.scaleProblem() != null)
                    && (!Double.isFinite(piece.boardScale()) || piece.boardScale() <= 0
                            || (cutout != null && !cutout.empty()
                                    && (Math.round(cutout.cols() * piece.boardScale()) < 1
                                            || Math.round(cutout.rows() * piece.boardScale()) < 1)))) {
                issues.add(new Issue(IssueCode.INVALID_SCALE, "Valid board-to-cutout scale required for: " + id
                        + (piece.scaleProblem() == null ? "" : " (" + piece.scaleProblem() + ")")));
            }
        }
    }
}
