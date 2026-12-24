package routeengine.graph;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
    void rejectsANegativeWeight() throws IOException {
        assertRejected("negative weight", new int[] {0, 1, 2}, new int[] {9_000, -1}, new int[] {0, 0, 0});
    }

    @Test
    void rejectsOffsetsThatGoBackwards() throws IOException {
        assertRejected("offsets go backwards", new int[] {0, 3, 2}, new int[] {9_000, 9_000}, new int[] {0, 0, 0});
        assertRejected("geometry offsets go backwards", new int[] {0, 1, 2}, new int[] {9_000, 9_000},
                new int[] {0, 3, 2}, 100, 200);
    }

    @Test
    void rejectsShapePointTimesOutOfOrder() throws IOException {
        int[] offsets = {0, 1, 2};
        int[] weights = {9_000, 9_000};
        assertRejected("times out of order", offsets, weights, new int[] {0, 2, 2}, 200, 100);
        assertRejected("times out of order", offsets, weights, new int[] {0, 2, 2}, 200, 9_001);
        assertRejected("times out of order", offsets, weights, new int[] {0, 2, 2}, -1, 100);
    }

    /** Two nodes at one place, joined both ways, so that no other check can be what fails. */
    private void assertRejected(String problem, int[] offsets, int[] weights, int[] geomOffsets, int... geomMillis)
            throws IOException {
        Path file = dir.resolve("bad");
        int points = geomMillis.length;
        new Graph(new int[2], new int[2], offsets, new int[] {1, 0}, weights,
                points > 0 ? geomOffsets : new int[0], new int[points], new int[points], geomMillis, 50).write(file);
        IOException error = assertThrows(IOException.class, () -> Graph.load(file));
        assertTrue(error.getMessage().contains(problem), error.getMessage());
    }

    /** A crash part-way must leave the old file, so the old bytes may never be written over. */
    @Test
    void writingReplacesTheFileInOneStep() throws IOException {
        Path file = dir.resolve("g");
        GraphBuilder.build(GraphBuilderTest.threeArms().edgeList(), false).graph().write(file);
        byte[] old = Files.readAllBytes(file);
        Path link = Files.createLink(dir.resolve("old"), file); // the same file under a second name
        GraphBuilder.build(GraphBuilderTest.threeArms().edgeList(), true).graph().write(file);
        assertArrayEquals(old, Files.readAllBytes(link));
        assertEquals(4, Graph.load(file).nodeCount());
        try (var files = Files.list(dir)) {
            assertEquals(2, files.count(), "no temporary file is left behind");
        }
    }

    /** A top speed that is too low makes A*'s estimate too long, and so its routes wrong. */
    @Test
    void rejectsATopSpeedThatSomeRoadExceeds() throws IOException {
        // Whole roads at 60; then a fast first leg hidden inside a merged road that is slow overall.
        for (TestRoads roads : new TestRoads[] {TestRoads.withNodes(2).twoWay(0, 1, 60),
                TestRoads.withNodes(3).twoWay(0, 1, 60).twoWay(1, 2, 20)}) {
            Path file = dir.resolve("g");
            GraphBuilder.build(roads.edgeList(), true).graph().write(file);
            assertEquals(60, Graph.load(file).maxSpeedKmh);
            setTopSpeed(file, 55);
            IOException error = assertThrows(IOException.class, () -> Graph.load(file));
            assertTrue(error.getMessage().contains("faster than the top speed"), error.getMessage());
        }
    }

    @Test
    void rejectsATopSpeedThatIsNotAFiniteNumber() throws IOException {
        Path file = dir.resolve("g");
        GraphBuilder.build(GraphBuilderTest.threeArms().edgeList(), true).graph().write(file);
        for (double speed : new double[] {Double.POSITIVE_INFINITY, Double.NaN}) {
            setTopSpeed(file, speed);
            assertThrows(IOException.class, () -> Graph.load(file), "speed " + speed);
        }
    }

    private static void setTopSpeed(Path file, double kmh) throws IOException {
        byte[] bytes = Files.readAllBytes(file);
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putDouble(24, kmh); // the header's last field
        Files.write(file, bytes);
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
