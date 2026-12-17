package routeengine.graph;

/** Graphs that {@link GraphBuilder} would never produce. */
public final class TestGraphs {
    private TestGraphs() {}

    /** Two nodes joined by a single one-way edge 0 to 1, so there is no way back. */
    public static Graph deadEnd() {
        return new Graph(new int[] {-349_000_000, -349_010_000}, new int[] {1_386_000_000, 1_386_000_000},
                new int[] {0, 1, 1}, new int[] {1}, new int[] {8_100}, new int[0], new int[0], new int[0], new int[0], 50);
    }
}
