package routeengine.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;

/** Hand-built road networks for tests, and a deliberately simple Dijkstra to check them with. */
public final class TestRoads {
    private final List<int[]> nodes = new ArrayList<>();
    private final List<int[]> segments = new ArrayList<>();

    /** Adds n nodes about 100 m apart and returns this. */
    public static TestRoads withNodes(int n) {
        TestRoads roads = new TestRoads();
        for (int i = 0; i < n; i++) {
            roads.node(-349_000_000 - i * 9_000, 1_386_000_000 + (i % 3) * 7_000);
        }
        return roads;
    }

    public int node(int latE7, int lonE7) {
        nodes.add(new int[] {latE7, lonE7});
        return nodes.size() - 1;
    }

    public TestRoads oneWay(int a, int b, int kmh) {
        segments.add(new int[] {a, b, kmh});
        return this;
    }

    public TestRoads twoWay(int a, int b, int kmh) {
        return oneWay(a, b, kmh).oneWay(b, a, kmh);
    }

    public EdgeList edgeList() {
        return new EdgeList(
                nodes.stream().mapToInt(n -> n[0]).toArray(),
                nodes.stream().mapToInt(n -> n[1]).toArray(),
                segments.stream().mapToInt(s -> s[0]).toArray(),
                segments.stream().mapToInt(s -> s[1]).toArray(),
                segments.stream().mapToInt(s -> s[2]).toArray());
    }

    /** Travel time in ms from one node to every other; Long.MAX_VALUE where unreachable. */
    public static long[] times(Graph g, int from) {
        long[] best = new long[g.nodeCount()];
        Arrays.fill(best, Long.MAX_VALUE);
        best[from] = 0;
        PriorityQueue<long[]> queue = new PriorityQueue<>((x, y) -> Long.compare(x[0], y[0]));
        queue.add(new long[] {0, from});
        while (!queue.isEmpty()) {
            long[] head = queue.poll();
            int u = (int) head[1];
            if (head[0] > best[u]) {
                continue;
            }
            for (int e = g.offsets[u]; e < g.offsets[u + 1]; e++) {
                long time = best[u] + g.weights[e];
                if (time < best[g.targets[e]]) {
                    best[g.targets[e]] = time;
                    queue.add(new long[] {time, g.targets[e]});
                }
            }
        }
        return best;
    }

    /** A 4x4 street grid; each block is missing, two-way or one-way, with up to 3 shape points. */
    public static TestRoads randomGrid(Random random) {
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
