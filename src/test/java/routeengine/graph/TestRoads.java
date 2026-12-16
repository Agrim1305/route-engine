package routeengine.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.PriorityQueue;

/** Hand-built road networks for tests, and a deliberately simple Dijkstra to check them with. */
final class TestRoads {
    private final List<int[]> nodes = new ArrayList<>();
    private final List<int[]> segments = new ArrayList<>();

    /** Adds n nodes about 100 m apart and returns this. */
    static TestRoads withNodes(int n) {
        TestRoads roads = new TestRoads();
        for (int i = 0; i < n; i++) {
            roads.node(-349_000_000 - i * 9_000, 1_386_000_000 + (i % 3) * 7_000);
        }
        return roads;
    }

    int node(int latE7, int lonE7) {
        nodes.add(new int[] {latE7, lonE7});
        return nodes.size() - 1;
    }

    TestRoads oneWay(int a, int b, int kmh) {
        segments.add(new int[] {a, b, kmh});
        return this;
    }

    TestRoads twoWay(int a, int b, int kmh) {
        return oneWay(a, b, kmh).oneWay(b, a, kmh);
    }

    EdgeList edgeList() {
        return new EdgeList(
                nodes.stream().mapToInt(n -> n[0]).toArray(),
                nodes.stream().mapToInt(n -> n[1]).toArray(),
                segments.stream().mapToInt(s -> s[0]).toArray(),
                segments.stream().mapToInt(s -> s[1]).toArray(),
                segments.stream().mapToInt(s -> s[2]).toArray());
    }

    /** Travel time in ms from one node to every other; Long.MAX_VALUE where unreachable. */
    static long[] times(Graph g, int from) {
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
}
