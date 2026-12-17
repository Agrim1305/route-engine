package routeengine.graph;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Road graph in compressed sparse row form. The edges leaving node v are
 * offsets[v] .. offsets[v + 1] - 1; edge e goes to targets[e] and takes weights[e] milliseconds.
 * Coordinates are in 1e-7 degrees. When chains were merged, the shape points between edge e's two
 * ends are geomLat/geomLon[geomOffsets[e] .. geomOffsets[e + 1] - 1]; otherwise geomOffsets is empty.
 * The arrays are shared, not copied: treat them as read-only.
 *
 * <p>File: little-endian; int magic, version, nodes, edges, shape points, 0; double max speed;
 * then the arrays above in declaration order.
 */
public final class Graph {
    private static final int MAGIC = 0x47524552; // "RERG" on disk
    private static final int VERSION = 1;
    private static final int HEADER_BYTES = 32;

    public final int[] lat, lon;
    public final int[] offsets, targets, weights;
    public final int[] geomOffsets, geomLat, geomLon;
    /** Fastest speed of any road segment in the graph, km/h. */
    public final double maxSpeedKmh;

    Graph(int[] lat, int[] lon, int[] offsets, int[] targets, int[] weights,
          int[] geomOffsets, int[] geomLat, int[] geomLon, double maxSpeedKmh) {
        this.lat = lat;
        this.lon = lon;
        this.offsets = offsets;
        this.targets = targets;
        this.weights = weights;
        this.geomOffsets = geomOffsets;
        this.geomLat = geomLat;
        this.geomLon = geomLon;
        this.maxSpeedKmh = maxSpeedKmh;
    }

    public int nodeCount() {
        return lat.length;
    }

    public int edgeCount() {
        return targets.length;
    }

    /** Length of edge e, which leaves node u, along its shape points. */
    public double edgeMeters(int u, int e) {
        double meters = 0;
        int fromLat = lat[u];
        int fromLon = lon[u];
        int end = geomOffsets.length == 0 ? 0 : geomOffsets[e + 1];
        for (int p = geomOffsets.length == 0 ? 0 : geomOffsets[e]; p < end; p++) {
            meters += Geo.meters(fromLat, fromLon, geomLat[p], geomLon[p]);
            fromLat = geomLat[p];
            fromLon = geomLon[p];
        }
        return meters + Geo.meters(fromLat, fromLon, lat[targets[e]], lon[targets[e]]);
    }

    public void write(Path file) throws IOException {
        int[][] arrays = {lat, lon, offsets, targets, weights, geomOffsets, geomLat, geomLon};
        long size = HEADER_BYTES;
        for (int[] a : arrays) {
            size += 4L * a.length;
        }
        ByteBuffer out = ByteBuffer.allocate(Math.toIntExact(size)).order(ByteOrder.LITTLE_ENDIAN);
        out.putInt(MAGIC).putInt(VERSION).putInt(nodeCount()).putInt(edgeCount())
                .putInt(geomLat.length).putInt(0).putDouble(maxSpeedKmh);
        for (int[] a : arrays) {
            out.asIntBuffer().put(a);
            out.position(out.position() + 4 * a.length);
        }
        out.flip();
        try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            while (out.hasRemaining()) {
                channel.write(out);
            }
        }
    }

    public static Graph load(Path file) throws IOException {
        try (FileChannel channel = FileChannel.open(file)) {
            long size = channel.size();
            require(size >= HEADER_BYTES, file, "shorter than a header");
            ByteBuffer in = channel.map(FileChannel.MapMode.READ_ONLY, 0, size).order(ByteOrder.LITTLE_ENDIAN);
            require(in.getInt() == MAGIC, file, "not a route-engine graph");
            require(in.getInt() == VERSION, file, "unsupported version");
            int n = in.getInt();
            int m = in.getInt();
            int g = in.getInt();
            in.getInt();
            double maxSpeed = in.getDouble();
            require(n >= 0 && m >= 0 && g >= 0, file, "negative count");
            int geomIndex = g > 0 ? m + 1 : 0;
            long expected = HEADER_BYTES + 4L * (2L * n + (n + 1) + 2L * m + geomIndex + 2L * g);
            require(size == expected, file, "size " + size + " does not match the header, expected " + expected);

            IntBuffer ints = in.asIntBuffer();
            Graph graph = new Graph(next(ints, n), next(ints, n), next(ints, n + 1), next(ints, m),
                    next(ints, m), next(ints, geomIndex), next(ints, g), next(ints, g), maxSpeed);
            graph.check(file);
            return graph;
        }
    }

    private static int[] next(IntBuffer in, int length) {
        int[] array = new int[length];
        in.get(array);
        return array;
    }

    /** Every offset and target must point inside the arrays: no dangling edges. */
    private void check(Path file) throws IOException {
        checkOffsets(offsets, edgeCount(), file, "offsets");
        if (geomOffsets.length > 0) {
            checkOffsets(geomOffsets, geomLat.length, file, "geometry offsets");
        }
        for (int e = 0; e < targets.length; e++) {
            require(targets[e] >= 0 && targets[e] < nodeCount(), file, "edge " + e + " has no target node");
            require(weights[e] >= 0, file, "edge " + e + " has a negative weight");
        }
        require(targets.length == 0 || maxSpeedKmh > 0, file, "no maximum speed");
    }

    private static void checkOffsets(int[] offsets, int end, Path file, String name) throws IOException {
        require(offsets[0] == 0 && offsets[offsets.length - 1] == end, file, name + " do not span the data");
        for (int i = 1; i < offsets.length; i++) {
            require(offsets[i - 1] <= offsets[i], file, name + " go backwards at " + i);
        }
    }

    private static void require(boolean ok, Path file, String problem) throws IOException {
        if (!ok) {
            throw new IOException(file + ": " + problem);
        }
    }
}
