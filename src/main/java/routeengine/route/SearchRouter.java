package routeengine.route;

import java.util.Arrays;
import java.util.Optional;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.graph.IntList;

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

    private SearchRouter(Graph graph, boolean estimating) {
        this.graph = graph;
        this.estimating = estimating;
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
        return estimate(graph, from, graph.lat[to], graph.lon[to]);
    }

    private static int estimate(Graph graph, int from, int latE7, int lonE7) {
        return (int) Math.floor(Geo.meters(graph.lat[from], graph.lon[from], latE7, lonE7)
                * 3600 / graph.maxSpeedKmh);
    }

    /**
     * Where a search may begin or finish: a node, the time between it and the place, and which of the
     * place's edges that time is along (-1 if the place is the node itself).
     */
    private record End(int node, int millis, int side) {}

    public Optional<Route> route(int from, int to) {
        return route(Place.node(graph, from, 0), Place.node(graph, to, 0));
    }

    @Override
    public Optional<Route> route(Place from, Place to) {
        End[] starts = ends(from, true);
        End[] finishes = ends(to, false);
        int best = Integer.MAX_VALUE;
        End finish = null; // stays null while the best route is straight along one edge
        int direct = -1;   // the side of `from` that route leaves along
        for (int i = 0; i < from.edges().length; i++) {
            for (int j = 0; j < to.edges().length; j++) {
                if (from.edges()[i] == to.edges()[j] && from.points()[i] <= to.points()[j]) {
                    int millis = graph.geomMillis[to.points()[j]] - graph.geomMillis[from.points()[i]];
                    if (millis < best) {
                        best = millis;
                        direct = i;
                    }
                }
            }
        }

        int n = graph.nodeCount();
        int[] cost = new int[n];
        int[] via = new int[n]; // the edge each node was reached by, -1 where the search began
        int[] toGo = new int[n];
        Arrays.fill(cost, Integer.MAX_VALUE);
        Arrays.fill(toGo, estimating ? -1 : 0);
        LongHeap queue = new LongHeap(); // (cost + estimate) in the high half, node in the low half
        int reached = 0;
        for (End start : starts) {
            int v = start.node;
            if (start.millis < cost[v]) {
                reached += cost[v] == Integer.MAX_VALUE ? 1 : 0;
                cost[v] = start.millis;
                via[v] = -1;
                if (toGo[v] < 0) {
                    toGo[v] = estimate(graph, v, to.latE7(), to.lonE7());
                }
                queue.push((long) (start.millis + toGo[v]) << 32 | v);
            }
        }
        boolean[] examined = new boolean[n];
        int expanded = 0;
        int reopened = 0;
        while (!queue.isEmpty()) {
            long head = queue.pop();
            int u = (int) head;
            int total = (int) (head >>> 32);
            if (total != cost[u] + toGo[u]) {
                continue; // stale: a cheaper way here was queued after this one
            }
            for (End end : finishes) {
                if (end.node == u && cost[u] + end.millis < best) {
                    best = cost[u] + end.millis;
                    finish = end;
                }
            }
            if (total >= best) {
                break; // nothing still queued can finish sooner
            }
            expanded++;
            reopened += examined[u] ? 1 : 0;
            examined[u] = true;
            for (int e = graph.offsets[u]; e < graph.offsets[u + 1]; e++) {
                int v = graph.targets[e];
                int time = cost[u] + graph.weights[e];
                if (time < cost[v]) {
                    reached += cost[v] == Integer.MAX_VALUE ? 1 : 0;
                    cost[v] = time;
                    via[v] = e;
                    if (toGo[v] < 0) {
                        toGo[v] = estimate(graph, v, to.latE7(), to.lonE7());
                    }
                    queue.push((long) (time + toGo[v]) << 32 | v);
                }
            }
        }
        if (best == Integer.MAX_VALUE) {
            return Optional.empty();
        }
        Path path = new Path();
        if (finish != null) {
            trace(path, from, to, starts, finish, cost, via);
        } else if (direct >= 0) {
            int first = from.points()[direct];
            for (int j = 0; j < to.edges().length; j++) {
                if (to.edges()[j] == from.edges()[direct]) {
                    path.shapePoints(first, to.points()[j] + 1);
                }
            }
        }
        return Optional.of(path.route(best, new Work(expanded, reached, reopened)));
    }

    private End[] ends(Place place, boolean leaving) {
        if (place.node() >= 0) {
            return new End[] {new End(place.node(), 0, -1)};
        }
        End[] ends = new End[place.edges().length];
        for (int side = 0; side < ends.length; side++) {
            int e = place.edges()[side];
            int along = graph.geomMillis[place.points()[side]];
            ends[side] = leaving
                    ? new End(graph.targets[e], graph.weights[e] - along, side)
                    : new End(graph.source(e), along, side);
        }
        return ends;
    }

    /** Walks back from the finishing node to wherever the search began, then lays the path down. */
    private void trace(Path path, Place from, Place to, End[] starts, End finish, int[] cost, int[] via) {
        IntList edges = new IntList();
        int v = finish.node;
        while (via[v] >= 0) {
            edges.add(via[v]);
            v = graph.source(via[v]);
        }
        for (End start : starts) {
            if (start.node == v && start.millis == cost[v]) {
                if (start.side >= 0) {
                    int e = from.edges()[start.side];
                    path.shapePoints(from.points()[start.side], graph.geomOffsets[e + 1]);
                }
                break;
            }
        }
        path.node(v);
        for (int i = edges.size() - 1; i >= 0; i--) {
            int e = edges.get(i);
            if (graph.geomOffsets.length > 0) {
                path.shapePoints(graph.geomOffsets[e], graph.geomOffsets[e + 1]);
            }
            path.node(graph.targets[e]);
        }
        if (finish.side >= 0) {
            int e = to.edges()[finish.side];
            path.shapePoints(graph.geomOffsets[e], to.points()[finish.side] + 1);
        }
    }

    /** The points of a route as they are found. */
    private final class Path {
        private final IntList lat = new IntList();
        private final IntList lon = new IntList();

        void node(int v) {
            lat.add(graph.lat[v]);
            lon.add(graph.lon[v]);
        }

        void shapePoints(int from, int end) {
            for (int p = from; p < end; p++) {
                lat.add(graph.geomLat[p]);
                lon.add(graph.geomLon[p]);
            }
        }

        Route route(int millis, Work work) {
            double meters = 0;
            for (int i = 1; i < lat.size(); i++) {
                meters += Geo.meters(lat.get(i - 1), lon.get(i - 1), lat.get(i), lon.get(i));
            }
            return new Route(millis, meters, work, lat.toArray(), lon.toArray());
        }
    }
}
