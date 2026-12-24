package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import routeengine.graph.EdgeList;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.graph.TestGraphs;
import routeengine.graph.TestRoads;

class RouterTest {
    private static List<SearchRouter> routers(Graph g) {
        return List.of(SearchRouter.dijkstra(g), SearchRouter.aStar(g));
    }

    @Test
    void takesTheFasterRoadNotTheShorterOne() {
        TestRoads roads = TestRoads.withNodes(0);
        int a = roads.node(-349_000_000, 1_386_000_000);
        int b = roads.node(-349_000_000, 1_386_100_000);
        int c = roads.node(-349_050_000, 1_386_050_000);
        roads.twoWay(a, b, 20).twoWay(a, c, 100).twoWay(c, b, 100);
        EdgeList list = roads.edgeList();
        Graph g = GraphBuilder.build(list, false).graph();
        for (SearchRouter router : routers(g)) {
            Router.Route route = router.route(a, b).orElseThrow();
            assertPasses(list, route, a, c, b);
        }
    }

    @Test
    void goesTheLongWayRoundAOneWayLoop() {
        EdgeList list = TestRoads.withNodes(4)
                .oneWay(0, 1, 50).oneWay(1, 2, 50).oneWay(2, 3, 50).oneWay(3, 0, 50).edgeList();
        for (boolean merge : new boolean[] {false, true}) { // merged, the loop is one edge from 0 to 0
            Graph g = GraphBuilder.build(list, merge).graph();
            RoadIndex index = new RoadIndex(g);
            Place one = index.snap(list.lat()[1], list.lon()[1]).orElseThrow();
            Place two = index.snap(list.lat()[2], list.lon()[2]).orElseThrow();
            for (SearchRouter router : routers(g)) {
                assertPasses(list, router.route(one, two).orElseThrow(), 1, 2);
                assertPasses(list, router.route(two, one).orElseThrow(), 2, 3, 0, 1);
            }
        }
    }

    @Test
    void startingAtTheGoalIsAnEmptyRoute() {
        EdgeList list = TestRoads.withNodes(3).twoWay(0, 1, 50).twoWay(1, 2, 50).edgeList();
        Graph g = GraphBuilder.build(list, true).graph(); // point 1 is mid-road
        RoadIndex index = new RoadIndex(g);
        for (int point = 0; point < 3; point++) {
            Place place = index.snap(list.lat()[point], list.lon()[point]).orElseThrow();
            for (SearchRouter router : routers(g)) {
                Router.Route route = router.route(place, place).orElseThrow();
                assertEquals(0, route.millis());
                assertEquals(0, route.meters());
                // A mid-road point is reached from both ends of its road.
                assertEquals(new Router.Work(0, point == 1 ? 2 : 1, 0), route.work());
                assertPasses(list, route, point);
            }
        }
    }

    @Test
    void countsTheNodesItExaminedAndReached() {
        EdgeList list = TestRoads.withNodes(4).twoWay(0, 1, 50).twoWay(1, 2, 50).twoWay(2, 3, 50).edgeList();
        Graph g = GraphBuilder.build(list, false).graph();
        for (SearchRouter router : routers(g)) { // on a line both look at the same nodes
            // 0, 1 and 2 have their edges examined; 3, the goal, is reached but not examined.
            assertEquals(new Router.Work(3, 4, 0), router.route(0, 3).orElseThrow().work());
        }
    }

    @Test
    void anUnreachableGoalHasNoRoute() {
        for (SearchRouter router : routers(TestGraphs.deadEnd())) {
            assertTrue(router.route(0, 1).isPresent());
            assertFalse(router.route(1, 0).isPresent());
        }
        Graph g = TestGraphs.deadEnd();
        assertEquals(-1, PlainDijkstra.millis(g, Place.node(g, 1, 0), Place.node(g, 0, 0)));
    }

    @Test
    void matchesAPlainDijkstraBetweenAnyTwoPointsOnRandomNetworks() {
        for (int seed = 0; seed < 200; seed++) {
            EdgeList roads = TestRoads.randomGrid(new Random(seed)).edgeList();
            assertMatchesPlainDijkstra(roads, new Random(seed), 20, "seed " + seed);
        }
    }

    @Test
    void matchesAPlainDijkstraBetweenAnyTwoPointsOfTheCbdExtract() throws IOException {
        assertMatchesPlainDijkstra(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")),
                new Random(7), 100, "cbd");
    }

    /** Every edge's travel time, as whole ms, against the chord estimate from its start to its end. */
    @Test
    void theChordEstimateNeverExceedsAnyEdgesTravelTime() throws IOException {
        EdgeList roads = EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv"));
        for (boolean merge : new boolean[] {false, true}) {
            Graph g = GraphBuilder.build(roads, merge).graph();
            SearchRouter.Margin margin = SearchRouter.with(g, SearchRouter.Estimate.CHORD).margin();
            assertEquals(g.edgeCount(), margin.edges());
            assertTrue(margin.smallestMillis() >= 0, "the chord estimate exceeds an edge's cost: " + margin);
        }
    }

    /**
     * The unmerged graph has a node at every point, so a plain Dijkstra on it gives the right answer
     * for any pair; both graphs must agree with it, the merged one starting and ending mid-road.
     */
    private static void assertMatchesPlainDijkstra(EdgeList roads, Random random, int sources, String name) {
        Graph plain = GraphBuilder.build(roads, false).graph();
        Map<Long, Integer> shared = new HashMap<>(); // points that two nodes occupy are skipped
        for (int v = 0; v < plain.nodeCount(); v++) {
            shared.merge(point(plain.lat[v], plain.lon[v]), 1, Integer::sum);
        }
        for (boolean merge : new boolean[] {false, true}) {
            Graph g = GraphBuilder.build(roads, merge).graph();
            RoadIndex index = new RoadIndex(g);
            List<SearchRouter> routers = routers(g);
            Random draw = new Random(random.nextLong());
            for (int i = 0; i < sources; i++) {
                int from = draw.nextInt(plain.nodeCount());
                long[] times = TestRoads.times(plain, from);
                for (int j = 0; j < 10; j++) {
                    int to = draw.nextInt(plain.nodeCount());
                    if (shared.get(point(plain.lat[from], plain.lon[from])) > 1
                            || shared.get(point(plain.lat[to], plain.lon[to])) > 1) {
                        continue;
                    }
                    Place start = index.snap(plain.lat[from], plain.lon[from]).orElseThrow();
                    Place goal = index.snap(plain.lat[to], plain.lon[to]).orElseThrow();
                    String pair = name + (merge ? " merged " : " plain ") + from + "->" + to;
                    assertEquals(times[to], PlainDijkstra.millis(g, start, goal), pair);
                    for (SearchRouter router : routers) {
                        Router.Route route = router.route(start, goal).orElseThrow();
                        assertEquals(times[to], route.millis(), pair);
                        assertFollowsRoads(roads, route, pair);
                        assertEquals(plain.lat[from], route.latE7()[0], pair);
                        assertEquals(plain.lon[to], route.lonE7()[route.lonE7().length - 1], pair);
                    }
                }
            }
        }
    }

    private static final Map<EdgeList, Map<List<Long>, Integer>> SEGMENTS = new HashMap<>();

    /** Every step of the path is a road driven the right way, and the steps add up to the totals. */
    private static void assertFollowsRoads(EdgeList roads, Router.Route route, String name) {
        Map<List<Long>, Integer> millisOf = SEGMENTS.computeIfAbsent(roads, r -> {
            Map<List<Long>, Integer> segments = new HashMap<>();
            for (int s = 0; s < r.from().length; s++) {
                int a = r.from()[s];
                int b = r.to()[s];
                int millis = (int) Math.ceil(
                        Geo.meters(r.lat()[a], r.lon()[a], r.lat()[b], r.lon()[b]) * 3600 / r.kmh()[s]);
                segments.merge(List.of(point(r.lat()[a], r.lon()[a]), point(r.lat()[b], r.lon()[b])),
                        millis, Math::min);
            }
            return segments;
        });
        long millis = 0;
        double meters = 0;
        int[] lat = route.latE7();
        int[] lon = route.lonE7();
        for (int i = 1; i < lat.length; i++) {
            Integer step = millisOf.get(List.of(point(lat[i - 1], lon[i - 1]), point(lat[i], lon[i])));
            assertTrue(step != null, name + ": no road between points " + (i - 1) + " and " + i);
            millis += step;
            meters += Geo.meters(lat[i - 1], lon[i - 1], lat[i], lon[i]);
        }
        assertEquals(millis, route.millis(), name);
        assertEquals(meters, route.meters(), 1e-6, name);
    }

    private static void assertPasses(EdgeList roads, Router.Route route, int... points) {
        assertArrayEquals(java.util.Arrays.stream(points).map(p -> roads.lat()[p]).toArray(), route.latE7());
        assertArrayEquals(java.util.Arrays.stream(points).map(p -> roads.lon()[p]).toArray(), route.lonE7());
        assertFollowsRoads(roads, route, "path");
    }

    private static long point(int lat, int lon) {
        return ((long) lat << 32) | (lon & 0xffffffffL);
    }
}
