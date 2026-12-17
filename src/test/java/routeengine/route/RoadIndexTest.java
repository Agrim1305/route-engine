package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import routeengine.graph.EdgeList;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.graph.TestRoads;

class RoadIndexTest {
    private final EdgeList roads = TestRoads.withNodes(3).twoWay(0, 1, 50).twoWay(1, 2, 50).edgeList();
    private final Graph merged = GraphBuilder.build(roads, true).graph();
    private final RoadIndex index = new RoadIndex(merged);

    @Test
    void snapsToAPointThatMergingRemovedAndSaysHowFarAwayItWas() {
        int lat = roads.lat()[1] + 500; // about 6 m north of the middle point
        int lon = roads.lon()[1];
        Place place = index.snap(lat, lon).orElseThrow();
        assertEquals(roads.lat()[1], place.latE7());
        assertEquals(roads.lon()[1], place.lonE7());
        assertEquals(Geo.meters(lat, lon, roads.lat()[1], roads.lon()[1]), place.metersAway());
        assertEquals(-1, place.node());
        assertEquals(2, place.edges().length, "one for each direction of the road");
    }

    @Test
    void findsNoPlaceMoreThanAKilometreFromEveryRoad() {
        assertFalse(index.snap(roads.lat()[0] + 100_000, roads.lon()[0]).isPresent());
    }
}
