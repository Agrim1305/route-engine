package routeengine.route;

import java.util.Arrays;
import java.util.Optional;
import routeengine.graph.Geo;
import routeengine.graph.Graph;

/**
 * Best-first search. Dijkstra orders the queue by time so far; A* adds an estimate of the time still
 * to go, the straight-line distance at the fastest speed in the graph, rounded down to whole ms.
 *
 * <p>There is no closed set: a node found more cheaply is queued again even if it was already
 * expanded, so an estimate that rounding has made very slightly inconsistent cannot cost optimality.
 * Safe to share between threads.
 */
public final class SearchRouter implements Router {
    /** How far the estimate stays below the true cost, over every edge. Negative would be a bug. */
    public record Margin(int smallestMillis, int edgesAtSmallest, int edges) {}

    private final Graph graph;
    private final boolean estimating;
    private final int[] source; // the node each edge leaves

    private SearchRouter(Graph graph, boolean estimating) {
        this.graph = graph;
        this.estimating = estimating;
        this.source = new int[graph.edgeCount()];
        for (int v = 0; v < graph.nodeCount(); v++) {
            Arrays.fill(source, graph.offsets[v], graph.offsets[v + 1], v);
        }
    }

    public static SearchRouter dijkstra(Graph graph) {
        return new SearchRouter(graph, false);
    }

    public static SearchRouter aStar(Graph graph) {
        return new SearchRouter(graph, true);
    }

    public static Margin estimateMargin(Graph graph) {
        int smallest = Integer.MAX_VALUE;
        int count = 0;
        for (int u = 0; u < graph.nodeCount(); u++) {
            for (int e = graph.offsets[u]; e < graph.offsets[u + 1]; e++) {
                int margin = graph.weights[e] - estimate(graph, u, graph.targets[e]);
                if (margin < smallest) {
                    smallest = margin;
                    count = 0;
                }
                count += margin == smallest ? 1 : 0;
            }
        }
        return new Margin(smallest, count, graph.edgeCount());
    }

    private static int estimate(Graph graph, int from, int to) {
        return (int) Math.floor(Geo.meters(graph.lat[from], graph.lon[from], graph.lat[to], graph.lon[to])
                * 3600 / graph.maxSpeedKmh);
    }

    @Override
    public Optional<Route> route(int from, int to) {
        int n = graph.nodeCount();
        int[] cost = new int[n];
        int[] via = new int[n]; // the edge each node was reached by
        int[] toGo = new int[n];
        Arrays.fill(cost, Integer.MAX_VALUE);
        Arrays.fill(toGo, estimating ? -1 : 0);
        LongHeap queue = new LongHeap(); // (cost + estimate) in the high half, node in the low half
        cost[from] = 0;
        if (estimating) {
            toGo[from] = estimate(graph, from, to);
        }
        queue.push((long) toGo[from] << 32 | from);
        int expanded = 0;
        while (!queue.isEmpty()) {
            long head = queue.pop();
            int u = (int) head;
            if (head >>> 32 != cost[u] + toGo[u]) {
                continue; // stale: a cheaper way here was queued after this one
            }
            if (u == to) {
                return Optional.of(trace(from, to, cost[to], via, expanded));
            }
            expanded++;
            for (int e = graph.offsets[u]; e < graph.offsets[u + 1]; e++) {
                int v = graph.targets[e];
                int reached = cost[u] + graph.weights[e];
                if (reached < cost[v]) {
                    cost[v] = reached;
                    via[v] = e;
                    if (toGo[v] < 0) {
                        toGo[v] = estimate(graph, v, to);
                    }
                    queue.push((long) (reached + toGo[v]) << 32 | v);
                }
            }
        }
        return Optional.empty();
    }

    private Route trace(int from, int to, int millis, int[] via, int expanded) {
        int length = 0;
        for (int v = to; v != from; v = source[via[v]]) {
            length++;
        }
        int[] nodes = new int[length + 1];
        int[] edges = new int[length];
        nodes[0] = from;
        for (int v = to, i = length; v != from; v = source[via[v]]) {
            nodes[i] = v;
            edges[--i] = via[v];
        }
        double meters = 0;
        for (int i = 0; i < length; i++) {
            meters += graph.edgeMeters(nodes[i], edges[i]);
        }
        return new Route(nodes, edges, millis, meters, expanded);
    }
}
