package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import routeengine.graph.EdgeList;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;

/** The variants `pfx astar-study` compares. Its conclusions rest on these holding. */
class EstimateTest {
    private static Graph graph;

    @BeforeAll
    static void build() throws IOException {
        graph = GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true)
                .graph();
    }

    @Test
    void aStraightLineThroughTheEarthIsNeverLongerThanTheOneOverIt() {
        Random random = new Random(1);
        double[] a = new double[3];
        double[] b = new double[3];
        for (int i = 0; i < 100_000; i++) {
            int lat = -356_000_000 + random.nextInt(11_000_000);
            int lon = 1_384_000_000 + random.nextInt(7_000_000);
            int spread = i % 2 == 0 ? 200 : 9_000_000; // metres apart, or up to about 100 km
            int lat2 = lat + random.nextInt(spread) - spread / 2;
            int lon2 = lon + random.nextInt(spread) - spread / 2;
            Geo.unitVector(lat, lon, a, 0);
            Geo.unitVector(lat2, lon2, b, 0);
            double arc = Geo.meters(lat, lon, lat2, lon2);
            double chord = Geo.chordMeters(a, 0, b, 0);
            assertTrue(chord <= arc, () -> "chord " + chord + " over arc " + arc);
            assertTrue(chord >= arc * (1 - 3e-5) - 1e-3, () -> "chord " + chord + " far under arc " + arc);
        }
    }

    @Test
    void everyEstimateStaysAtOrBelowTheCostOfEveryEdge() {
        for (SearchRouter.Estimate estimate : new SearchRouter.Estimate[] {
                SearchRouter.Estimate.GREAT_CIRCLE, SearchRouter.Estimate.CHORD}) {
            SearchRouter.Margin margin = SearchRouter.with(graph, estimate).margin();
            assertEquals(graph.edgeCount(), margin.edges());
            assertTrue(margin.smallestMillis() >= 0, estimate + " " + margin);
        }
    }

    @Test
    void theControlsSearchExactlyLikeWhatTheyControlFor() {
        SearchRouter dijkstra = SearchRouter.dijkstra(graph);
        SearchRouter astar = SearchRouter.aStar(graph);
        SearchRouter discarded = SearchRouter.with(graph, SearchRouter.Estimate.DISCARDED);
        SearchRouter greatCircle = SearchRouter.with(graph, SearchRouter.Estimate.GREAT_CIRCLE);
        Random random = new Random(2);
        for (int i = 0; i < 200; i++) {
            Place from = Place.node(graph, random.nextInt(graph.nodeCount()), 0);
            Place to = Place.node(graph, random.nextInt(graph.nodeCount()), 0);
            Router.Route plain = dijkstra.route(from, to).orElseThrow();
            Router.Route estimated = astar.route(from, to).orElseThrow();
            assertEquals(plain.work(), discarded.route(from, to).orElseThrow().work());
            Router.Route supplied = SearchRouter.supplied(graph, astar.toGo(to.latE7(), to.lonE7())).route(from, to).orElseThrow();
            assertEquals(estimated.work(), supplied.work());
            assertArrayEquals(estimated.latE7(), supplied.latE7());
            assertEquals(plain.millis(), greatCircle.route(from, to).orElseThrow().millis());
        }
    }
}
