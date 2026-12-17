package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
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
                + " goldenRoutesOff=" + result.at("/golden/failed").asInt());
        assertEquals(1, result.at("/seed").asInt());
        assertEquals(200, result.at("/pairs").asInt());
        assertEquals(0, result.at("/mismatches").asInt());
        assertTrue(result.at("/golden/routes").asInt() >= 5);
        assertEquals(0, result.at("/golden/failed").asInt());
        assertTrue(result.at("/passed").asBoolean());
        assertTrue(result.at("/work/astarNodesExamined").asLong() > 0);
        assertTrue(result.at("/work/medianFewerNodesPercent").asDouble() > 0, result.toString());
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
