package routeengine.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.ref.Reference;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Parameters;
import routeengine.graph.Graph;

/** One load in this JVM. graph-stats starts a fresh JVM per sample and calls this. */
@Command(name = "load-once", hidden = true)
final class LoadOnce implements Callable<Integer> {
    @Parameters(index = "0") Path file;

    @Override
    public Integer call() throws IOException {
        MemoryMXBean memory = ManagementFactory.getMemoryMXBean();
        long start = System.nanoTime();
        Graph graph = Graph.load(file);
        long nanos = System.nanoTime() - start;
        long heap = liveHeap(memory);

        ObjectNode result = Output.JSON.createObjectNode();
        result.put("loadNanos", nanos);
        result.put("heapBytes", heap); // the whole JVM's live heap with the graph loaded
        result.put("maxHeapBytes", Runtime.getRuntime().maxMemory());
        result.put("gc", String.join(", ", ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(GarbageCollectorMXBean::getName).toList()));
        result.put("nodes", graph.nodeCount());
        result.put("edges", graph.edgeCount());
        result.put("shapePoints", graph.geomLat.length);
        Reference.reachabilityFence(graph);
        System.out.println(Output.JSON.writeValueAsString(result));
        return 0;
    }

    /**
     * Heap still in use after full collections. Five, because with SerialGC the reading after one
     * or two was about 2 MB higher than it settled at.
     */
    private static long liveHeap(MemoryMXBean memory) {
        for (int i = 0; i < 5; i++) {
            System.gc();
        }
        return memory.getHeapMemoryUsage().getUsed();
    }
}
