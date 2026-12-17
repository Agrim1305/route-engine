package routeengine.route;

import java.util.Arrays;
import java.util.Optional;
import routeengine.graph.Graph;

/** Snaps a coordinate to the nearest node or shape point of a graph. */
public final class RoadIndex {
    private final Graph graph;
    private final Snapper points; // ids below the node count are nodes, the rest shape points

    public RoadIndex(Graph graph) {
        this.graph = graph;
        this.points = new Snapper(joined(graph.lat, graph.geomLat), joined(graph.lon, graph.geomLon));
    }

    private static int[] joined(int[] first, int[] second) {
        int[] all = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, all, first.length, second.length);
        return all;
    }

    /** The place nearest the coordinate, or empty if no road is within {@link Snapper#LIMIT_METERS}. */
    public Optional<Place> snap(int latE7, int lonE7) {
        return points.nearest(latE7, lonE7).map(hit -> {
            if (hit.point() < graph.nodeCount()) {
                return Place.node(graph, hit.point(), hit.meters());
            }
            int p = hit.point() - graph.nodeCount();
            int edge = graph.edgeOfShapePoint(p);
            int twin = reverseOf(edge);
            int[] edges = twin < 0 ? new int[] {edge} : new int[] {edge, twin};
            int[] at = twin < 0 ? new int[] {p}
                    : new int[] {p, graph.geomOffsets[twin + 1] - 1 - (p - graph.geomOffsets[edge])};
            return new Place(graph.geomLat[p], graph.geomLon[p], hit.meters(), -1, edges, at);
        });
    }

    /** The edge that is the same road driven the other way, or -1 if it is one-way. */
    private int reverseOf(int edge) {
        int from = graph.source(edge);
        int to = graph.targets[edge];
        int start = graph.geomOffsets[edge];
        int length = graph.geomOffsets[edge + 1] - start;
        for (int e = graph.offsets[to]; e < graph.offsets[to + 1]; e++) {
            if (e == edge || graph.targets[e] != from || graph.geomOffsets[e + 1] - graph.geomOffsets[e] != length) {
                continue;
            }
            boolean mirrored = true;
            for (int i = 0; i < length && mirrored; i++) {
                int other = graph.geomOffsets[e + 1] - 1 - i;
                mirrored = graph.geomLat[start + i] == graph.geomLat[other]
                        && graph.geomLon[start + i] == graph.geomLon[other];
            }
            if (mirrored) {
                return e;
            }
        }
        return -1;
    }
}
