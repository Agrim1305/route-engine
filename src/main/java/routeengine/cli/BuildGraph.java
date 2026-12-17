package routeengine.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.EdgeList;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;

@Command(name = "build-graph", description = "Turn the edge list into the binary graph.")
final class BuildGraph implements Callable<Integer> {
    @Option(names = "--edges", defaultValue = "data/adelaide.edges.tsv") Path edges;
    @Option(names = "--out", defaultValue = "data/adelaide.graph") Path out;
    @Option(names = "--no-merge", description = "Keep every shape point as a node.") boolean noMerge;
    @Option(names = "--report", description = "Save the result as JSON.") Path report;
    @Option(names = "--json") boolean json;

    @Override
    public Integer call() throws IOException {
        EdgeList roads = EdgeList.read(edges);
        GraphBuilder.Result built = GraphBuilder.build(roads, !noMerge);
        Graph graph = built.graph();
        graph.write(out);

        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of("pfx build-graph --edges " + edges + " --out " + out
                + (noMerge ? " --no-merge" : "") + (report == null ? "" : " --report " + report)));
        Path dataPrep = Path.of(edges + ".report.json");
        if (Files.exists(dataPrep)) {
            result.set("dataPrep", Output.JSON.readTree(dataPrep.toFile()));
        }
        result.put("merged", !noMerge);
        result.put("componentNodes", built.componentNodes());
        result.put("componentSegments", built.componentSegments());
        result.put("droppedNodes", roads.lat().length - built.componentNodes());
        result.put("droppedSegments", roads.from().length - built.componentSegments());
        result.put("nodes", graph.nodeCount());
        result.put("edges", graph.edgeCount());
        result.put("shapePoints", graph.geomLat.length);
        result.put("maxSpeedKmh", graph.maxSpeedKmh);
        result.put("sha256", Output.sha256(out));
        Output.emit(result, "built " + out + ": " + graph.nodeCount() + " nodes, " + graph.edgeCount()
                + " edges, " + Files.size(out) + " bytes", json, report);
        return 0;
    }
}
