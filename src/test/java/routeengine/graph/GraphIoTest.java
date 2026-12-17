package routeengine.graph;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GraphIoTest {
    @TempDir Path dir;

    @Test
    void writesAndLoadsBothKindsOfGraph() throws IOException {
        for (boolean merge : new boolean[] {false, true}) {
            Graph g = GraphBuilder.build(GraphBuilderTest.threeArms().edgeList(), merge).graph();
            Path file = dir.resolve("g" + merge);
            g.write(file);
            Graph loaded = Graph.load(file);
            assertArrayEquals(g.lat, loaded.lat);
            assertArrayEquals(g.lon, loaded.lon);
            assertArrayEquals(g.offsets, loaded.offsets);
            assertArrayEquals(g.targets, loaded.targets);
            assertArrayEquals(g.weights, loaded.weights);
            assertArrayEquals(g.geomOffsets, loaded.geomOffsets);
            assertArrayEquals(g.geomLat, loaded.geomLat);
            assertArrayEquals(g.geomLon, loaded.geomLon);
            assertArrayEquals(g.geomMillis, loaded.geomMillis);
            assertEquals(g.geomLat.length, g.geomMillis.length);
            assertEquals(merge, g.geomMillis.length > 0);
            assertEquals(60, loaded.maxSpeedKmh);
        }
    }

    /** graph-stats loads one of these to measure what the JVM uses with no graph at all. */
    @Test
    void anEmptyEdgeListBuildsAGraphThatLoads() throws IOException {
        Path edges = dir.resolve("empty.tsv");
        Files.writeString(edges, "route-engine-edges 1\nnodes 0\nedges 0\n");
        Path file = dir.resolve("empty");
        GraphBuilder.build(EdgeList.read(edges), true).graph().write(file);
        assertEquals(0, Graph.load(file).nodeCount());
    }

    @Test
    void rejectsAnEdgePointingAtNoNode() throws IOException {
        Path file = dir.resolve("dangling");
        new Graph(new int[] {0}, new int[] {0}, new int[] {0, 1}, new int[] {5}, new int[] {1},
                new int[0], new int[0], new int[0], new int[0], 50).write(file);
        IOException error = assertThrows(IOException.class, () -> Graph.load(file));
        assertTrue(error.getMessage().contains("target"), error.getMessage());
    }

    @Test
    void rejectsTruncatedAndForeignFiles() throws IOException {
        Path file = dir.resolve("g");
        GraphBuilder.build(GraphBuilderTest.threeArms().edgeList(), true).graph().write(file);
        byte[] bytes = Files.readAllBytes(file);
        Files.write(file, Arrays.copyOf(bytes, bytes.length - 4));
        assertThrows(IOException.class, () -> Graph.load(file));
        bytes[0]++;
        Files.write(file, bytes);
        assertThrows(IOException.class, () -> Graph.load(file));
    }

    @Test
    void readsTheEdgeListTheScriptWrites() throws IOException {
        Path file = dir.resolve("edges.tsv");
        Files.writeString(file, "route-engine-edges 1\nnodes 2\n-349000000 1386000000\n"
                + "-349009000 1386000000\nedges 1\n0 1 50\n");
        EdgeList roads = EdgeList.read(file);
        assertArrayEquals(new int[] {-349000000, -349009000}, roads.lat());
        assertArrayEquals(new int[] {0}, roads.from());
        assertArrayEquals(new int[] {1}, roads.to());
        assertArrayEquals(new int[] {50}, roads.kmh());

        Files.writeString(file, "route-engine-edges 1\nnodes 1\n0 0\nedges 1\n0 7 50\n");
        assertThrows(IOException.class, () -> EdgeList.read(file), "edge to a missing node");
    }
}
