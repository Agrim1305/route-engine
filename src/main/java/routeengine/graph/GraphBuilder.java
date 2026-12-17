package routeengine.graph;

import java.util.Arrays;

/**
 * Turns road segments into a {@link Graph}: keep the largest strongly connected component, time each
 * segment, and optionally merge chains of shape points into single edges.
 */
public final class GraphBuilder {
    private GraphBuilder() {}

    /** The graph, plus the size of the largest strongly connected component it was built from. */
    public record Result(Graph graph, int componentNodes, int componentSegments) {}

    public static Result build(EdgeList roads, boolean mergeShapePoints) {
        int[] component = largestComponent(Adjacency.of(roads.lat().length, roads.from(), roads.to()));
        int[] id = new int[roads.lat().length];
        Arrays.fill(id, -1);
        for (int i = 0; i < component.length; i++) {
            id[component[i]] = i;
        }
        int n = component.length;
        int[] lat = new int[n];
        int[] lon = new int[n];
        for (int i = 0; i < n; i++) {
            lat[i] = roads.lat()[component[i]];
            lon[i] = roads.lon()[component[i]];
        }

        IntList from = new IntList();
        IntList to = new IntList();
        IntList millis = new IntList();
        int maxKmh = 0;
        for (int s = 0; s < roads.from().length; s++) {
            int a = id[roads.from()[s]];
            int b = id[roads.to()[s]];
            if (a < 0 || b < 0) {
                continue;
            }
            from.add(a);
            to.add(b);
            // Rounded up per segment, so merged and unmerged graphs give identical route times.
            millis.add(Math.toIntExact((long) Math.ceil(
                    Geo.meters(lat[a], lon[a], lat[b], lon[b]) * 3600 / roads.kmh()[s])));
            maxKmh = Math.max(maxKmh, roads.kmh()[s]);
        }

        Adjacency out = Adjacency.of(n, from.toArray(), to.toArray());
        int[] weight = out.reorder(millis.toArray());
        boolean[] keep = new boolean[n];
        if (mergeShapePoints) {
            Adjacency in = Adjacency.of(n, to.toArray(), from.toArray());
            boolean any = false;
            for (int v = 0; v < n; v++) {
                keep[v] = !isShapePoint(v, out, in);
                any |= keep[v];
            }
            if (!any && n > 0) {
                keep[0] = true; // the whole network is one ring
            }
        } else {
            Arrays.fill(keep, true);
        }
        return new Result(assemble(lat, lon, out, weight, keep, maxKmh), n, from.size());
    }

    /** A point a driver can only pass through: one road in and one out, or the same two both ways. */
    private static boolean isShapePoint(int v, Adjacency out, Adjacency in) {
        if (out.degree(v) != in.degree(v) || out.degree(v) < 1 || out.degree(v) > 2) {
            return false;
        }
        int a = out.neighbour(v, 0);
        int c = in.neighbour(v, 0);
        if (out.degree(v) == 1) {
            return a != c && a != v && c != v;
        }
        int b = out.neighbour(v, 1);
        int d = in.neighbour(v, 1);
        return a != b && a != v && b != v && (c == a && d == b || c == b && d == a);
    }

    private static Graph assemble(int[] lat, int[] lon, Adjacency out, int[] weight,
                                  boolean[] keep, int maxKmh) {
        int[] newId = new int[keep.length];
        int nodes = 0;
        for (int v = 0; v < keep.length; v++) {
            newId[v] = keep[v] ? nodes++ : -1;
        }
        int[] keptLat = new int[nodes];
        int[] keptLon = new int[nodes];
        int[] offsets = new int[nodes + 1];
        IntList targets = new IntList();
        IntList weights = new IntList();
        IntList geomOffsets = new IntList();
        IntList geomLat = new IntList();
        IntList geomLon = new IntList();
        IntList geomMillis = new IntList();
        geomOffsets.add(0);
        for (int u = 0; u < keep.length; u++) {
            if (!keep[u]) {
                continue;
            }
            keptLat[newId[u]] = lat[u];
            keptLon[newId[u]] = lon[u];
            for (int e = out.offsets[u]; e < out.offsets[u + 1]; e++) {
                int previous = u;
                int current = out.targets[e];
                long total = weight[e];
                while (!keep[current]) {
                    geomLat.add(lat[current]);
                    geomLon.add(lon[current]);
                    geomMillis.add(Math.toIntExact(total));
                    int step = out.offsets[current];
                    if (out.degree(current) == 2 && out.targets[step] == previous) {
                        step++; // do not turn back
                    }
                    total += weight[step];
                    previous = current;
                    current = out.targets[step];
                }
                targets.add(newId[current]);
                weights.add(Math.toIntExact(total));
                geomOffsets.add(geomLat.size());
            }
            offsets[newId[u] + 1] = targets.size();
        }
        return new Graph(keptLat, keptLon, offsets, targets.toArray(), weights.toArray(),
                geomLat.size() > 0 ? geomOffsets.toArray() : new int[0],
                geomLat.toArray(), geomLon.toArray(), geomMillis.toArray(), maxKmh);
    }

    /** Nodes of the largest strongly connected component, ascending. Tarjan's algorithm, no recursion. */
    private static int[] largestComponent(Adjacency graph) {
        int n = graph.offsets.length - 1;
        int[] index = new int[n];
        int[] low = new int[n];
        int[] edge = new int[n];
        int[] stack = new int[n]; // nodes not yet assigned to a component
        int[] path = new int[n];  // the depth-first search's own call stack
        boolean[] onStack = new boolean[n];
        Arrays.fill(index, -1);
        int[] best = new int[0];
        int counter = 0;
        int stackSize = 0;
        for (int start = 0; start < n; start++) {
            if (index[start] >= 0) {
                continue;
            }
            int depth = 0;
            path[0] = start;
            index[start] = low[start] = counter++;
            edge[start] = graph.offsets[start];
            stack[stackSize++] = start;
            onStack[start] = true;
            while (depth >= 0) {
                int v = path[depth];
                if (edge[v] < graph.offsets[v + 1]) {
                    int w = graph.targets[edge[v]++];
                    if (index[w] < 0) {
                        index[w] = low[w] = counter++;
                        edge[w] = graph.offsets[w];
                        stack[stackSize++] = w;
                        onStack[w] = true;
                        path[++depth] = w;
                    } else if (onStack[w]) {
                        low[v] = Math.min(low[v], index[w]);
                    }
                    continue;
                }
                if (--depth >= 0) {
                    low[path[depth]] = Math.min(low[path[depth]], low[v]);
                }
                if (low[v] == index[v]) {
                    int first = stackSize;
                    do {
                        onStack[stack[--first]] = false;
                    } while (stack[first] != v);
                    if (stackSize - first > best.length) {
                        best = Arrays.copyOfRange(stack, first, stackSize);
                    }
                    stackSize = first;
                }
            }
        }
        Arrays.sort(best);
        return best;
    }

    /** Edges grouped by source node, keeping their original order within a node. */
    private record Adjacency(int[] offsets, int[] targets, int[] position) {
        static Adjacency of(int n, int[] from, int[] to) {
            int[] offsets = new int[n + 1];
            for (int f : from) {
                offsets[f + 1]++;
            }
            for (int v = 0; v < n; v++) {
                offsets[v + 1] += offsets[v];
            }
            int[] next = offsets.clone();
            int[] targets = new int[from.length];
            int[] position = new int[from.length];
            for (int e = 0; e < from.length; e++) {
                position[e] = next[from[e]]++;
                targets[position[e]] = to[e];
            }
            return new Adjacency(offsets, targets, position);
        }

        /** Puts a per-edge array given in input order into this grouped order. */
        int[] reorder(int[] values) {
            int[] grouped = new int[values.length];
            for (int e = 0; e < values.length; e++) {
                grouped[position[e]] = values[e];
            }
            return grouped;
        }

        int degree(int v) {
            return offsets[v + 1] - offsets[v];
        }

        int neighbour(int v, int i) {
            return targets[offsets[v] + i];
        }
    }
}
