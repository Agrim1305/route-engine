package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import routeengine.graph.EdgeList;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.graph.TestGraphs;
import routeengine.graph.TestRoads;

class RouterTest {
    private static List<Router> routers(Graph g) {
        return List.of(SearchRouter.dijkstra(g), SearchRouter.aStar(g));
    }

    @Test
    void takesTheFasterRoadNotTheShorterOne() {
        TestRoads roads = TestRoads.withNodes(0);
        int a = roads.node(-349_000_000, 1_386_000_000);
        int b = roads.node(-349_000_000, 1_386_100_000);
        int c = roads.node(-349_050_000, 1_386_050_000);
        roads.twoWay(a, b, 20).twoWay(a, c, 100).twoWay(c, b, 100);
        Graph g = GraphBuilder.build(roads.edgeList(), false).graph();

        int expected = (int) Math.ceil(Geo.meters(g.lat[a], g.lon[a], g.lat[c], g.lon[c]) * 36)
                + (int) Math.ceil(Geo.meters(g.lat[c], g.lon[c], g.lat[b], g.lon[b]) * 36);
        for (Router router : routers(g)) {
            Router.Route route = router.route(a, b).orElseThrow();
            assertArrayEquals(new int[] {a, c, b}, route.nodes());
            assertEquals(expected, route.millis());
            assertAddsUp(g, route, a, b);
        }
    }

    @Test
    void goesTheLongWayRoundAOneWayLoop() {
        TestRoads roads = TestRoads.withNodes(4);
        roads.oneWay(0, 1, 50).oneWay(1, 2, 50).oneWay(2, 3, 50).oneWay(3, 0, 50);
        Graph g = GraphBuilder.build(roads.edgeList(), false).graph();
        for (Router router : routers(g)) {
            assertArrayEquals(new int[] {1, 2, 3, 0}, router.route(1, 0).orElseThrow().nodes());
        }
    }

    @Test
    void startingAtTheGoalIsAnEmptyRoute() {
        for (Router router : routers(TestGraphs.deadEnd())) {
            Router.Route route = router.route(1, 1).orElseThrow();
            assertEquals(0, route.millis());
            assertEquals(0, route.meters());
            assertEquals(0, route.edges().length);
            assertEquals(0, route.nodesExpanded());
            assertArrayEquals(new int[] {1}, route.nodes());
        }
    }

    @Test
    void anUnreachableGoalHasNoRoute() {
        for (Router router : routers(TestGraphs.deadEnd())) {
            assertTrue(router.route(0, 1).isPresent());
            assertFalse(router.route(1, 0).isPresent());
        }
    }

    @Test
    void bothMatchAPlainDijkstraOnRandomNetworks() {
        for (int seed = 0; seed < 200; seed++) {
            EdgeList roads = TestRoads.randomGrid(new Random(seed)).edgeList();
            for (boolean merge : new boolean[] {false, true}) {
                assertMatchesPlainDijkstra(GraphBuilder.build(roads, merge).graph(), new Random(seed), 20, "seed " + seed);
            }
        }
    }

    @Test
    void bothMatchAPlainDijkstraOnTheCbdExtract() throws IOException {
        EdgeList roads = EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv"));
        for (boolean merge : new boolean[] {false, true}) {
            assertMatchesPlainDijkstra(GraphBuilder.build(roads, merge).graph(), new Random(7), 100, "cbd");
        }
    }

    @Test
    void theEstimateNeverExceedsAnEdgesCost() throws IOException {
        EdgeList roads = EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv"));
        for (boolean merge : new boolean[] {false, true}) {
            Graph g = GraphBuilder.build(roads, merge).graph();
            SearchRouter.Margin margin = SearchRouter.estimateMargin(g);
            assertEquals(g.edgeCount(), margin.edges());
            assertTrue(margin.smallestMillis() >= 0, "the estimate exceeds an edge's cost: " + margin);
        }
    }

    private static void assertMatchesPlainDijkstra(Graph g, Random random, int sources, String name) {
        List<Router> routers = routers(g);
        for (int i = 0; i < sources; i++) {
            int from = random.nextInt(g.nodeCount());
            long[] times = TestRoads.times(g, from);
            for (int j = 0; j < 10; j++) {
                int to = random.nextInt(g.nodeCount());
                for (Router router : routers) {
                    Router.Route route = router.route(from, to).orElseThrow();
                    assertEquals(times[to], route.millis(), name + " " + from + "->" + to);
                    assertAddsUp(g, route, from, to);
                }
            }
        }
    }

    /** The path is connected, runs from start to goal, and its parts sum to the totals. */
    private static void assertAddsUp(Graph g, Router.Route route, int from, int to) {
        assertEquals(route.edges().length + 1, route.nodes().length);
        assertEquals(from, route.nodes()[0]);
        assertEquals(to, route.nodes()[route.nodes().length - 1]);
        long millis = 0;
        double meters = 0;
        for (int i = 0; i < route.edges().length; i++) {
            int u = route.nodes()[i];
            int e = route.edges()[i];
            assertTrue(e >= g.offsets[u] && e < g.offsets[u + 1], "edge does not leave the node before it");
            assertEquals(route.nodes()[i + 1], g.targets[e]);
            millis += g.weights[e];
            int lat = g.lat[u];
            int lon = g.lon[u];
            int end = g.geomOffsets.length == 0 ? 0 : g.geomOffsets[e + 1];
            for (int p = g.geomOffsets.length == 0 ? 0 : g.geomOffsets[e]; p < end; p++) {
                meters += Geo.meters(lat, lon, g.geomLat[p], g.geomLon[p]);
                lat = g.geomLat[p];
                lon = g.geomLon[p];
            }
            meters += Geo.meters(lat, lon, g.lat[g.targets[e]], g.lon[g.targets[e]]);
        }
        assertEquals(millis, route.millis());
        assertEquals(meters, route.meters(), 1e-6);
    }
}
