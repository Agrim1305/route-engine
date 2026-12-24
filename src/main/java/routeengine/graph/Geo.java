package routeengine.graph;

public final class Geo {
    private static final double EARTH_RADIUS_M = 6_371_008.8;

    private Geo() {}

    /** Degrees as 1e-7 degrees. Every coordinate from outside comes through here or {@link #longitudeE7}. */
    public static int latitudeE7(double degrees) {
        return e7(degrees, 90, "latitude");
    }

    public static int longitudeE7(double degrees) {
        return e7(degrees, 180, "longitude");
    }

    /** Checks before the cast: an int holds only up to 214 degrees, and beyond that wraps round. */
    private static int e7(double degrees, int limit, String name) {
        if (!(Math.abs(degrees) <= limit)) { // true of NaN too
            throw new IllegalArgumentException(name + " " + degrees + " is not between -" + limit + " and " + limit);
        }
        return (int) Math.round(degrees * 1e7);
    }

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

    /** Writes the point on the unit sphere as x, y, z into {@code into}, starting at {@code at}. */
    public static void unitVector(int latE7, int lonE7, double[] into, int at) {
        double phi = StrictMath.toRadians(latE7 / 1e7);
        double lambda = StrictMath.toRadians(lonE7 / 1e7);
        into[at] = StrictMath.cos(phi) * StrictMath.cos(lambda);
        into[at + 1] = StrictMath.cos(phi) * StrictMath.sin(lambda);
        into[at + 2] = StrictMath.sin(phi);
    }

    /**
     * Metres along the straight line through the Earth between two unit vectors, shortened by one part
     * in a million so that rounding cannot carry it past {@link #meters}. A chord is never longer than
     * its arc.
     */
    public static double chordMeters(double[] a, int i, double[] b, int j) {
        double x = a[i] - b[j];
        double y = a[i + 1] - b[j + 1];
        double z = a[i + 2] - b[j + 2];
        return EARTH_RADIUS_M * (1 - 1e-6) * Math.sqrt(x * x + y * y + z * z);
    }
}
