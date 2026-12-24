package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.Graph;
import routeengine.route.Place;
import routeengine.route.PlainDijkstra;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.SearchRouter;

/**
 * The check to run before releasing a change: A* must agree with Dijkstra exactly on seeded random
 * pairs of road points and on pairs along one edge, a separate simple Dijkstra must agree on some of
 * them, and a set of named routes must still take their recorded times: to the millisecond on the graph
 * file they were recorded on, within a tolerance on any other. The recorded times came from this engine,
 * so they detect change; they are not evidence that it is right.
 */
@Command(name = "verify", description = "Check A* against Dijkstra, and golden routes against their recorded times.")
final class Verify implements Callable<Integer> {
    @Option(names = "--graph", defaultValue = "data/adelaide.graph") Path graphFile;
    @Option(names = "--pairs", defaultValue = "1000",
            description = "Random pairs; a tenth as many again start and end on the same edge.") int pairs;
    @Option(names = "--seed", defaultValue = "1") long seed;
    @Option(names = "--golden", defaultValue = "golden/adelaide.json") Path goldenFile;
    @Option(names = "--record-golden", description = "Write current times into the golden file; check nothing.")
    boolean record;
    @Option(names = "--out", description = "Save the result as JSON.") Path out;
    @Option(names = "--json") boolean json;

    @Override
    public Integer call() throws IOException {
        if (pairs < 1 && !record) {
            throw new IllegalArgumentException("--pairs must be at least 1, not " + pairs);
        }
        ObjectNode golden = (ObjectNode) Output.JSON.readTree(goldenFile.toFile());
        if (golden.path("routes").isEmpty()) {
            throw new IllegalArgumentException(goldenFile + " lists no routes to check");
        }
        Graph graph = Graph.load(graphFile);
        String sha256 = Output.sha256(graphFile);
        RoadIndex index = new RoadIndex(graph);
        SearchRouter dijkstra = SearchRouter.dijkstra(graph);
        SearchRouter astar = SearchRouter.aStar(graph);
        if (record) {
            golden.put("graphSha256", sha256);
            return recordGolden(golden, index, dijkstra);
        }
        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of("pfx verify --graph " + graphFile + " --pairs " + pairs + " --seed " + seed
                + " --golden " + goldenFile + (out == null ? "" : " --out " + out)));
        result.put("graphSha256", sha256);
        result.put("seed", seed);
        result.put("pairs", pairs);

        Random random = new Random(seed);
        Place[][] drawn = randomPlaces(graph, index, random);
        Place[][] sameEdge = sameEdgePlaces(graph, index, random, (pairs + 9) / 10);
        result.put("sameEdgePairs", sameEdge.length);
        Place[][] all = Stream.of(drawn, sameEdge).flatMap(Arrays::stream).toArray(Place[][]::new);
        List<ObjectNode> failures = new ArrayList<>(differences(dijkstra, astar, all, seed));
        int mismatches = failures.size();
        result.put("mismatches", mismatches);
        // The routers share a loop, so a bug in it can give both the same wrong answer. The plain
        // Dijkstra is slow: it gets one random pair in twenty, and every pair along one edge.
        int[] chosen = IntStream.range(0, all.length).filter(i -> i % 20 == 0 || i >= pairs).toArray();
        List<ObjectNode> wrong = plainDifferences(graph, dijkstra, all, chosen, seed);
        failures.addAll(wrong);
        result.putObject("plainDijkstra").put("pairs", chosen.length).put("mismatches", wrong.size());
        boolean exact = sha256.equals(golden.path("graphSha256").asText());
        double tolerance = golden.get("tolerancePercent").asDouble();
        int goldenFailed = checkGolden(golden, exact, index, dijkstra, astar, failures);
        result.putObject("golden").put("file", goldenFile.toString()).put("routes", golden.get("routes").size())
                .put("failed", goldenFailed).put("exact", exact).put("tolerancePercent", exact ? 0 : tolerance);
        ObjectNode node = measureWork(result.putObject("work"), drawn, dijkstra, astar);
        String work = String.format(Locale.ROOT, "; A* examined %.0f%% fewer nodes (median pair)",
                node.get("medianFewerNodesPercent").asDouble());
        boolean passed = failures.isEmpty();
        result.put("passed", passed);
        result.putArray("failures").addAll(failures);
        Output.emit(result, "verify " + (passed ? "PASSED" : "FAILED") + ": " + pairs + " random pairs and "
                + sameEdge.length + " along one edge, " + mismatches + " differ; " + chosen.length
                + " checked by a separate Dijkstra, " + wrong.size() + " differ; " + golden.get("routes").size() + " golden routes, " + goldenFailed + " off ("
                + (exact ? "to the ms: recorded on this graph file"
                        : "within " + tolerance + "%: recorded on a different graph") + ")" + work,
                json, out);
        return passed ? 0 : 1;
    }

    /** Pairs of road points, shape points included, so that routes start and end mid-road too. */
    private Place[][] randomPlaces(Graph graph, RoadIndex index, Random random) {
        int points = graph.nodeCount() + graph.geomLat.length;
        Place[][] drawn = new Place[pairs][2];
        for (Place[] pair : drawn) {
            for (int end = 0; end < 2; end++) {
                int p = random.nextInt(points);
                int shape = p - graph.nodeCount();
                pair[end] = index.snap(shape < 0 ? graph.lat[p] : graph.geomLat[shape],
                        shape < 0 ? graph.lon[p] : graph.geomLon[shape]).orElseThrow();
            }
        }
        return drawn;
    }

    /**
     * Pairs of different points along one edge, in either order. These can be driven without passing a
     * node, which random pairs almost never are. None if no edge has two points along it.
     */
    static Place[][] sameEdgePlaces(Graph graph, RoadIndex index, Random random, int count) {
        int[] edges = IntStream.range(0, Math.max(0, graph.geomOffsets.length - 1))
                .filter(e -> graph.geomOffsets[e + 1] - graph.geomOffsets[e] >= 2).toArray();
        Place[][] drawn = new Place[edges.length == 0 ? 0 : count][2];
        for (Place[] pair : drawn) {
            int e = edges[random.nextInt(edges.length)];
            int points = graph.geomOffsets[e + 1] - graph.geomOffsets[e];
            int first = random.nextInt(points);
            int second = (first + 1 + random.nextInt(points - 1)) % points;
            for (int end = 0; end < 2; end++) {
                int p = graph.geomOffsets[e] + (end == 0 ? first : second);
                pair[end] = index.snap(graph.geomLat[p], graph.geomLon[p]).orElseThrow();
            }
        }
        return drawn;
    }

    /** Every pair on which the two routers give different travel times. -1 means no route. */
    static List<ObjectNode> differences(Router reference, Router candidate, Place[][] pairs, long seed) {
        List<ObjectNode> differences = new ArrayList<>();
        for (int i = 0; i < pairs.length; i++) {
            int expected = millis(reference.route(pairs[i][0], pairs[i][1]));
            int actual = millis(candidate.route(pairs[i][0], pairs[i][1]));
            if (expected != actual || expected < 0) {
                differences.add(failure("mismatch", pairs, i, seed)
                        .put("dijkstraMillis", expected).put("astarMillis", actual));
            }
        }
        return differences;
    }

    /** Every chosen pair on which the search differs from a Dijkstra that shares no code with it. */
    static List<ObjectNode> plainDifferences(Graph graph, Router search, Place[][] pairs, int[] chosen, long seed) {
        List<ObjectNode> differences = new ArrayList<>();
        for (int i : chosen) {
            int expected = PlainDijkstra.millis(graph, pairs[i][0], pairs[i][1]);
            int actual = millis(search.route(pairs[i][0], pairs[i][1]));
            if (expected != actual) {
                differences.add(failure("plainDijkstra", pairs, i, seed)
                        .put("plainDijkstraMillis", expected).put("dijkstraMillis", actual));
            }
        }
        return differences;
    }

    private static ObjectNode failure(String kind, Place[][] pairs, int i, long seed) {
        ObjectNode failure = Output.JSON.createObjectNode();
        failure.put("kind", kind).put("seed", seed).put("pair", i);
        failure.putArray("from").add(pairs[i][0].latE7() / 1e7).add(pairs[i][0].lonE7() / 1e7);
        failure.putArray("to").add(pairs[i][1].latE7() / 1e7).add(pairs[i][1].lonE7() / 1e7);
        return failure;
    }

    private static int millis(Optional<Router.Route> route) {
        return route.map(Router.Route::millis).orElse(-1);
    }

    private static int checkGolden(ObjectNode golden, boolean exact, RoadIndex index, Router dijkstra, Router astar,
                                   List<ObjectNode> failures) throws IOException {
        double tolerance = exact ? 0 : golden.get("tolerancePercent").asDouble();
        int failed = 0;
        for (JsonNode asked : golden.get("routes")) {
            ObjectNode failure = Output.JSON.createObjectNode().put("kind", "golden");
            failure.set("name", asked.get("name"));
            Optional<Place> from = RouteCommand.snap(index, asked, "from", failure);
            Optional<Place> to = RouteCommand.snap(index, asked, "to", failure);
            boolean ok = false;
            if (from.isPresent() && to.isPresent()) {
                int slow = millis(dijkstra.route(from.get(), to.get()));
                int fast = millis(astar.route(from.get(), to.get()));
                if (!asked.has("expectedSeconds")) {
                    failure.put("problem", "no expected time; record one with --record-golden");
                } else {
                    double expected = asked.get("expectedSeconds").asDouble();
                    failure.put("expectedSeconds", expected).put("tolerancePercent", tolerance);
                    long millis = Math.round(expected * 1e3);
                    double allowed = millis * tolerance / 100;
                    ok = slow >= 0 && fast >= 0 && Math.abs(slow - millis) <= allowed
                            && Math.abs(fast - millis) <= allowed;
                }
                failure.put("dijkstraSeconds", slow / 1e3).put("astarSeconds", fast / 1e3);
            }
            if (!ok) {
                failed++;
                failures.add(failure);
            }
        }
        return failed;
    }

    private static ObjectNode measureWork(ObjectNode node, Place[][] pairs, Router dijkstra, Router astar) {
        List<Double> saved = new ArrayList<>();
        long slow = 0;
        long fast = 0;
        long reopened = 0;
        for (Place[] pair : pairs) {
            Router.Work d = dijkstra.route(pair[0], pair[1]).orElseThrow().work();
            Router.Work a = astar.route(pair[0], pair[1]).orElseThrow().work();
            slow += d.expanded();
            fast += a.expanded();
            reopened += d.reopened() + a.reopened();
            if (d.expanded() > 0) {
                saved.add(100 * (1 - (double) a.expanded() / d.expanded()));
            }
        }
        double[] sorted = saved.stream().mapToDouble(Double::doubleValue).toArray();
        Arrays.sort(sorted);
        int n = sorted.length;
        node.put("medianFewerNodesPercent", n == 0 ? 0 : (sorted[(n - 1) / 2] + sorted[n / 2]) / 2);
        node.put("totalFewerNodesPercent", slow == 0 ? 0 : 100 * (1 - (double) fast / slow));
        node.put("dijkstraNodesExamined", slow).put("astarNodesExamined", fast).put("reopened", reopened);
        return node;
    }

    private int recordGolden(ObjectNode golden, RoadIndex index, Router dijkstra) throws IOException {
        for (JsonNode asked : golden.get("routes")) {
            ObjectNode problem = Output.JSON.createObjectNode();
            Optional<Place> from = RouteCommand.snap(index, asked, "from", problem);
            Optional<Place> to = RouteCommand.snap(index, asked, "to", problem);
            int millis = from.isPresent() && to.isPresent() ? millis(dijkstra.route(from.get(), to.get())) : -1;
            if (millis < 0) {
                throw new IOException("cannot route golden \"" + asked.get("name").asText() + "\": "
                        + problem.path("problem").asText("no route"));
            }
            ((ObjectNode) asked).put("expectedSeconds", millis / 1e3);
        }
        Files.writeString(goldenFile,
                Output.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(golden) + "\n");
        System.out.println("recorded " + golden.get("routes").size() + " expected times in " + goldenFile);
        return 0;
    }
}
