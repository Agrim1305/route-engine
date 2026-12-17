package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class CliTest {
    @Test
    void buildsAGraphThenMeasuresItRecordingWhereTheNumbersCameFrom(@TempDir Path dir) throws Exception {
        Path edges = dir.resolve("edges.tsv");
        Files.writeString(edges, "route-engine-edges 1\nnodes 4\n"
                + "-349000000 1386000000\n-349010000 1386000000\n-349020000 1386000000\n"
                + "-349030000 1386000000\nedges 5\n0 1 50\n1 0 50\n1 2 50\n2 1 50\n2 3 50\n");
        Files.writeString(dir.resolve("edges.tsv.report.json"), "{\"snapshotDate\":\"then\"}");
        Path graph = dir.resolve("a.graph");
        Path build = dir.resolve("build.json");
        assertEquals(0, run("build-graph", "--edges", edges.toString(), "--out", graph.toString(),
                "--report", build.toString()));

        JsonNode report = new ObjectMapper().readTree(build.toFile());
        assertEquals("then", report.at("/dataPrep/snapshotDate").asText());
        assertEquals(1, report.at("/droppedNodes").asInt(), "node 3 is a one-way trap");
        assertEquals(2, report.at("/nodes").asInt(), "node 1 is merged away");
        for (String field : new String[] {"command", "date", "commit", "dirty", "machine", "jdk", "power"}) {
            assertFalse(report.at("/run/" + field).isMissingNode(), "run." + field);
        }

        Path stats = dir.resolve("stats.json");
        assertEquals(0, run("graph-stats", "--graph", "merged=" + graph, "--runs", "2",
                "--out", stats.toString()));
        JsonNode measured = new ObjectMapper().readTree(stats.toFile()).at("/graphs/merged");
        assertEquals(2, measured.at("/nodes").asInt());
        assertEquals(Files.size(graph), measured.at("/fileBytes").asLong());
        assertEquals(2, measured.at("/loadMillis/all").size());
    }

    private static int run(String... args) {
        return new CommandLine(new Main()).execute(args);
    }
}
