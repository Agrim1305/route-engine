package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import routeengine.graph.EdgeList;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.route.SearchRouter;

class AStarStudyTest {
    @Test
    void comparesTheVariantsOnTheSamePairs(@TempDir Path dir) throws IOException {
        Path graph = dir.resolve("cbd.graph");
        GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true)
                .graph().write(graph);
        Path out = dir.resolve("study.json");
        assertEquals(0, Main.commandLine().execute("astar-study", "--graph", "cbd=" + graph, "--pairs", "20",
                "--warmup", "5", "--rounds", "2", "--out", out.toString()));
        JsonNode result = new ObjectMapper().readTree(out.toFile());
        assertEquals(20, result.at("/pairs").asInt());
        assertEquals(0, result.at("/pairsWhereTimesDiffer").asInt());
        assertEquals(0, result.at("/pairsWhereAstarExaminedMore").asInt());
        assertEquals(1, result.at("/groups/astarSlowest/pairs").asInt()); // 5% of 20
        for (String variant : new String[] {"dijkstra", "astarGreatCircle", "dijkstraComputing", "astarSupplied", "astarChord"}) {
            assertTrue(result.at("/groups/all/medianMillis/" + variant).asDouble() > 0, variant);
            assertTrue(result.at("/groups/typical/nanosPerNodeExamined/" + variant).asDouble() > 0, variant);
        }
        assertEquals(20, result.at("/perPair/nodesExaminedAstarChord").size());
    }

    @Test
    void refusesToProfileWhenSamplesWouldBeBookedToTheWrongMethod(@TempDir Path dir) {
        // Surefire starts the JVM without the flags, so this is the unprotected case.
        assertEquals(2, Main.commandLine().execute("astar-study", "--graph", "none=" + dir.resolve("none.graph"),
                "--profile-seconds", "1"));
    }

    @Test
    void profileSamplesTheSearch() throws IOException {
        Graph graph = GraphBuilder.build(
                EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true).graph();
        ObjectNode node = new ObjectMapper().createObjectNode();
        AStarStudy.profile(node, SearchRouter.aStar(graph), new int[][] {{0, 1}, {2, 3}}, new int[] {0, 1}, 1);
        assertTrue(node.get("samples").asInt() > 0, node.toString());
    }
}
