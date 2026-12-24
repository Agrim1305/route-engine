package routeengine.route;

import java.util.Arrays;
import java.util.Comparator;
import java.util.PriorityQueue;
import routeengine.graph.Graph;

/**
 * A slow, simple Dijkstra that shares no code with {@link SearchRouter}, for {@code pfx verify} to
 * check it with. Every shape point is a stop of its own, numbered after the nodes, so a route that
 * starts or ends mid-road needs no special case.
 */
public final class PlainDijkstra {
    private PlainDijkstra() {}

    /** The travel time in ms, or -1 if there is no route. */
    public static int millis(Graph g, Place from, Place to) {
        long[] best = new long[g.nodeCount() + g.geomLat.length];
        Arrays.fill(best, Long.MAX_VALUE);
        PriorityQueue<long[]> queue = new PriorityQueue<>(Comparator.comparingLong(entry -> entry[0]));
        for (int stop : stops(g, from)) {
            reach(stop, 0, best, queue);
        }
        int[] goals = stops(g, to);
        while (!queue.isEmpty()) {
            long[] head = queue.poll();
            int stop = (int) head[1];
            if (head[0] > best[stop]) {
                continue;
            }
            if (Arrays.stream(goals).anyMatch(goal -> goal == stop)) {
                return Math.toIntExact(head[0]);
            }
            if (stop < g.nodeCount()) {
                for (int e = g.offsets[stop]; e < g.offsets[stop + 1]; e++) {
                    drive(g, e, g.geomOffsets.length > 0 ? g.geomOffsets[e] : 0, 0, head[0], best, queue);
                }
            } else {
                int p = stop - g.nodeCount();
                drive(g, g.edgeOfShapePoint(p), p + 1, g.geomMillis[p], head[0], best, queue);
            }
        }
        return -1;
    }

    private static int[] stops(Graph g, Place place) {
        return place.node() >= 0 ? new int[] {place.node()}
                : Arrays.stream(place.points()).map(p -> g.nodeCount() + p).toArray();
    }

    /** One step along edge e: to shape point {@code next} if the edge has it, otherwise to its end. */
    private static void drive(Graph g, int e, int next, int along, long time, long[] best, PriorityQueue<long[]> queue) {
        if (g.geomOffsets.length > 0 && next < g.geomOffsets[e + 1]) {
            reach(g.nodeCount() + next, time + g.geomMillis[next] - along, best, queue);
        } else {
            reach(g.targets[e], time + g.weights[e] - along, best, queue);
        }
    }

    private static void reach(int stop, long time, long[] best, PriorityQueue<long[]> queue) {
        if (time < best[stop]) {
            best[stop] = time;
            queue.add(new long[] {time, stop});
        }
    }
}
