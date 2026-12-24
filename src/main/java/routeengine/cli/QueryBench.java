package routeengine.cli;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.Graph;
import routeengine.route.Router;
import routeengine.route.SearchRouter;
import routeengine.route.Snapper;

/**
 * Times both routers on the same random pairs of nodes, on each graph given. Nodes are drawn from the
 * first graph and found in the others by coordinate, so every graph answers the same questions.
 */
@Command(name = "query-bench", description = "Time Dijkstra and A* on random pairs of nodes.")
final class QueryBench implements Callable<Integer> {
    @Option(names = "--graph", required = true, description = "name=path, repeatable. First one is sampled.")
    LinkedHashMap<String, Path> graphs;
    @Option(names = "--pairs", defaultValue = "1000") int pairs;
    @Option(names = "--warmup", defaultValue = "200", description = "Untimed pairs run first.") int warmup;
    @Option(names = "--rounds", defaultValue = "3", description = "Times over the same pairs.") int rounds;
    @Option(names = "--seed", defaultValue = "1") long seed;
    @Option(names = "--only", description = "graph:algorithm (dijkstra, astar-great-circle or astar-chord). "
            + "Time just that one, so that nothing else shares this process's compiled search.")
    String only;
    @Option(names = "--out", description = "Save the result as JSON.") Path out;
    @Option(names = "--json") boolean json;

    private record Contender(String graph, String algorithm, SearchRouter router, int[][] pairs, long[] nanos) {}

    @Override
    public Integer call() throws IOException {
        Main.atLeast(1, "--pairs", pairs);
        Main.atLeast(1, "--rounds", rounds);
        Main.atLeast(0, "--warmup", warmup);
        StringBuilder command = new StringBuilder("pfx query-bench");
        graphs.forEach((name, path) -> command.append(" --graph ").append(name).append('=').append(path));
        command.append(" --pairs ").append(pairs).append(" --warmup ").append(warmup)
                .append(" --rounds ").append(rounds).append(" --seed ").append(seed)
                .append(only == null ? "" : " --only " + only)
                .append(out == null ? "" : " --out " + out);
        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of(command.toString()));
        result.put("seed", seed);
        result.put("pairs", pairs);
        result.put("warmupPairs", warmup);
        result.put("rounds", rounds);

        Map<String, Graph> loaded = new LinkedHashMap<>();
        for (Map.Entry<String, Path> graph : graphs.entrySet()) {
            loaded.put(graph.getKey(), Graph.load(graph.getValue()));
        }
        Map<String, int[][]> questions = samplePairs(loaded, warmup + pairs, seed);
        if (only != null) {
            return alone(result, loaded, questions);
        }
        List<Contender> contenders = new ArrayList<>();
        loaded.forEach((name, graph) -> {
            contenders.add(new Contender(name, "dijkstra", SearchRouter.dijkstra(graph),
                    questions.get(name), new long[rounds * pairs]));
            contenders.add(new Contender(name, "astar", SearchRouter.aStar(graph),
                    questions.get(name), new long[rounds * pairs]));
        });

        for (Contender c : contenders) {
            for (int i = 0; i < warmup; i++) {
                c.router.route(c.pairs[i][0], c.pairs[i][1]);
            }
        }
        // Each algorithm must give the same time for a pair on every graph.
        Map<String, int[]> firstAnswer = new HashMap<>();
        double[] seconds = new double[pairs];
        double[] meters = new double[pairs];
        Set<Integer> disagree = new HashSet<>();
        for (int round = 0; round < rounds; round++) {
            for (int i = 0; i < pairs; i++) {
                for (int k = 0; k < contenders.size(); k++) { // rotate, so no one always follows another
                    Contender c = contenders.get((i + k) % contenders.size());
                    int[] pair = c.pairs[warmup + i];
                    long start = System.nanoTime();
                    Router.Route route = c.router.route(pair[0], pair[1]).orElseThrow();
                    c.nanos[round * pairs + i] = System.nanoTime() - start;
                    int[] answers = firstAnswer.computeIfAbsent(c.algorithm, a -> {
                        int[] unset = new int[pairs];
                        Arrays.fill(unset, -1);
                        return unset;
                    });
                    if (answers[i] < 0) {
                        answers[i] = route.millis();
                    } else if (answers[i] != route.millis()) {
                        disagree.add(i);
                    }
                    if (c == contenders.get(0)) {
                        seconds[i] = route.millis() / 1e3;
                        meters[i] = route.meters();
                    }
                }
            }
        }

        result.put("pairsWhereGraphsDisagree", disagree.size());
        result.putObject("typicalRoute").put("medianMinutes", percentile(seconds, 0.5) / 60)
                .put("medianKilometers", percentile(meters, 0.5) / 1000);
        ObjectNode all = result.putObject("graphs");
        StringBuilder summary = new StringBuilder("median ms (Dijkstra, A*):");
        for (Map.Entry<String, Graph> graph : loaded.entrySet()) {
            Graph g = graph.getValue();
            ObjectNode entry = all.putObject(graph.getKey());
            entry.put("nodes", g.nodeCount());
            entry.put("edges", g.edgeCount());
            entry.put("fileBytes", Files.size(graphs.get(graph.getKey())));
            entry.put("sha256", Output.sha256(graphs.get(graph.getKey())));
            summary.append(' ').append(graph.getKey());
            for (Contender c : contenders) {
                if (c.graph.equals(graph.getKey())) {
                    double median = timings(entry.putObject(c.algorithm), c.nanos);
                    summary.append(String.format(" %.2f", median));
                }
            }
            SearchRouter.Margin margin = SearchRouter.aStar(g).margin();
            entry.putObject("estimate").put("smallestMarginMillis", margin.smallestMillis())
                    .put("edgesAtSmallestMargin", margin.edgesAtSmallest()).put("edgesChecked", margin.edges());
            if (g.geomLat.length > 0) {
                junctionOnlySnapping(entry.putObject("junctionOnlySnapping"), g);
            }
        }
        Output.emit(result, summary + " (" + pairs + " pairs, " + rounds + " rounds; graphs disagree on "
                + disagree.size() + ")", json, out);
        return disagree.isEmpty() ? 0 : 1;
    }

    /**
     * One router on one graph, after an untimed pass over every pair. The other graphs are loaded only
     * to choose the same pairs as a run of them all would.
     */
    private int alone(ObjectNode result, Map<String, Graph> loaded, Map<String, int[][]> questions)
            throws IOException {
        String[] parts = only.split(":", 2);
        Graph graph = loaded.get(parts[0]);
        if (graph == null || parts.length != 2) {
            throw new IllegalArgumentException("--only wants graph:algorithm, with a graph named by --graph");
        }
        SearchRouter router = switch (parts[1]) {
            case "dijkstra" -> SearchRouter.dijkstra(graph);
            case "astar-great-circle" -> SearchRouter.with(graph, SearchRouter.Estimate.GREAT_CIRCLE);
            case "astar-chord" -> SearchRouter.with(graph, SearchRouter.Estimate.CHORD);
            default -> throw new IllegalArgumentException("--only: unknown algorithm " + parts[1]);
        };
        int[][] asked = questions.get(parts[0]);
        loaded.clear();
        questions.clear();
        System.gc(); // drop the other graphs and what sampling left behind
        for (int[] pair : asked) {
            router.route(pair[0], pair[1]);
        }
        long[] nanos = new long[rounds * pairs];
        int[] millis = new int[pairs];
        for (int round = 0; round < rounds; round++) {
            for (int i = 0; i < pairs; i++) {
                int[] pair = asked[warmup + i];
                long start = System.nanoTime();
                Router.Route route = router.route(pair[0], pair[1]).orElseThrow();
                nanos[round * pairs + i] = System.nanoTime() - start;
                millis[i] = route.millis();
            }
        }
        result.put("only", only);
        result.put("graphSha256", Output.sha256(graphs.get(parts[0])));
        double median = timings(result, nanos);
        // Equal across runs means every one of them got the same travel time for every pair.
        result.put("answersHash", Arrays.hashCode(millis));
        Output.emit(result, String.format("%s median %.2f ms (%d pairs, %d rounds)", only, median, pairs, rounds),
                json, out);
        return 0;
    }

    /** The same node pairs as ids in each graph. Coordinates shared by two nodes are not used. */
    static Map<String, int[][]> samplePairs(Map<String, Graph> loaded, int count, long seed) {
        Map<String, Map<Long, Integer>> ids = new LinkedHashMap<>();
        loaded.forEach((name, g) -> {
            Map<Long, Integer> byPoint = new HashMap<>();
            for (int v = 0; v < g.nodeCount(); v++) {
                byPoint.merge(point(g.lat[v], g.lon[v]), v, (a, b) -> -1);
            }
            ids.put(name, byPoint);
        });
        Graph first = loaded.values().iterator().next();
        Map<String, int[][]> questions = new LinkedHashMap<>();
        loaded.keySet().forEach(name -> questions.put(name, new int[count][2]));
        Random random = new Random(seed);
        for (int i = 0; i < count; ) {
            int[] drawn = {random.nextInt(first.nodeCount()), random.nextInt(first.nodeCount())};
            boolean usable = true;
            for (int end : drawn) {
                long at = point(first.lat[end], first.lon[end]);
                usable &= ids.values().stream().allMatch(m -> m.getOrDefault(at, -1) >= 0);
            }
            if (!usable) {
                continue;
            }
            for (String name : loaded.keySet()) {
                for (int end = 0; end < 2; end++) {
                    questions.get(name)[i][end] =
                            ids.get(name).get(point(first.lat[drawn[end]], first.lon[drawn[end]]));
                }
            }
            i++;
        }
        return questions;
    }

    /** How far shape points are from a graph node: what snapping only to nodes would get wrong. */
    private static void junctionOnlySnapping(ObjectNode node, Graph g) {
        Snapper junctions = new Snapper(g.lat, g.lon);
        Set<Long> seen = new HashSet<>();
        int beyond100m = 0;
        int beyondLimit = 0;
        for (int i = 0; i < g.geomLat.length; i++) {
            if (seen.add(point(g.geomLat[i], g.geomLon[i]))) {
                var nearest = junctions.nearest(g.geomLat[i], g.geomLon[i]);
                beyondLimit += nearest.isEmpty() ? 1 : 0;
                beyond100m += nearest.isEmpty() || nearest.get().meters() > 100 ? 1 : 0;
            }
        }
        node.put("distinctShapePoints", seen.size());
        node.put("moreThan100mFromAnyNode", beyond100m);
        node.put("moreThan1kmFromAnyNode", beyondLimit);
    }

    private double timings(ObjectNode node, long[] nanos) {
        double[] millis = Arrays.stream(nanos).mapToDouble(n -> Math.round(n / 1e3) / 1e3).toArray();
        double median = percentile(millis, 0.5);
        node.put("medianMillis", median);
        node.put("p95Millis", percentile(millis, 0.95));
        node.put("maxMillis", percentile(millis, 1));
        ArrayNode perRound = node.putArray("roundMedianMillis");
        for (int round = 0; round < rounds; round++) {
            perRound.add(percentile(Arrays.copyOfRange(millis, round * pairs, (round + 1) * pairs), 0.5));
        }
        ArrayNode every = node.putArray("allMillis");
        Arrays.stream(millis).forEach(every::add);
        return median;
    }

    /** Nearest-rank percentile. */
    static double percentile(double[] values, double p) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return sorted[Math.max(0, (int) Math.ceil(p * sorted.length) - 1)];
    }

    private static long point(int lat, int lon) {
        return ((long) lat << 32) | (lon & 0xffffffffL);
    }
}
