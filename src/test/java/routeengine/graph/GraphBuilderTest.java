package routeengine.graph;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GraphBuilderTest {
    /** A centre (0) with three arms: 0-1-2-3, 0-4-5 and 0-6. Segment 1-2 is slower. */
    static TestRoads threeArms() {
        return TestRoads.withNodes(7)
                .twoWay(0, 1, 50).twoWay(1, 2, 30).twoWay(2, 3, 50)
                .twoWay(0, 4, 50).twoWay(4, 5, 50)
                .twoWay(0, 6, 60);
    }

    @Test
    void edgeTimeIsMillisecondsRoundedUp() {
        TestRoads roads = new TestRoads();
        int a = roads.node(-349_000_000, 1_386_000_000);
        int b = roads.node(-349_009_000, 1_386_000_000); // 0.0009 degrees of latitude
        Graph g = GraphBuilder.build(roads.twoWay(a, b, 50).edgeList(), false).graph();
        assertEquals(100.0756, Geo.meters(g.lat[0], g.lon[0], g.lat[1], g.lon[1]), 0.001);
        assertEquals(7206, g.weights[0]); // 7205.44 ms
    }

    @Test
    void keepsOnlyTheLargestStronglyConnectedComponent() {
        TestRoads roads = TestRoads.withNodes(6)
                .twoWay(0, 1, 50).twoWay(1, 2, 50).twoWay(2, 0, 50)
                .oneWay(2, 3, 50)  // a trap: you can drive in but never back
                .twoWay(4, 5, 50); // an island
        GraphBuilder.Result result = GraphBuilder.build(roads.edgeList(), false);
        assertEquals(3, result.graph().nodeCount());
        assertEquals(6, result.graph().edgeCount());
        assertEquals(3, result.componentNodes());
        assertEquals(6, result.componentSegments());
    }

    @Test
    void oneWayRoadsGetNoReverseEdge() {
        TestRoads roads = TestRoads.withNodes(3).oneWay(0, 1, 50).oneWay(1, 2, 50).oneWay(2, 0, 50);
        Graph g = GraphBuilder.build(roads.edgeList(), false).graph();
        assertArrayEquals(new int[] {0, 1, 2, 3}, g.offsets);
        assertArrayEquals(new int[] {1, 2, 0}, g.targets);
    }

    @Test
    void mergesShapePointsKeepingGeometryAndCost() {
        Graph plain = GraphBuilder.build(threeArms().edgeList(), false).graph();
        Graph merged = GraphBuilder.build(threeArms().edgeList(), true).graph();
        assertEquals(7, plain.nodeCount());
        assertEquals(12, plain.edgeCount());
        assertEquals(4, merged.nodeCount()); // centre and three ends: old nodes 0, 3, 5, 6
        assertEquals(6, merged.edgeCount());

        long[] full = TestRoads.times(plain, 0);
        assertArrayEquals(new long[] {0, full[3], full[5], full[6]}, TestRoads.times(merged, 0));

        // The edge from the centre to old node 3 passes old nodes 1 then 2; the return edge 2 then 1.
        int out = merged.offsets[0];
        assertEquals(1, merged.targets[out]);
        assertShape(merged, out, plain.lat[1], plain.lat[2]);
        assertShape(merged, merged.offsets[1], plain.lat[2], plain.lat[1]);
    }

    private static void assertShape(Graph g, int edge, int... lats) {
        assertArrayEquals(lats,
                java.util.Arrays.copyOfRange(g.geomLat, g.geomOffsets[edge], g.geomOffsets[edge + 1]));
    }

    @Test
    void keepsOneNodeOfAnIsolatedRing() {
        TestRoads oneWay = TestRoads.withNodes(3).oneWay(0, 1, 50).oneWay(1, 2, 50).oneWay(2, 0, 50);
        Graph g = GraphBuilder.build(oneWay.edgeList(), true).graph();
        assertEquals(1, g.nodeCount());
        assertEquals(1, g.edgeCount());
        assertEquals(2, g.geomLat.length);

        TestRoads twoWay = TestRoads.withNodes(3).twoWay(0, 1, 50).twoWay(1, 2, 50).twoWay(2, 0, 50);
        g = GraphBuilder.build(twoWay.edgeList(), true).graph();
        assertEquals(1, g.nodeCount());
        assertEquals(2, g.edgeCount());
    }

    /** Merging must never change a travel time: random networks, both builds, exact equality. */
    @Test
    void mergedAndUnmergedGraphsAgreeOnRandomNetworks() {
        for (int seed = 0; seed < 200; seed++) {
            EdgeList roads = randomNetwork(new Random(seed)).edgeList();
            Graph plain = GraphBuilder.build(roads, false).graph();
            Graph merged = GraphBuilder.build(roads, true).graph();

            Map<Long, Integer> plainId = new HashMap<>();
            for (int v = 0; v < plain.nodeCount(); v++) {
                plainId.put(key(plain.lat[v], plain.lon[v]), v);
            }
            Set<Long> covered = new HashSet<>();
            for (int v = 0; v < merged.nodeCount(); v++) {
                covered.add(key(merged.lat[v], merged.lon[v]));
            }
            for (int i = 0; i < merged.geomLat.length; i++) {
                covered.add(key(merged.geomLat[i], merged.geomLon[i]));
            }
            assertEquals(plainId.keySet(), covered, "seed " + seed + ": every point must survive");

            for (int from = 0; from < merged.nodeCount(); from++) {
                long[] fast = TestRoads.times(merged, from);
                long[] slow = TestRoads.times(plain, plainId.get(key(merged.lat[from], merged.lon[from])));
                for (int to = 0; to < merged.nodeCount(); to++) {
                    int plainTo = plainId.get(key(merged.lat[to], merged.lon[to]));
                    assertEquals(slow[plainTo], fast[to], "seed " + seed + " " + from + "->" + to);
                }
            }
            assertTrue(merged.nodeCount() <= plain.nodeCount());
        }
    }

    private static long key(int lat, int lon) {
        return ((long) lat << 32) | (lon & 0xffffffffL);
    }

    /** A 4x4 street grid; each block is missing, two-way or one-way, with up to 3 shape points. */
    private static TestRoads randomNetwork(Random random) {
        TestRoads roads = new TestRoads();
        int size = 4;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                roads.node(-349_000_000 - r * 90_000, 1_386_000_000 + c * 90_000);
            }
        }
        int extra = 0;
        for (int r = 0; r < size; r++) {
            for (int c = 0; c < size; c++) {
                for (int[] step : new int[][] {{0, 1}, {1, 0}}) {
                    int r2 = r + step[0], c2 = c + step[1];
                    if (r2 >= size || c2 >= size || random.nextInt(10) < 2) {
                        continue;
                    }
                    boolean oneWay = random.nextInt(10) < 3;
                    boolean reversed = random.nextBoolean();
                    int prev = reversed ? r2 * size + c2 : r * size + c;
                    int end = reversed ? r * size + c : r2 * size + c2;
                    int shapePoints = random.nextInt(4);
                    for (int i = 0; i <= shapePoints; i++) {
                        extra++;
                        int next = i == shapePoints ? end
                                : roads.node(-349_000_000 - r * 90_000 - extra * 37,
                                        1_386_000_000 + c * 90_000 + extra * 53);
                        int kmh = 30 + 10 * random.nextInt(6);
                        if (oneWay) {
                            roads.oneWay(prev, next, kmh);
                        } else {
                            roads.twoWay(prev, next, kmh);
                        }
                        prev = next;
                    }
                }
            }
        }
        return roads;
    }
}
