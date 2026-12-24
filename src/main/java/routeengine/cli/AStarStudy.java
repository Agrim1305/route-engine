package routeengine.cli;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.IntToDoubleFunction;
import java.util.stream.IntStream;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.route.Router;
import routeengine.route.SearchRouter;

/**
 * Where A*'s time goes. The same pairs are timed under Dijkstra, A* as shipped (chord estimate), A*
 * with the great-circle estimate it replaced, and two controls that separate the estimate's
 * arithmetic from the search it guides. "A*'s slowest" pairs are the replaced A*'s slowest, so that
 * before and after are compared on the pairs that raised the question.
 */
@Command(name = "astar-study", description = "Measure where A*'s time goes compared with Dijkstra's.")
final class AStarStudy implements Callable<Integer> {
    private static final String[] VARIANTS =
            {"dijkstra", "astarGreatCircle", "dijkstraComputing", "astarSupplied", "astarChord"};
    private static final int DIJKSTRA = 0, GREAT_CIRCLE = 1, COMPUTING = 2, SUPPLIED = 3, CHORD = 4;
    /**
     * Without these a recording started from inside the program books samples to whatever the
     * compiler merged into a method: it once showed Dijkstra computing estimates.
     */
    private static final List<String> PROFILE_FLAGS = List.of("-XX:+UnlockDiagnosticVMOptions",
            "-XX:+DebugNonSafepoints", "-XX:CompileCommand=dontinline,routeengine/route/SearchRouter.estimate");

    @Option(names = "--graph", required = true,
            description = "name=path, repeatable. The first is studied; the rest only limit the sample, "
                    + "as in query-bench.")
    LinkedHashMap<String, Path> graphs;
    @Option(names = "--pairs", defaultValue = "1000") int pairs;
    @Option(names = "--warmup", defaultValue = "200") int warmup;
    @Option(names = "--rounds", defaultValue = "10", description = "Timings per pair; the median is used.")
    int rounds;
    @Option(names = "--seed", defaultValue = "1") long seed;
    @Option(names = "--profile-seconds", defaultValue = "0",
            description = "Also profile A*'s slowest pairs for this long per variant. Needs extra JVM "
                    + "flags, and timings from such a run are not comparable.") int profileSeconds;
    @Option(names = "--out") Path out;
    @Option(names = "--json") boolean json;

    /** What is known about each pair; the times are medians over the rounds, in ms. */
    private static final class Measured {
        final double[][] millis;
        final Router.Work[][] work;
        final double[] estimateShare, detour, speedShare;

        Measured(int pairs) {
            millis = new double[VARIANTS.length][pairs];
            work = new Router.Work[VARIANTS.length][pairs];
            estimateShare = new double[pairs];
            detour = new double[pairs];
            speedShare = new double[pairs];
        }
    }

    @Override
    public Integer call() throws IOException {
        Main.atLeast(1, "--pairs", pairs);
        Main.atLeast(1, "--rounds", rounds);
        Main.atLeast(0, "--warmup", warmup);
        if (profileSeconds > 0
                && !ManagementFactory.getRuntimeMXBean().getInputArguments().containsAll(PROFILE_FLAGS)) {
            throw new IllegalStateException("to profile, set JDK_JAVA_OPTIONS=\""
                    + String.join(" ", PROFILE_FLAGS) + "\"");
        }
        StringBuilder command = new StringBuilder("pfx astar-study");
        graphs.forEach((name, path) -> command.append(" --graph ").append(name).append('=').append(path));
        command.append(" --pairs ").append(pairs).append(" --warmup ").append(warmup).append(" --rounds ")
                .append(rounds).append(" --seed ").append(seed).append(" --profile-seconds ")
                .append(profileSeconds).append(out == null ? "" : " --out " + out);
        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of(command.toString()));
        result.put("seed", seed).put("pairs", pairs).put("rounds", rounds);

        Map<String, Graph> loaded = new LinkedHashMap<>();
        for (Map.Entry<String, Path> graph : graphs.entrySet()) {
            loaded.put(graph.getKey(), Graph.load(graph.getValue()));
        }
        Graph graph = loaded.values().iterator().next();
        result.put("graphSha256", Output.sha256(graphs.values().iterator().next()));
        int[][] all = QueryBench.samplePairs(loaded, warmup + pairs, seed).values().iterator().next();
        int[][] asked = Arrays.copyOfRange(all, warmup, all.length);

        SearchRouter[] routers = new SearchRouter[VARIANTS.length];
        routers[DIJKSTRA] = SearchRouter.dijkstra(graph);
        routers[GREAT_CIRCLE] = SearchRouter.with(graph, SearchRouter.Estimate.GREAT_CIRCLE);
        routers[COMPUTING] = SearchRouter.with(graph, SearchRouter.Estimate.DISCARDED);
        routers[CHORD] = SearchRouter.aStar(graph);
        for (int i = 0; i < warmup; i++) {
            routers[SUPPLIED] = supplied(graph, routers[CHORD], all[i][1]);
            for (SearchRouter router : routers) {
                router.route(all[i][0], all[i][1]);
            }
        }

        Measured measured = new Measured(pairs);
        double[][][] timed = new double[VARIANTS.length][pairs][rounds];
        boolean[] differ = new boolean[pairs];
        for (int round = 0; round < rounds; round++) {
            for (int i = 0; i < pairs; i++) {
                int from = asked[i][0];
                int to = asked[i][1];
                int[] toGo = routers[CHORD].toGo(graph.lat[to], graph.lon[to]); // not timed
                routers[SUPPLIED] = SearchRouter.supplied(graph, toGo);
                Router.Route[] routes = new Router.Route[VARIANTS.length];
                for (int k = 0; k < VARIANTS.length; k++) { // rotate, so no one always follows another
                    int variant = (i + round + k) % VARIANTS.length;
                    long start = System.nanoTime();
                    routes[variant] = routers[variant].route(from, to).orElseThrow();
                    timed[variant][i][round] = (System.nanoTime() - start) / 1e6;
                }
                for (int variant = 0; variant < VARIANTS.length; variant++) {
                    differ[i] |= routes[variant].millis() != routes[DIJKSTRA].millis();
                    measured.work[variant][i] = routes[variant].work();
                }
                if (round == 0) {
                    Router.Route route = routes[DIJKSTRA];
                    double line = Geo.meters(graph.lat[from], graph.lon[from], graph.lat[to], graph.lon[to]);
                    measured.estimateShare[i] = (double) toGo[from] / Math.max(1, route.millis());
                    measured.detour[i] = route.meters() / Math.max(1, line);
                    measured.speedShare[i] =
                            route.meters() * 3600 / Math.max(1, route.millis()) / graph.maxSpeedKmh;
                }
            }
        }
        for (int variant = 0; variant < VARIANTS.length; variant++) {
            for (int i = 0; i < pairs; i++) {
                measured.millis[variant][i] = median(timed[variant][i]);
            }
        }

        int[] everyPair = IntStream.range(0, pairs).toArray();
        int[] byDijkstra = sortedBy(everyPair, i -> measured.millis[DIJKSTRA][i]);
        int tail = Math.max(1, (int) Math.ceil(pairs * 0.05));
        int[] astarSlowest = Arrays.copyOfRange(
                sortedBy(everyPair, i -> measured.millis[GREAT_CIRCLE][i]), pairs - tail, pairs);

        result.put("pairsWhereTimesDiffer", (int) IntStream.range(0, pairs).filter(i -> differ[i]).count());
        result.put("pairsWhereAstarExaminedMore", (int) IntStream.range(0, pairs)
                .filter(i -> Math.max(measured.work[GREAT_CIRCLE][i].expanded(), measured.work[CHORD][i].expanded())
                        > measured.work[DIJKSTRA][i].expanded())
                .count());
        SearchRouter.Margin margin = routers[CHORD].margin();
        result.putObject("chordEstimate").put("smallestMarginMillis", margin.smallestMillis())
                .put("edgesAtSmallestMargin", margin.edgesAtSmallest()).put("edgesChecked", margin.edges());
        ObjectNode groups = result.putObject("groups");
        group(groups.putObject("all"), everyPair, measured);
        group(groups.putObject("typical"),
                Arrays.copyOfRange(byDijkstra, pairs * 45 / 100, Math.max(pairs * 55 / 100, pairs * 45 / 100 + 1)),
                measured);
        group(groups.putObject("dijkstraSlowest"), Arrays.copyOfRange(byDijkstra, pairs - tail, pairs), measured);
        group(groups.putObject("astarSlowest"), astarSlowest, measured);

        if (profileSeconds > 0) {
            ObjectNode profile = result.putObject("profile");
            for (int variant : new int[] {DIJKSTRA, GREAT_CIRCLE, CHORD}) {
                profile(profile.putObject(VARIANTS[variant]), routers[variant], asked, astarSlowest, profileSeconds);
            }
        }
        perPair(result.putObject("perPair"), measured);

        ObjectNode slow = (ObjectNode) groups.get("astarSlowest");
        Output.emit(result, String.format(java.util.Locale.ROOT,
                "great-circle A*'s slowest %d pairs, median ms: Dijkstra %.2f, great-circle A* %.2f, A* %.2f, "
                        + "A* with supplied estimates %.2f; A* slower than Dijkstra on %d of them",
                tail, slow.at("/medianMillis/dijkstra").asDouble(),
                slow.at("/medianMillis/astarGreatCircle").asDouble(), slow.at("/medianMillis/astarChord").asDouble(),
                slow.at("/medianMillis/astarSupplied").asDouble(),
                slow.get("pairsWhereAstarChordSlower").asInt()), json, out);
        return result.get("pairsWhereTimesDiffer").asInt() == 0 ? 0 : 1;
    }

    private static SearchRouter supplied(Graph graph, SearchRouter astar, int to) {
        return SearchRouter.supplied(graph, astar.toGo(graph.lat[to], graph.lon[to]));
    }

    private static void group(ObjectNode node, int[] members, Measured measured) {
        node.put("pairs", members.length);
        ObjectNode medians = node.putObject("medianMillis");
        ObjectNode p95s = node.putObject("p95Millis");
        ObjectNode perNode = node.putObject("nanosPerNodeExamined");
        ObjectNode examined = node.putObject("meanNodesExamined");
        ObjectNode reached = node.putObject("meanNodesReached");
        for (int variant = 0; variant < VARIANTS.length; variant++) {
            double[] millis = values(members, i -> 0);
            double nodes = 0;
            double touched = 0;
            for (int k = 0; k < members.length; k++) {
                millis[k] = measured.millis[variant][members[k]];
                nodes += measured.work[variant][members[k]].expanded();
                touched += measured.work[variant][members[k]].reached();
            }
            medians.put(VARIANTS[variant], median(millis));
            p95s.put(VARIANTS[variant], QueryBench.percentile(millis, 0.95));
            perNode.put(VARIANTS[variant], Arrays.stream(millis).sum() * 1e6 / Math.max(1, nodes));
            examined.put(VARIANTS[variant], nodes / members.length);
            reached.put(VARIANTS[variant], touched / members.length);
        }
        for (int astar : new int[] {GREAT_CIRCLE, CHORD}) {
            String name = astar == CHORD ? "AstarChord" : "AstarGreatCircle";
            node.put("pairsWhere" + name + "Slower", (int) Arrays.stream(members)
                    .filter(i -> measured.millis[astar][i] > measured.millis[DIJKSTRA][i]).count());
            node.put("medianFewerNodesPercent" + name, median(values(members, i -> 100 * (1
                    - (double) measured.work[astar][i].expanded()
                            / Math.max(1, measured.work[DIJKSTRA][i].expanded())))));
        }
        node.put("medianEstimateShareOfTrueTime", median(values(members, i -> measured.estimateShare[i])));
        node.put("medianRouteLengthOverStraightLine", median(values(members, i -> measured.detour[i])));
        node.put("medianSpeedShareOfTopSpeed", median(values(members, i -> measured.speedShare[i])));
    }

    /** Samples which method is running while one variant answers A*'s slowest pairs over and over. */
    static void profile(ObjectNode node, SearchRouter router, int[][] asked, int[] members, int seconds)
            throws IOException {
        Path file = Files.createTempFile("astar-study", ".jfr");
        try (Recording recording = new Recording()) {
            recording.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(1));
            recording.start();
            long until = System.nanoTime() + seconds * 1_000_000_000L;
            while (System.nanoTime() < until) {
                for (int i : members) {
                    router.route(asked[i][0], asked[i][1]);
                }
            }
            recording.stop();
            recording.dump(file);
            Map<String, Integer> methods = new LinkedHashMap<>();
            Map<String, Integer> areas = new LinkedHashMap<>();
            for (String area : new String[] {"estimate", "queue", "searchLoop", "other"}) {
                areas.put(area, 0);
            }
            int samples = 0;
            for (RecordedEvent event : RecordingFile.readAllEvents(file)) {
                if (event.getThread("sampledThread").getJavaThreadId() != Thread.currentThread().threadId()
                        || event.getStackTrace() == null) {
                    continue;
                }
                var method = event.getStackTrace().getFrames().get(0).getMethod();
                String type = method.getType().getName();
                String name = type.substring(type.lastIndexOf('.') + 1) + "." + method.getName();
                samples++;
                methods.merge(name, 1, Integer::sum);
                areas.merge(area(name), 1, Integer::sum);
            }
            int total = Math.max(1, samples);
            node.put("samples", samples);
            ObjectNode share = node.putObject("percentByArea");
            areas.forEach((area, count) -> share.put(area, 100.0 * count / total));
            ArrayNode top = node.putArray("topMethods");
            methods.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(8)
                    .forEach(e -> top.addObject().put("method", e.getKey()).put("percent", 100.0 * e.getValue() / total));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static String area(String method) {
        if (method.startsWith("Geo.") || method.startsWith("StrictMath.") || method.startsWith("FdLibm")
                || method.startsWith("Math.") || method.equals("SearchRouter.estimate")
                || method.equals("SearchRouter.millisAtTopSpeed")) {
            return "estimate";
        }
        if (method.startsWith("LongHeap.")) {
            return "queue";
        }
        return method.startsWith("SearchRouter.") ? "searchLoop" : "other";
    }

    private static void perPair(ObjectNode node, Measured measured) {
        for (int variant = 0; variant < VARIANTS.length; variant++) {
            ArrayNode millis = node.putArray("millis_" + VARIANTS[variant]);
            Arrays.stream(measured.millis[variant]).forEach(m -> millis.add(Math.round(m * 1e3) / 1e3));
        }
        ArrayNode dijkstra = node.putArray("nodesExaminedDijkstra");
        ArrayNode greatCircle = node.putArray("nodesExaminedAstarGreatCircle");
        ArrayNode chord = node.putArray("nodesExaminedAstarChord");
        for (int i = 0; i < measured.detour.length; i++) {
            dijkstra.add(measured.work[DIJKSTRA][i].expanded());
            greatCircle.add(measured.work[GREAT_CIRCLE][i].expanded());
            chord.add(measured.work[CHORD][i].expanded());
        }
    }

    private static int[] sortedBy(int[] members, IntToDoubleFunction key) {
        List<Integer> boxed = new ArrayList<>(Arrays.stream(members).boxed().toList());
        boxed.sort(Comparator.comparingDouble(key::applyAsDouble));
        return boxed.stream().mapToInt(Integer::intValue).toArray();
    }

    private static double[] values(int[] members, IntToDoubleFunction of) {
        return Arrays.stream(members).mapToDouble(of::applyAsDouble).toArray();
    }

    private static double median(double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        return (sorted[(sorted.length - 1) / 2] + sorted[sorted.length / 2]) / 2;
    }
}
