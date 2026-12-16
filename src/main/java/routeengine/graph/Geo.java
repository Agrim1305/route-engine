package routeengine.graph;

public final class Geo {
    private static final double EARTH_RADIUS_M = 6_371_008.8;

    private Geo() {}

    /**
     * Straight-line (great-circle) distance in metres between two points given in 1e-7 degrees.
     * StrictMath, so that every machine gets the same edge weights and the same graph file.
     */
    public static double meters(int latA, int lonA, int latB, int lonB) {
        double phiA = StrictMath.toRadians(latA / 1e7);
        double phiB = StrictMath.toRadians(latB / 1e7);
        double sinLat = StrictMath.sin((phiB - phiA) / 2);
        double sinLon = StrictMath.sin(StrictMath.toRadians((lonB - lonA) / 1e7) / 2);
        double h = sinLat * sinLat + StrictMath.cos(phiA) * StrictMath.cos(phiB) * sinLon * sinLon;
        return 2 * EARTH_RADIUS_M * StrictMath.asin(StrictMath.sqrt(h));
    }
}
