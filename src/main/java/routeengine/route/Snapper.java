package routeengine.route;

import java.util.Arrays;
import java.util.Optional;
import routeengine.graph.Geo;

/**
 * Finds the point nearest a coordinate, within {@link #LIMIT_METERS}. Points are bucketed into a grid
 * of cells about 275 m across; a query looks at rings of cells around its own until no unseen point
 * could be closer. Coordinates are in 1e-7 degrees.
 */
public final class Snapper {
    public static final double LIMIT_METERS = 1_000;
    private static final int LAT_CELL = 25_000;
    private static final int LON_CELL = 30_000;
    private static final double METERS_PER_UNIT = 0.0111; // of latitude, rounded down

    public record Hit(int point, double meters) {}

    private final int[] lat, lon;
    private final int minLat, minLon, rows, columns;
    private final int[] start; // the points in cell c are ids[start[c] .. start[c + 1] - 1]
    private final int[] ids;

    public Snapper(int[] lat, int[] lon) {
        this.lat = lat;
        this.lon = lon;
        this.minLat = Arrays.stream(lat).min().orElse(0);
        this.minLon = Arrays.stream(lon).min().orElse(0);
        this.rows = lat.length == 0 ? 0 : (Arrays.stream(lat).max().getAsInt() - minLat) / LAT_CELL + 1;
        this.columns = lon.length == 0 ? 0 : (Arrays.stream(lon).max().getAsInt() - minLon) / LON_CELL + 1;
        this.start = new int[Math.multiplyExact(rows, columns) + 1];
        this.ids = new int[lat.length];
        for (int p = 0; p < lat.length; p++) {
            start[cell(p) + 1]++;
        }
        for (int c = 0; c + 1 < start.length; c++) {
            start[c + 1] += start[c];
        }
        int[] next = start.clone();
        for (int p = 0; p < lat.length; p++) {
            ids[next[cell(p)]++] = p;
        }
    }

    private int cell(int p) {
        return (lat[p] - minLat) / LAT_CELL * columns + (lon[p] - minLon) / LON_CELL;
    }

    public Optional<Hit> nearest(int latE7, int lonE7) {
        // Too far north or south of every point. This also keeps the query near the data's latitude:
        // near a pole a cell has almost no width and the ring search below would never end.
        long reach = (long) (LIMIT_METERS / METERS_PER_UNIT);
        if (rows == 0 || latE7 < minLat - reach || latE7 > (long) minLat + (long) rows * LAT_CELL + reach) {
            return Optional.empty();
        }
        long row = Math.floorDiv((long) latE7 - minLat, LAT_CELL);
        long column = Math.floorDiv((long) lonE7 - minLon, LON_CELL);
        // The shorter side of a cell here: unseen points are at least this far per ring.
        double side = METERS_PER_UNIT * Math.min(LAT_CELL, LON_CELL * Math.cos(Math.toRadians(latE7 / 1e7)));
        int best = -1;
        double bestMeters = Double.MAX_VALUE;
        for (int ring = 0; ; ring++) {
            for (long i = Math.max(0, row - ring); i <= Math.min(rows - 1, row + ring); i++) {
                for (long j = Math.max(0, column - ring); j <= Math.min(columns - 1, column + ring); j++) {
                    if (Math.abs(i - row) != ring && Math.abs(j - column) != ring) {
                        continue; // inside the ring, already seen
                    }
                    int cell = (int) (i * columns + j);
                    for (int k = start[cell]; k < start[cell + 1]; k++) {
                        double meters = Geo.meters(latE7, lonE7, lat[ids[k]], lon[ids[k]]);
                        if (meters < bestMeters) {
                            bestMeters = meters;
                            best = ids[k];
                        }
                    }
                }
            }
            if (bestMeters <= ring * side || ring * side > LIMIT_METERS) {
                break;
            }
        }
        return bestMeters <= LIMIT_METERS ? Optional.of(new Hit(best, bestMeters)) : Optional.empty();
    }
}
