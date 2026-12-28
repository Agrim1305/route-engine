package routeengine.cli;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.BindException;
import java.net.InetSocketAddress;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.Graph;
import routeengine.route.RoadIndex;
import routeengine.route.SearchRouter;
import routeengine.service.RouteService;

@Command(name = "serve", description = "Answer route requests over HTTP until stopped.", showDefaultValues = true)
final class Serve implements Callable<Integer> {
    private static final int STOP_SECONDS = 10;

    @Option(names = "--graph", defaultValue = "data/adelaide.graph") Path graphFile;
    @Option(names = "--host", defaultValue = "127.0.0.1",
            description = "Address to listen on. There is no login or HTTPS: think before opening it up.")
    String host;
    @Option(names = "--port", defaultValue = "8080", description = "0 picks a free port.") int port;
    @Option(names = "--threads", defaultValue = "4", description = "Searches at once.") int threads;
    @Option(names = "--queue", defaultValue = "16", description = "Requests that may wait for a search.") int queue;
    @Option(names = "--public", paramLabel = "ORIGIN", description = "Answer only the web page at this origin, "
            + "such as http://localhost:8000: /route by POST with limits on how often, and no /metrics.")
    String page;

    @Override
    public Integer call() throws IOException, InterruptedException {
        Main.atLeast(1, "--threads", threads);
        Main.atLeast(1, "--queue", queue);
        if ((long) threads + queue >= RouteService.CONNECTIONS) {
            throw new IllegalArgumentException("--threads and --queue together must be under "
                    + RouteService.CONNECTIONS + ", the most connections the server keeps open");
        }
        if (page != null && !page.matches("https?://[a-z0-9.-]+(:\\d+)?")) {
            throw new IllegalArgumentException("--public must be an origin such as https://example.com, "
                    + "in lower case with nothing after the host, not " + page);
        }
        InetSocketAddress address = new InetSocketAddress(host, port);
        if (address.isUnresolved()) {
            throw new IllegalArgumentException("--host " + host + " is not an address of this computer");
        }

        Graph graph;
        RoadIndex index;
        try {
            graph = Graph.load(graphFile);
            if (graph.edgeCount() == 0) {
                throw new IOException(graphFile + ": the graph has no roads");
            }
            index = new RoadIndex(graph);
        } catch (IOException | RuntimeException e) {
            String problem = e instanceof NoSuchFileException ? "no such file: " + graphFile : e.getMessage();
            throw new IOException("will not start: " + problem + ". To build the graph: ./pfx build-graph", e);
        }
        RouteService service;
        try {
            service = new RouteService(index, Map.of("astar", SearchRouter.aStar(graph),
                    "dijkstra", SearchRouter.dijkstra(graph)), address, threads, queue, page, System.out);
        } catch (BindException e) {
            throw new IOException("cannot listen on " + host + " port " + port + ": " + e.getMessage(), e);
        }
        ObjectNode about = Output.JSON.createObjectNode();
        about.put("graph", graphFile.toString());
        about.put("graphSha256", Output.sha256(graphFile));
        about.put("public", page);
        about.put("nodes", graph.nodeCount());
        about.put("edges", graph.edgeCount());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                service.stop(STOP_SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }));
        service.start(about);
        Thread.currentThread().join(); // forever: Ctrl-C or kill ends the program through the hook above
        return 0;
    }
}
