package routeengine.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** The committed Adelaide CBD extract: real one-way streets, roundabouts and dead ends. */
class FixtureTest {
    static EdgeList roads;
    static Graph plain;
    static Graph merged;

    @BeforeAll
    static void build() throws IOException {
        roads = EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv"));
        plain = GraphBuilder.build(roads, false).graph();
        merged = GraphBuilder.build(roads, true).graph();
    }

    @Test
    void everyGraphEdgeIsARoadInTheExtractDrivenTheSameWay() {
        Set<String> allowed = new HashSet<>();
        for (int s = 0; s < roads.from().length; s++) {
            allowed.add(point(roads.lat(), roads.lon(), roads.from()[s])
                    + ">" + point(roads.lat(), roads.lon(), roads.to()[s]));
        }
        for (int u = 0; u < plain.nodeCount(); u++) {
            for (int e = plain.offsets[u]; e < plain.offsets[u + 1]; e++) {
                String edge = point(plain.lat, plain.lon, u) + ">" + point(plain.lat, plain.lon, plain.targets[e]);
                assertTrue(allowed.contains(edge), "no such road, or wrong way: " + edge);
            }
        }
    }

    @Test
    void mergingKeepsTravelTimesAndEveryNodeIsReachable() {
        assertTrue(merged.nodeCount() > 100 && merged.nodeCount() < plain.nodeCount());
        Map<String, Integer> plainId = new HashMap<>();
        for (int v = 0; v < plain.nodeCount(); v++) {
            plainId.put(point(plain.lat, plain.lon, v), v);
        }
        Random random = new Random(1);
        for (int i = 0; i < 25; i++) {
            int from = random.nextInt(merged.nodeCount());
            long[] fast = TestRoads.times(merged, from);
            long[] slow = TestRoads.times(plain, plainId.get(point(merged.lat, merged.lon, from)));
            for (int to = 0; to < merged.nodeCount(); to++) {
                assertTrue(fast[to] < Long.MAX_VALUE, "unreachable inside the connected component");
                assertEquals(slow[plainId.get(point(merged.lat, merged.lon, to))], fast[to], from + "->" + to);
            }
        }
    }

    private static String point(int[] lat, int[] lon, int node) {
        return lat[node] + "," + lon[node];
    }
}
