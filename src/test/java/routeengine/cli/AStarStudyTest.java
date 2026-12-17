package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import routeengine.graph.EdgeList;
import routeengine.graph.GraphBuilder;

class AStarStudyTest {
    @Test
    void comparesTheVariantsOnTheSamePairs(@TempDir Path dir) throws IOException {
        Path graph = dir.resolve("cbd.graph");
        GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true)
                .graph().write(graph);
        Path out = dir.resolve("study.json");
        assertEquals(0, Main.commandLine().execute("astar-study", "--graph", "cbd=" + graph, "--pairs", "20",
                "--warmup", "5", "--rounds", "2", "--profile-seconds", "1", "--out", out.toString()));
        JsonNode result = new ObjectMapper().readTree(out.toFile());
        assertEquals(20, result.at("/pairs").asInt());
        assertEquals(0, result.at("/pairsWhereTimesDiffer").asInt());
        assertEquals(0, result.at("/pairsWhereAstarExaminedMore").asInt());
        assertEquals(1, result.at("/groups/astarSlowest/pairs").asInt()); // 5% of 20
        for (String variant : new String[] {"dijkstra", "astar", "dijkstraComputing", "astarSupplied", "astarChord"}) {
            assertTrue(result.at("/groups/all/medianMillis/" + variant).asDouble() > 0, variant);
            assertTrue(result.at("/groups/typical/nanosPerNodeExamined/" + variant).asDouble() > 0, variant);
        }
        assertEquals(20, result.at("/perPair/nodesExaminedAstar").size());
        assertTrue(result.at("/profile/astar/samples").asInt() > 0, result.at("/profile").toString());
    }
}
