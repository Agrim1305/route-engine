package routeengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs scripts/summarise_isolated.py on hand-written runs whose answers can be worked out. */
class SummariseTest {
    /** Twenty pairs, so the slowest 5% is one pair: pair 0, under the old estimate. */
    private static void write(Path dir, String graph, String algorithm, double first, double rest, int answers)
            throws Exception {
        StringBuilder millis = new StringBuilder().append(first);
        for (int i = 1; i < 20; i++) {
            millis.append(',').append(rest);
        }
        Files.writeString(dir.resolve(graph + "-" + algorithm + "-1.json"), "{\"run\":{\"commit\":\"c\"},"
                + "\"pairs\":20,\"medianMillis\":" + rest + ",\"p95Millis\":" + first + ",\"answersHash\":" + answers
                + ",\"allMillis\":[" + millis + "]}");
    }

    private static Process summarise(Path dir) throws Exception {
        Process p = new ProcessBuilder("python3", "-I", "scripts/summarise_isolated.py", dir.toString())
                .redirectErrorStream(true).start();
        p.getInputStream().readAllBytes();
        p.waitFor();
        return p;
    }

    @Test
    void comparesBothAStarsWithEachOtherAndDijkstraAndRefusesDifferentAnswers(@TempDir Path dir) throws Exception {
        for (String graph : new String[] {"merged", "unmerged"}) {
            write(dir, graph, "dijkstra", 8, 4, 7);
            write(dir, graph, "astar-great-circle", 10, 2, 7);
            write(dir, graph, "astar-chord", 6, 1, 7);
        }
        assertEquals(0, summarise(dir).exitValue());
        JsonNode merged = new ObjectMapper().readTree(dir.resolve("summary.json").toFile()).at("/graphs/merged");
        assertEquals(50, merged.at("/aStarFasterPercent").asDouble(), 1e-9); // 2 ms to 1 ms
        assertEquals(50, merged.at("/aStarShareOfDijkstraPercent/before").asDouble(), 1e-9); // 2 of 4 ms
        assertEquals(25, merged.at("/aStarShareOfDijkstraPercent/after").asDouble(), 1e-9);
        // Of 20 timings the 99th percentile, by nearest rank as in query-bench, is the slowest.
        assertEquals(8, merged.at("/dijkstra/p99Millis").asDouble(), 1e-9);
        assertEquals(6, merged.at("/after/p99Millis").asDouble(), 1e-9);
        assertEquals(6, merged.at("/after/p99MillisByRun/0").asDouble(), 1e-9);
        assertEquals(10, merged.at("/oldAStarSlowest/medianMillis/before").asDouble(), 1e-9);
        assertEquals(1, merged.at("/oldAStarSlowest/pairsSlowerThanDijkstra/before").asInt());
        assertEquals(0, merged.at("/oldAStarSlowest/pairsSlowerThanDijkstra/after").asInt());

        write(dir, "unmerged", "astar-chord", 6, 1, 8);
        assertNotEquals(0, summarise(dir).exitValue());
    }
}
