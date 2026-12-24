package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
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

    @Test
    void timesBothRoutersOnTheSamePairsAndChecksTheGraphsAgree(@TempDir Path dir) throws Exception {
        String edges = "src/test/resources/fixture/cbd.edges.tsv";
        Path merged = dir.resolve("merged.graph");
        Path plain = dir.resolve("plain.graph");
        assertEquals(0, run("build-graph", "--edges", edges, "--out", merged.toString()));
        assertEquals(0, run("build-graph", "--edges", edges, "--no-merge", "--out", plain.toString()));

        Path out = dir.resolve("query.json");
        assertEquals(0, run("query-bench", "--graph", "merged=" + merged, "--graph", "unmerged=" + plain,
                "--pairs", "30", "--warmup", "5", "--rounds", "2", "--seed", "1", "--out", out.toString()));
        JsonNode result = new ObjectMapper().readTree(out.toFile());
        assertEquals(1, result.at("/seed").asInt());
        assertEquals(30, result.at("/pairs").asInt());
        assertEquals(0, result.at("/pairsWhereGraphsDisagree").asInt());
        for (String graph : new String[] {"merged", "unmerged"}) {
            for (String algorithm : new String[] {"dijkstra", "astar"}) {
                JsonNode timing = result.at("/graphs/" + graph + "/" + algorithm);
                assertEquals(60, timing.at("/allMillis").size(), "30 pairs, 2 rounds");
                assertEquals(2, timing.at("/roundMedianMillis").size());
                assertTrue(timing.at("/medianMillis").asDouble() > 0);
            }
            assertTrue(result.at("/graphs/" + graph + "/estimate/smallestMarginMillis").asInt(-1) >= 0);
        }
        assertTrue(result.at("/graphs/merged/junctionOnlySnapping/distinctShapePoints").asInt() > 100);
        assertTrue(result.at("/graphs/unmerged/junctionOnlySnapping").isMissingNode());

        // One configuration to a process: each times only itself and all must give the same times.
        Set<Integer> answers = new HashSet<>();
        for (String graph : new String[] {"merged", "unmerged"}) {
            for (String algorithm : new String[] {"dijkstra", "astar-great-circle", "astar-chord"}) {
                assertEquals(0, run("query-bench", "--graph", "merged=" + merged, "--graph", "unmerged=" + plain,
                        "--pairs", "30", "--warmup", "5", "--rounds", "2", "--only", graph + ":" + algorithm,
                        "--out", out.toString()));
                JsonNode alone = new ObjectMapper().readTree(out.toFile());
                assertEquals(graph + ":" + algorithm, alone.at("/only").asText());
                assertEquals(60, alone.at("/allMillis").size());
                assertTrue(alone.at("/graphs").isMissingNode());
                answers.add(alone.at("/answersHash").asInt());
            }
        }
        assertEquals(1, answers.size(), "every configuration answers the same pairs the same way");
        assertEquals(2, run("query-bench", "--graph", "merged=" + merged, "--only", "merged:fastest"));
    }

    @Test
    void routesEachPairInAFileAndFailsIfOneCannotBeSnapped(@TempDir Path dir) throws Exception {
        Path graph = dir.resolve("cbd.graph");
        assertEquals(0, run("build-graph", "--edges", "src/test/resources/fixture/cbd.edges.tsv",
                "--out", graph.toString()));
        Path routes = dir.resolve("routes.json");
        Files.writeString(routes, "[{\"name\": \"across town\", \"from\": [-34.9285, 138.6007], "
                + "\"to\": [-34.9060, 138.5940]}]");
        Path out = dir.resolve("out.json");
        assertEquals(0, run("route", "--graph", graph.toString(), "--file", routes.toString(),
                "--out", out.toString()));
        JsonNode route = new ObjectMapper().readTree(out.toFile()).at("/routes/0");
        assertEquals("across town", route.at("/name").asText());
        assertTrue(route.at("/seconds").asDouble() > 100 && route.at("/seconds").asDouble() < 1_000, route.toString());
        assertTrue(route.at("/meters").asDouble() > 2_000, route.toString());
        assertTrue(route.at("/fromSnappedMeters").asDouble() < 100, route.toString());

        Files.writeString(routes, "[{\"name\": \"out to sea\", \"from\": [-34.9, 138.0], "
                + "\"to\": [-34.9060, 138.5940]}]");
        assertEquals(1, run("route", "--graph", graph.toString(), "--file", routes.toString(),
                "--out", out.toString()));
        assertTrue(new ObjectMapper().readTree(out.toFile()).at("/routes/0/problem").asText()
                .contains("no mapped road point within"), Files.readString(out));
    }

    /** Exit 1 means a check failed; a command that could not run at all must not look like that. */
    @Test
    void aCommandThatCannotRunSaysWhyInOneLineAndExitsWithTwo(@TempDir Path dir) throws Exception {
        Path notAGraph = dir.resolve("old.graph");
        Files.writeString(notAGraph, "this is not a graph file, but it is long enough for a header");
        StringWriter errors = new StringWriter();
        CommandLine pfx = Main.commandLine().setErr(new PrintWriter(errors));
        assertEquals(2, pfx.execute("route", "--graph", notAGraph.toString(), "--file", "unused.json"));
        assertEquals(1, errors.toString().strip().lines().count(), errors.toString());
        assertTrue(errors.toString().contains("not a route-engine graph"), errors.toString());
    }

    @Test
    void refusesACoordinateThatIsNotOnEarth(@TempDir Path dir) throws Exception {
        Path graph = dir.resolve("cbd.graph");
        assertEquals(0, run("build-graph", "--edges", "src/test/resources/fixture/cbd.edges.tsv",
                "--out", graph.toString()));
        Path routes = dir.resolve("routes.json");
        Files.writeString(routes, "[{\"name\": \"wraps round\", \"from\": [394.5682296, 568.0974], "
                + "\"to\": [-34.9060, 138.5940]}]");
        String error = errorFrom("route", "--graph", graph.toString(), "--file", routes.toString());
        assertTrue(error.contains("\"from\" of \"wraps round\": latitude 394.5682296"), error);
    }

    @Test
    void saysWhatIsWrongWithTheInput(@TempDir Path dir) throws Exception {
        String graph = dir.resolve("cbd.graph").toString();
        assertEquals(0, run("build-graph", "--edges", "src/test/resources/fixture/cbd.edges.tsv", "--out", graph));
        String unnamed = "{\"from\": [-34.9285, 138.6007], \"to\": [-34.9060, 138.5940]}";
        String routes = Files.writeString(dir.resolve("routes.json"), "[" + unnamed + "]").toString();
        String golden = Files.writeString(dir.resolve("golden.json"),
                "{\"tolerancePercent\": 1, \"routes\": [" + unnamed + "]}").toString();
        String none = Files.writeString(dir.resolve("none.json"), "[]").toString();
        String noTolerance = Files.writeString(dir.resolve("tolerance.json"),
                "{\"routes\": [{\"name\": \"a\"}]}").toString();
        String gone = dir.resolve("gone").toString();

        assertSays("route 1 in " + routes + " has no name", "route", "--graph", graph, "--file", routes);
        assertSays("route 1 in " + golden + " has no name", "verify", "--graph", graph, "--golden", golden);
        assertSays(none + " lists no routes", "route", "--graph", graph, "--file", none);
        assertSays(none + " has no \"tolerancePercent\"", "verify", "--graph", graph, "--golden", none);
        assertSays(noTolerance + " has no \"tolerancePercent\"", "verify", "--graph", graph, "--golden", noTolerance);
        assertSays("no such file: " + gone, "route", "--graph", gone, "--file", routes);
        assertSays("no such file: " + gone, "route", "--graph", graph, "--file", gone);
        assertSays("no such file: " + gone, "build-graph", "--edges", gone);
        assertSays("--pairs must be at least 1, not -1", "verify", "--graph", graph, "--pairs", "-1");
        for (String command : new String[] {"query-bench", "astar-study"}) {
            assertSays("--pairs must be at least 1, not 0", command, "--graph", "g=" + graph, "--pairs", "0");
            assertSays("--rounds must be at least 1, not 0", command, "--graph", "g=" + graph, "--rounds", "0");
            assertSays("--warmup must be at least 0, not -1", command, "--graph", "g=" + graph, "--warmup", "-1");
        }
        assertSays("--runs must be at least 1, not 0", "graph-stats", "--graph", "g=" + graph, "--runs", "0");
    }

    private static void assertSays(String wanted, String... args) {
        String error = errorFrom(args);
        assertTrue(error.contains(wanted), "wanted \"" + wanted + "\", got " + error);
    }

    /** What a command that must exit with 2 says, which has to be one line. */
    private static String errorFrom(String... args) {
        StringWriter errors = new StringWriter();
        assertEquals(2, Main.commandLine().setErr(new PrintWriter(errors)).execute(args), errors.toString());
        assertEquals(1, errors.toString().strip().lines().count(), errors.toString());
        return errors.toString();
    }

    private static int run(String... args) {
        return Main.commandLine().execute(args);
    }
}
