package routeengine.graph;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class GeoTest {
    @Test
    void convertsDegreesUpToTheEdgesOfTheirRanges() {
        assertEquals(-349_285_000, Geo.latitudeE7(-34.9285));
        assertEquals(1_386_007_000, Geo.longitudeE7(138.6007));
        assertEquals(900_000_000, Geo.latitudeE7(90));
        assertEquals(-1_800_000_000, Geo.longitudeE7(-180));
    }

    @Test
    void refusesDegreesThatAreOutOfRangeOrNotFinite() {
        // The first of each used to wrap round to Victoria Square.
        for (double bad : new double[] {394.5682296, 90.0000001, -91, Double.NaN, Double.POSITIVE_INFINITY}) {
            Exception error = assertThrows(IllegalArgumentException.class, () -> Geo.latitudeE7(bad));
            assertTrue(error.getMessage().contains("latitude " + bad), error.getMessage());
        }
        for (double bad : new double[] {568.0974, 180.0000001, -181, Double.NaN, Double.NEGATIVE_INFINITY}) {
            Exception error = assertThrows(IllegalArgumentException.class, () -> Geo.longitudeE7(bad));
            assertTrue(error.getMessage().contains("longitude " + bad), error.getMessage());
        }
    }
}
