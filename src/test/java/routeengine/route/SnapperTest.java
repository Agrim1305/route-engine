package routeengine.route;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.Random;
import org.junit.jupiter.api.Test;
import routeengine.graph.Geo;

class SnapperTest {
    @Test
    void agreesWithCheckingEveryPoint() {
        Random random = new Random(1);
        for (int spread : new int[] {20_000, 400_000, 3_000_000}) { // crowded to sparse, 1e-7 degrees
            int[] lat = random.ints(300, -349_000_000, -349_000_000 + spread).toArray();
            int[] lon = random.ints(300, 1_386_000_000, 1_386_000_000 + spread).toArray();
            Snapper snapper = new Snapper(lat, lon);
            for (int i = 0; i < 500; i++) { // queries reach past the points on every side
                int qLat = -349_000_000 - 100_000 + random.nextInt(spread + 200_000);
                int qLon = 1_386_000_000 - 100_000 + random.nextInt(spread + 200_000);
                double nearest = Double.MAX_VALUE;
                for (int p = 0; p < lat.length; p++) {
                    nearest = Math.min(nearest, Geo.meters(qLat, qLon, lat[p], lon[p]));
                }
                var found = snapper.nearest(qLat, qLon);
                if (nearest > Snapper.LIMIT_METERS) {
                    assertFalse(found.isPresent(), "nothing within the limit, spread " + spread);
                } else {
                    var hit = found.orElseThrow();
                    assertEquals(nearest, hit.meters(), "spread " + spread);
                    assertEquals(nearest, Geo.meters(qLat, qLon, lat[hit.point()], lon[hit.point()]));
                }
            }
        }
    }

    @Test
    void findsNothingFarAwayOrWithNoPoints() {
        Snapper one = new Snapper(new int[] {-349_000_000}, new int[] {1_386_000_000});
        assertFalse(one.nearest(0, 0).isPresent());
        assertFalse(one.nearest(-900_000_000, -1_800_000_000).isPresent());
        assertEquals(0, one.nearest(-349_000_000, 1_386_000_000).orElseThrow().meters());
        assertFalse(new Snapper(new int[0], new int[0]).nearest(-349_000_000, 1_386_000_000).isPresent());
    }
}
