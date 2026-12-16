package routeengine.graph;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Directed road segments as written by scripts/prepare_data.py. Coordinates are in 1e-7 degrees. */
public record EdgeList(int[] lat, int[] lon, int[] from, int[] to, int[] kmh) {
    public static EdgeList read(Path file) throws IOException {
        try (BufferedReader in = Files.newBufferedReader(file)) {
            expect(in.readLine(), "route-engine-edges 1", file);
            int n = count(in.readLine(), "nodes", file);
            int[] lat = new int[n];
            int[] lon = new int[n];
            for (int i = 0; i < n; i++) {
                int[] f = fields(in.readLine(), 2, file);
                lat[i] = f[0];
                lon[i] = f[1];
            }
            int m = count(in.readLine(), "edges", file);
            int[] from = new int[m];
            int[] to = new int[m];
            int[] kmh = new int[m];
            for (int i = 0; i < m; i++) {
                int[] f = fields(in.readLine(), 3, file);
                if (f[0] < 0 || f[0] >= n || f[1] < 0 || f[1] >= n || f[2] <= 0) {
                    throw new IOException(file + ": bad edge " + i);
                }
                from[i] = f[0];
                to[i] = f[1];
                kmh[i] = f[2];
            }
            return new EdgeList(lat, lon, from, to, kmh);
        }
    }

    private static void expect(String line, String wanted, Path file) throws IOException {
        if (!wanted.equals(line)) {
            throw new IOException(file + ": expected '" + wanted + "', got '" + line + "'");
        }
    }

    private static int count(String line, String name, Path file) throws IOException {
        if (line == null || !line.startsWith(name + " ")) {
            throw new IOException(file + ": expected '" + name + " <count>', got '" + line + "'");
        }
        return Integer.parseInt(line.substring(name.length() + 1));
    }

    private static int[] fields(String line, int wanted, Path file) throws IOException {
        String[] parts = line == null ? new String[0] : line.split(" ");
        if (parts.length != wanted) {
            throw new IOException(file + ": expected " + wanted + " numbers, got '" + line + "'");
        }
        int[] values = new int[wanted];
        for (int i = 0; i < wanted; i++) {
            values[i] = Integer.parseInt(parts[i]);
        }
        return values;
    }
}
