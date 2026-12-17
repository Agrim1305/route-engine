package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

@Command(name = "graph-stats", description = "Measure size, load time and heap of graph files.")
final class GraphStats implements Callable<Integer> {
    @Option(names = "--graph", required = true, description = "name=path, repeatable.")
    LinkedHashMap<String, Path> graphs;
    @Option(names = "--runs", defaultValue = "10", description = "Fresh JVMs per graph.") int runs;
    @Option(names = "--out", description = "Save the result as JSON.") Path out;
    @Option(names = "--json") boolean json;

    @Override
    public Integer call() throws IOException, InterruptedException {
        ObjectNode result = Output.JSON.createObjectNode();
        StringBuilder command = new StringBuilder("pfx graph-stats");
        graphs.forEach((name, path) -> command.append(" --graph ").append(name).append('=').append(path));
        command.append(" --runs ").append(runs).append(out == null ? "" : " --out " + out);
        result.set("run", Stamp.of(command.toString()));
        result.put("runs", runs);
        result.put("seed", (String) null); // nothing here is random
        result.put("note", "each sample is a fresh JVM; the file is already in the OS page cache");

        Map<String, List<JsonNode>> samples = new LinkedHashMap<>();
        Map<String, String> hashes = new LinkedHashMap<>();
        for (Map.Entry<String, Path> graph : graphs.entrySet()) {
            hashes.put(graph.getKey(), Output.sha256(graph.getValue())); // also warms the page cache
            samples.put(graph.getKey(), new ArrayList<>());
        }
        for (int i = 0; i < runs; i++) { // interleaved, so drift affects both graphs alike
            for (Map.Entry<String, Path> graph : graphs.entrySet()) {
                samples.get(graph.getKey()).add(loadInFreshJvm(graph.getValue()));
            }
        }

        StringBuilder summary = new StringBuilder();
        ObjectNode all = result.putObject("graphs");
        for (Map.Entry<String, Path> graph : graphs.entrySet()) {
            List<JsonNode> loads = samples.get(graph.getKey());
            JsonNode first = loads.get(0);
            ObjectNode entry = all.putObject(graph.getKey());
            entry.put("file", graph.getValue().toString());
            entry.put("fileBytes", Files.size(graph.getValue()));
            entry.put("sha256", hashes.get(graph.getKey()));
            for (String field : new String[] {"nodes", "edges", "shapePoints", "maxHeapBytes", "gc"}) {
                entry.set(field, first.get(field));
            }
            summarise(entry.putObject("loadMillis"),
                    loads.stream().mapToDouble(s -> s.get("loadNanos").asLong() / 1e6).toArray());
            summarise(entry.putObject("heapBytes"),
                    loads.stream().mapToDouble(s -> s.get("heapAfterBytes").asLong()).toArray());
            summarise(entry.putObject("graphHeapBytes"), loads.stream()
                    .mapToDouble(s -> s.get("heapAfterBytes").asLong() - s.get("heapBeforeBytes").asLong())
                    .toArray());
            summary.append(String.format("%s: %d nodes, %d edges, %d bytes, median load %.1f ms; ",
                    graph.getKey(), first.get("nodes").asInt(), first.get("edges").asInt(),
                    Files.size(graph.getValue()), entry.at("/loadMillis/median").asDouble()));
        }
        Output.emit(result, summary + "(" + runs + " fresh JVMs each)", json, out);
        return 0;
    }

    private static void summarise(ObjectNode node, double[] values) {
        double[] sorted = values.clone();
        Arrays.sort(sorted);
        int n = sorted.length;
        node.put("median", (sorted[(n - 1) / 2] + sorted[n / 2]) / 2);
        node.put("min", sorted[0]);
        node.put("max", sorted[n - 1]);
        ArrayNode all = node.putArray("all");
        for (double value : values) {
            all.add(value);
        }
    }

    private static JsonNode loadInFreshJvm(Path graph) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"),
                Main.class.getName(), "load-once", graph.toString())
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (process.waitFor() != 0) {
            throw new IOException("load-once failed for " + graph);
        }
        return Output.JSON.readTree(out);
    }
}
