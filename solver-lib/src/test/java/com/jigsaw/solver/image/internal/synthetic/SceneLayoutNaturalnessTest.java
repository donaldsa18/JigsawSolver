package com.jigsaw.solver.image.internal.synthetic;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;

import com.jigsaw.solver.image.SyntheticPuzzle.Placement;

import nu.pattern.OpenCV;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneLayoutNaturalnessTest {
    @BeforeAll
    static void loadOpenCv() {
        OpenCV.loadLocally();
    }

    @Test
    void boardPlacementVariesSlightlyAndRepeatablyWithSeed() throws Exception {
        Mat labels = new Mat(64, 64, CvType.CV_32SC1, new Scalar(1));
        try {
            List<Placement> pieces = pieces(2);
            List<Object> shapes = List.of(shape(), shape());
            Set<String> positions = new HashSet<>();
            for (long seed = 0; seed < 12; seed++) {
                Object layout = call("layoutBoardPieces", new Class<?>[]{Rect.class, Mat.class, Set.class,
                        List.class, List.class, int.class, long.class}, new Rect(0, 0, 64, 64), labels,
                        Set.of(1), pieces, shapes, 0, seed);
                Object repeated = call("layoutBoardPieces", new Class<?>[]{Rect.class, Mat.class, Set.class,
                        List.class, List.class, int.class, long.class}, new Rect(0, 0, 64, 64), labels,
                        Set.of(1), pieces, shapes, 0, seed);
                List<?> placed = (List<?>) accessor(layout, "pieces");
                List<?> repeat = (List<?>) accessor(repeated, "pieces");
                assertEquals(1, placed.size());
                assertEquals(coordinates(placed.get(0)), coordinates(repeat.get(0)));
                positions.add(coordinates(placed.get(0)));
            }
            assertTrue(positions.size() > 1, "board placements should not always be exactly centred");
        } finally {
            labels.release();
        }
    }

    @Test
    void densePackingHasSmallSeededHeightIrregularityWithoutOverlap() throws Exception {
        List<Placement> pieces = pieces(8);
        List<Object> shapes = new ArrayList<>();
        for (int i = 0; i < pieces.size(); i++) {
            shapes.add(shape());
        }
        Object grid = construct("PackingGrid", new Class<?>[]{Rect.class, int.class, int.class, long[][].class},
                new Rect(0, 0, 120, 60), 40, 20, new long[20][2]);
        Class<?> gridType = grid.getClass();
        Class<?>[] types = {List.class, List.class, gridType, int.class, long.class, boolean.class};
        List<?> placed = (List<?>) call("layoutPieces", types, pieces, shapes, grid, 0, 42L, false);
        List<?> repeat = (List<?>) call("layoutPieces", types, pieces, shapes, grid, 0, 42L, false);
        assertEquals(8, placed.size());
        Set<Integer> heights = new HashSet<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < placed.size(); i++) {
            Object piece = placed.get(i);
            assertEquals(coordinates(piece), coordinates(repeat.get(i)));
            ids.add(((Placement) accessor(piece, "source")).pieceId());
            int x = (int) accessor(piece, "x");
            int y = (int) accessor(piece, "y");
            heights.add(y);
            for (int j = 0; j < i; j++) {
                int otherX = (int) accessor(placed.get(j), "x");
                int otherY = (int) accessor(placed.get(j), "y");
                assertTrue(Math.abs(x - otherX) >= 12 || Math.abs(y - otherY) >= 12);
            }
        }
        assertEquals(8, ids.size());
        assertTrue(heights.size() > 2, "dense rows should not line up at just two heights");
    }

    @Test
    void clusteredLayoutPrefersDenserThreeAndFourPieceGroupsDeterministically() throws Exception {
        Set<Integer> sizes = new HashSet<>();
        Random random = new Random(42);
        Random repeated = new Random(42);
        for (long seed = 0; seed < 32; seed++) {
            int size = (int) call("clusterGroupTarget", new Class<?>[]{Random.class}, random);
            int repeatedSize = (int) call("clusterGroupTarget", new Class<?>[]{Random.class}, repeated);
            assertEquals(size, repeatedSize);
            assertTrue(size == 3 || size == 4, "clustered scatter should avoid sparse two-piece groups");
            sizes.add(size);
        }
        assertEquals(Set.of(3, 4), sizes);
    }

    private static List<Placement> pieces(int count) {
        List<Placement> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            result.add(new Placement("slot-" + i, "piece-" + i, 0, 0, 0, List.of()));
        }
        return result;
    }

    private static Object shape() throws Exception {
        return construct("PieceShape", new Class<?>[]{Rect.class, int.class, long[].class},
                new Rect(0, 0, 12, 12), 4, new long[]{15, 15, 15, 15});
    }

    private static Object construct(String name, Class<?>[] types, Object... args) throws Exception {
        Class<?> type = Class.forName(SyntheticScene.class.getName() + "$" + name);
        Constructor<?> constructor = type.getDeclaredConstructor(types);
        constructor.setAccessible(true);
        return constructor.newInstance(args);
    }

    private static Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = SyntheticScene.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method.invoke(null, args);
    }

    private static Object accessor(Object value, String name) throws Exception {
        Method method = value.getClass().getDeclaredMethod(name);
        method.setAccessible(true);
        return method.invoke(value);
    }

    private static String coordinates(Object piece) throws Exception {
        return accessor(piece, "x") + "," + accessor(piece, "y");
    }
}
