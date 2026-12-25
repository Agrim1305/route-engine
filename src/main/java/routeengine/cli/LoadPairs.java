package routeengine.cli;

import com.fasterxml.jackson.databind.node.ArrayNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.Graph;

/** Draws the load test's questions, as a file that {@code pfx route} can answer. */
@Command(name = "load-pairs", description = "Draw random pairs of junctions for load-test: a warm-up half, then the rest.")
final class LoadPairs implements Callable<Integer> {
    @Option(names = "--graph", defaultValue = "data/adelaide.graph") Path graphFile;
    @Option(names = "--pairs", defaultValue = "1000", description = "To measure; as many again are for warming up.")
    int pairs;
    @Option(names = "--seed", defaultValue = "1") long seed;
    @Option(names = "--out", required = true) Path out;

    @Override
    public Integer call() throws IOException {
        Main.atLeast(1, "--pairs", pairs);
        Graph graph = Graph.load(graphFile);
        int[][] drawn = QueryBench.samplePairs(new LinkedHashMap<>(Map.of("", graph)), 2 * pairs, seed).get("");
        ArrayNode routes = Output.JSON.createArrayNode();
        for (int i = 0; i < drawn.length; i++) {
            var route = routes.addObject().put("name", "seed " + seed + (i < pairs ? " warm-up " : " pair ") + i % pairs);
            route.putArray("from").add(graph.lat[drawn[i][0]] / 1e7).add(graph.lon[drawn[i][0]] / 1e7);
            route.putArray("to").add(graph.lat[drawn[i][1]] / 1e7).add(graph.lon[drawn[i][1]] / 1e7);
        }
        if (out.getParent() != null) {
            Files.createDirectories(out.getParent());
        }
        Output.JSON.writeValue(out.toFile(), routes);
        System.out.println(drawn.length + " pairs written to " + out);
        return 0;
    }
}
