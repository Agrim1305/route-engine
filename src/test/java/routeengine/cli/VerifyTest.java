package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import routeengine.graph.EdgeList;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.route.Place;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.SearchRouter;

class VerifyTest {
    private static final String FIXTURE_GOLDEN = "src/test/resources/fixture/golden.json";
    @TempDir static Path shared;
    static Path graph;

    @BeforeAll
    static void build() throws IOException {
        graph = shared.resolve("cbd.graph");
        GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true)
                .graph().write(graph);
    }

    @Test
    void passesOnTheFixtureWithItsGoldenRoutes(@TempDir Path dir) throws IOException {
        Path out = dir.resolve("verify.json");
        int exit = verify("--golden", FIXTURE_GOLDEN, "--pairs", "200", "--out", out.toString());
        JsonNode result = read(out);
        // planted-bugs.json records this message, to show which of the two checks caught a bug.
        assertEquals(0, exit, () -> "mismatches=" + result.at("/mismatches").asInt()
                + " plainDijkstraDiffers=" + result.at("/plainDijkstra/mismatches").asInt()
                + " goldenRoutesOff=" + result.at("/golden/failed").asInt());
        assertEquals(1, result.at("/seed").asInt());
        assertEquals(200, result.at("/pairs").asInt());
        assertEquals(0, result.at("/mismatches").asInt());
        assertTrue(result.at("/golden/routes").asInt() >= 5);
        assertEquals(0, result.at("/golden/failed").asInt());
        assertTrue(result.at("/passed").asBoolean());
        assertTrue(result.at("/work/astarNodesExamined").asLong() > 0);
        assertTrue(result.at("/work/medianFewerNodesPercent").asDouble() > 0, result.toString());
        assertEquals(20, result.at("/sameEdgePairs").asInt());
        assertEquals(30, result.at("/plainDijkstra/pairs").asInt(), "10 of the 200 and all 20 on one edge");
        // Also shows that this machine built the same graph file, byte for byte, as the one recorded.
        assertTrue(result.at("/golden/exact").asBoolean(), result.toString());
    }

    @Test
    void refusesToPassHavingCheckedNothing(@TempDir Path dir) throws IOException {
        Path empty = dir.resolve("empty.json");
        Files.writeString(empty, "{\"tolerancePercent\": 1, \"routes\": []}");
        assertEquals(2, verify("--golden", FIXTURE_GOLDEN, "--pairs", "0"));
        assertEquals(2, verify("--golden", FIXTURE_GOLDEN, "--pairs", "-1"));
        assertEquals(2, verify("--golden", empty.toString(), "--pairs", "5"));
    }

    /** One millisecond off is a failure on the graph the times came from, and allowed on another. */
    @Test
    void goldenTimesMustBeExactOnTheGraphTheyWereRecordedOn(@TempDir Path dir) throws IOException {
        Path golden = dir.resolve("golden.json");
        Path out = dir.resolve("verify.json");
        Files.copy(Path.of(FIXTURE_GOLDEN), golden);
        assertEquals(0, verify("--golden", golden.toString(), "--record-golden"));
        ObjectNode recorded = (ObjectNode) read(golden);
        assertEquals(Output.sha256(graph), recorded.at("/graphSha256").asText());

        ObjectNode first = (ObjectNode) recorded.at("/routes/0");
        first.put("expectedSeconds", first.get("expectedSeconds").asDouble() + 0.001);
        Files.writeString(golden, recorded.toString());
        assertEquals(1, verify("--golden", golden.toString(), "--pairs", "5", "--out", out.toString()));
        assertTrue(read(out).at("/golden/exact").asBoolean());
        assertEquals(1, read(out).at("/golden/failed").asInt());

        recorded.put("graphSha256", "another graph");
        Files.writeString(golden, recorded.toString());
        PrintStream console = System.out;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setOut(new PrintStream(printed, true));
        try {
            assertEquals(0, verify("--golden", golden.toString(), "--pairs", "5", "--out", out.toString()));
        } finally {
            System.setOut(console);
        }
        assertFalse(read(out).at("/golden/exact").asBoolean());
        assertTrue(printed.toString().contains("within 1.0%: recorded on a different graph"), printed.toString());
    }

    @Test
    void drawsPairsThatStartAndEndOnOneEdge() throws IOException {
        Graph g = Graph.load(graph);
        Place[][] pairs = Verify.sameEdgePlaces(g, new RoadIndex(g), new Random(1), 200);
        assertEquals(200, pairs.length);
        for (Place[] pair : pairs) {
            assertTrue(Arrays.stream(pair[0].edges()).anyMatch(e -> Arrays.stream(pair[1].edges()).anyMatch(f -> e == f)));
            assertTrue(pair[0].latE7() != pair[1].latE7() || pair[0].lonE7() != pair[1].lonE7());
        }
        Graph plain = GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), false)
                .graph();
        assertEquals(0, Verify.sameEdgePlaces(plain, new RoadIndex(plain), new Random(1), 200).length,
                "no edge has points along it");
    }

    @Test
    void failsAndShowsBothTimesWhenAGoldenRouteIsOff(@TempDir Path dir) throws IOException {
        Path golden = dir.resolve("golden.json");
        Files.writeString(golden, """
                {"tolerancePercent": 1, "routes": [
                  {"name": "wrong on purpose", "from": [-34.9285, 138.6007], "to": [-34.9060, 138.5940],
                   "expectedSeconds": 10},
                  {"name": "never recorded", "from": [-34.9285, 138.6007], "to": [-34.9060, 138.5940]}
                ]}
                """);
        Path out = dir.resolve("verify.json");
        assertEquals(1, verify("--golden", golden.toString(), "--pairs", "5", "--out", out.toString()));
        JsonNode result = read(out);
        assertEquals(2, result.at("/golden/failed").asInt());
        assertEquals("wrong on purpose", result.at("/failures/0/name").asText());
        assertEquals(10, result.at("/failures/0/expectedSeconds").asDouble());
        assertTrue(result.at("/failures/0/dijkstraSeconds").asDouble() > 100, result.toString());
        assertTrue(result.at("/failures/0/astarSeconds").asDouble() > 100, result.toString());
        assertTrue(result.at("/failures/1/problem").asText().contains("no expected time"), result.toString());
    }

    @Test
    void recordsExpectedTimesThatItThenAccepts(@TempDir Path dir) throws IOException {
        Path golden = dir.resolve("golden.json");
        Files.writeString(golden, "{\"tolerancePercent\": 1, \"routes\": [{\"name\": \"a\", "
                + "\"from\": [-34.9285, 138.6007], \"to\": [-34.9060, 138.5940]}]}");
        assertEquals(0, verify("--golden", golden.toString(), "--record-golden"));
        assertTrue(read(golden).at("/routes/0/expectedSeconds").asDouble() > 100);
        assertEquals(0, verify("--golden", golden.toString(), "--pairs", "5"));
    }

    @Test
    void reportsEveryPairWhereTheTwoRoutersDisagree() throws IOException {
        Graph g = Graph.load(graph);
        RoadIndex index = new RoadIndex(g);
        Place a = index.snap(-349_285_000, 1_386_007_000).orElseThrow();
        Place b = index.snap(-349_060_000, 1_385_940_000).orElseThrow();
        Router right = SearchRouter.dijkstra(g);
        Router offByOne = (from, to) -> from.equals(a)
                ? right.route(from, to).map(r -> new Router.Route(
                        r.millis() + 1, r.meters(), r.work(), r.latE7(), r.lonE7()))
                : right.route(from, to);
        Router lost = (from, to) -> Optional.empty();

        var differences = Verify.differences(right, offByOne, new Place[][] {{b, a}, {a, b}}, 42);
        assertEquals(1, differences.size());
        JsonNode failure = differences.get(0);
        assertEquals("mismatch", failure.at("/kind").asText());
        assertEquals(42, failure.at("/seed").asInt());
        assertEquals(1, failure.at("/pair").asInt());
        assertEquals(failure.at("/dijkstraMillis").asInt() + 1, failure.at("/astarMillis").asInt());
        assertEquals(a.latE7() / 1e7, failure.at("/from/0").asDouble());

        assertEquals(-1, Verify.differences(right, lost, new Place[][] {{a, b}}, 1).get(0).at("/astarMillis").asInt());
    }

    private static int verify(String... args) {
        String[] all = new String[args.length + 3];
        all[0] = "verify";
        all[1] = "--graph";
        all[2] = graph.toString();
        System.arraycopy(args, 0, all, 3, args.length);
        return Main.commandLine().execute(all);
    }

    private static JsonNode read(Path file) throws IOException {
        return new ObjectMapper().readTree(file.toFile());
    }
}
