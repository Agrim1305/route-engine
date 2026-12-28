package routeengine.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.InstantSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.regex.Pattern;
import java.util.zip.GZIPOutputStream;
import routeengine.graph.Geo;
import routeengine.route.Place;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.Snapper;

/**
 * Answers GET /route, /health and /metrics. Snapping and searching run on a small pool with a limited
 * queue; everything else runs on the HTTP threads, so a full pool cannot hold up /health.
 *
 * <p>In public mode it serves one web page and nobody else's: /route is a POST with the coordinates in
 * its body, where a host's request log does not keep them, /metrics is closed, and {@link Limits} apply.
 */
public final class RouteService {
    /** Open connections allowed. Past this the JDK's server closes new ones without a reply. */
    public static final int CONNECTIONS = 200;
    private static final int BODY_BYTES = 1024; // the most a public request may send
    private static final int GZIP_BYTES = 1000; // smaller replies fit in one packet as they are
    private static final int CLIENT_SECONDS = 10; // to send a request, and again to be answered
    private static final String DEFAULT_ALGORITHM = "astar";
    private static final Set<String> PARAMETERS = Set.of("from", "to", "algorithm", "path");
    private static final Pattern DECIMAL = Pattern.compile("-?\\d{1,20}(\\.\\d{1,20})?");
    private static final ObjectMapper JSON = new ObjectMapper();

    private final RoadIndex index;
    private final Map<String, Router> routers;
    private final PrintStream log;
    private final String page; // in public mode, the only origin that may ask; otherwise null
    private final Limits limits; // in public mode
    private final HttpServer server;
    private final ThreadPoolExecutor searchPool;
    private final ExecutorService httpThreads = Executors.newCachedThreadPool();

    private final AtomicLong requestNumbers = new AtomicLong();
    private final Map<String, LongAdder> requestCounts = new ConcurrentSkipListMap<>(); // by metric labels
    private final LongAdder searches = new LongAdder();
    private final LongAdder searchNanos = new LongAdder();
    private final LongAdder waitNanos = new LongAdder();

    /** An answer other than 200, with a code for programs and a message for people. */
    private static final class Refusal extends Exception {
        final int status;
        final String code;

        Refusal(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }
    }

    private record Reply(int status, String type, byte[] body) {}

    private record Found(Optional<Place> from, Optional<Place> to, Optional<Router.Route> route,
                         long waitNanos, long searchNanos) {}

    /**
     * Takes the port but answers nothing until {@link #start}. {@code routers} are by algorithm name.
     * {@code page} is the origin of the page to serve in public mode, or null.
     */
    public RouteService(RoadIndex index, Map<String, Router> routers, InetSocketAddress address,
                        int threads, int queue, String page, PrintStream log) throws IOException {
        this(index, routers, address, threads, queue, page, InstantSource.system(), log);
    }

    RouteService(RoadIndex index, Map<String, Router> routers, InetSocketAddress address,
                 int threads, int queue, String page, InstantSource clock, PrintStream log) throws IOException {
        this.index = index;
        this.routers = routers;
        this.page = page;
        this.log = log;
        this.limits = new Limits(clock);
        this.searchPool = new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(queue));
        // The JDK reads these once, when the first server in the JVM is created.
        System.setProperty("sun.net.httpserver.nodelay", "true");
        System.setProperty("jdk.httpserver.maxConnections", String.valueOf(CONNECTIONS));
        System.setProperty("sun.net.httpserver.maxReqTime", String.valueOf(CLIENT_SECONDS));
        System.setProperty("sun.net.httpserver.maxRspTime", String.valueOf(CLIENT_SECONDS));
        this.server = HttpServer.create(address, 0);
        server.setExecutor(httpThreads);
        server.createContext("/", this::handle);
    }

    /** Starts answering, and logs {@code about} with the address and pool sizes. */
    public void start(ObjectNode about) {
        server.start();
        ObjectNode line = event("info", "start");
        line.put("host", server.getAddress().getAddress().getHostAddress());
        line.put("port", port());
        line.put("threads", searchPool.getCorePoolSize());
        line.put("queue", searchPool.getQueue().remainingCapacity());
        line.setAll(about);
        write(line);
    }

    public int port() {
        return server.getAddress().getPort();
    }

    /** Takes no new connections and lets accepted requests finish, for up to {@code seconds}. */
    public void stop(int seconds) throws InterruptedException {
        server.stop(seconds); // before the pool, or requests already accepted would get a false 503
        searchPool.shutdown();
        httpThreads.shutdown();
        boolean finished = httpThreads.awaitTermination(1, TimeUnit.SECONDS); // they still have to log
        if (!finished) { // cut off what is left, and give it a moment to log that
            httpThreads.shutdownNow();
            httpThreads.awaitTermination(1, TimeUnit.SECONDS);
            searchPool.shutdownNow();
        }
        write(event("info", "stop").put("allRequestsFinished", finished));
    }

    private void handle(HttpExchange exchange) {
        long started = System.nanoTime();
        long number = requestNumbers.incrementAndGet();
        String path = exchange.getRequestURI().getRawPath();
        // Only known addresses are named: others are endless, and could have coordinates in them.
        String known = Set.of("/route", "/health", "/metrics").contains(path) ? path : "other";
        ObjectNode line = event("info", "request").put("request", number).put("path", known);
        if (page != null) { // on errors too, or the page could not tell "busy" from "broken"
            exchange.getResponseHeaders().set("Access-Control-Allow-Origin", page);
            exchange.getResponseHeaders().set("Access-Control-Expose-Headers", "Retry-After");
        }
        Reply reply;
        try {
            reply = answer(exchange, known, line);
        } catch (Refusal refusal) {
            line.put("error", refusal.code);
            reply = error(refusal.status, refusal.code, refusal.getMessage());
        } catch (Throwable bug) {
            StringWriter trace = new StringWriter();
            bug.printStackTrace(new PrintWriter(trace));
            line.put("level", "error").put("error", "internal").put("trace", trace.toString());
            reply = error(500, "internal", "something went wrong; it is logged as request " + number);
        }
        requestCounts.computeIfAbsent("path=\"" + known + "\",status=\"" + reply.status + "\"",
                labels -> new LongAdder()).increment();
        try (exchange) {
            exchange.getResponseHeaders().set("Content-Type", reply.type);
            if (reply.body.length >= GZIP_BYTES) {
                exchange.getResponseHeaders().set("Vary", "Accept-Encoding");
                if (readsGzip(exchange.getRequestHeaders().get("Accept-Encoding"))) {
                    exchange.getResponseHeaders().set("Content-Encoding", "gzip");
                    reply = new Reply(reply.status, reply.type, gzip(reply.body));
                }
            }
            if (exchange.getRequestMethod().equals("HEAD")) {
                exchange.sendResponseHeaders(reply.status, -1); // a reply to HEAD has no body
            } else {
                exchange.sendResponseHeaders(reply.status, reply.body.length);
                exchange.getResponseBody().write(reply.body);
                exchange.getResponseBody().flush(); // closing reads the rest of the request, and if that fails sends nothing
            }
        } catch (IOException e) {
            line.put("sent", false); // the client left, or took too long
        } finally { // closing can throw more than that after a broken body; the JDK then drops the connection
            line.put("status", reply.status).put("millis", (System.nanoTime() - started) / 1e6);
            write(line);
        }
    }

    private Reply answer(HttpExchange exchange, String path, ObjectNode line) throws Exception {
        boolean open = page == null;
        if (path.equals("other") || path.equals("/metrics") && !open) {
            throw new Refusal(404, "not_found", "no such address; there are /route"
                    + (open ? ", /health and /metrics" : " and /health"));
        }
        String method = path.equals("/route") && !open ? "POST" : "GET";
        if (!exchange.getRequestMethod().equals(method)) {
            exchange.getResponseHeaders().set("Allow", method);
            throw new Refusal(405, "method_not_allowed", "only " + method + " is supported");
        }
        return switch (path) {
            case "/health" -> health();
            case "/metrics" -> metrics();
            default -> route(exchange, open ? exchange.getRequestURI().getRawQuery() : publicBody(exchange), line);
        };
    }

    /** What our page asked, in the form of a query. */
    private String publicBody(HttpExchange exchange) throws Refusal {
        if (!page.equals(exchange.getRequestHeaders().getFirst("Origin"))) {
            throw new Refusal(403, "wrong_origin", "only the map page may ask for routes");
        }
        List<String> forwarded = exchange.getRequestHeaders().get("X-Forwarded-For");
        within(limits.visitor(Limits.visitorOf(forwarded == null ? null : forwarded.get(forwarded.size() - 1),
                exchange.getRemoteAddress().getAddress())), exchange);
        if (exchange.getRequestURI().getRawQuery() != null) {
            throw badRequest("send the coordinates in the body, not in the address");
        }
        byte[] body;
        try {
            body = exchange.getRequestBody().readNBytes(BODY_BYTES + 1);
        } catch (IOException | RuntimeException e) { // cut short, too slow or badly chunked; the JDK throws both
            throw badRequest("the body could not be read");
        }
        if (body.length > BODY_BYTES) {
            throw new Refusal(413, "too_large", "the request is over " + BODY_BYTES + " bytes");
        }
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Refuses a request that is over one of the limits. */
    private static void within(Limits.Over over, HttpExchange exchange) throws Refusal {
        if (over != null) {
            exchange.getResponseHeaders().set("Retry-After", String.valueOf(over.retrySeconds()));
            throw new Refusal(429, over.code(), over.message());
        }
    }

    /** Whether Accept-Encoding names gzip, other than to refuse it with q=0. */
    static boolean readsGzip(List<String> acceptEncoding) {
        return acceptEncoding != null && Pattern.compile("(^|,)\\s*gzip\\s*(;\\s*q=(?!0(\\.0*)?\\s*(,|$))[^,]*)?(,|$)",
                Pattern.CASE_INSENSITIVE).matcher(String.join(",", acceptEncoding)).find();
    }

    private static byte[] gzip(byte[] body) throws IOException {
        ByteArrayOutputStream packed = new ByteArrayOutputStream(body.length / 2);
        try (GZIPOutputStream out = new GZIPOutputStream(packed)) {
            out.write(body);
        }
        return packed.toByteArray();
    }

    private static Reply health() {
        return json(200, JSON.createObjectNode().put("status", "ok"));
    }

    private Reply route(HttpExchange exchange, String query, ObjectNode line) throws Exception {
        Map<String, String> asked = parameters(query);
        int[] from = coordinate(asked, "from");
        int[] to = coordinate(asked, "to");
        String algorithm = asked.getOrDefault("algorithm", DEFAULT_ALGORITHM);
        Router router = routers.get(algorithm);
        if (router == null) {
            throw badRequest("algorithm must be astar or dijkstra");
        }
        String withPath = asked.getOrDefault("path", "false");
        if (!withPath.equals("true") && !withPath.equals("false")) {
            throw badRequest("path must be true or false");
        }
        line.put("algorithm", algorithm);
        if (page != null) {
            within(limits.search(), exchange);
        }

        Found found = search(router, from, to, exchange);
        line.put("waitMillis", found.waitNanos / 1e6).put("searchMillis", found.searchNanos / 1e6);
        Place start = found.from.orElseThrow(() -> noRoad("from"));
        Place end = found.to.orElseThrow(() -> noRoad("to"));
        Router.Route route = found.route.orElseThrow(
                () -> new Refusal(404, "no_route", "no route between the two points"));
        line.put("nodesExamined", route.work().expanded());

        ObjectNode body = JSON.createObjectNode();
        body.put("algorithm", algorithm);
        body.put("millis", route.millis());
        body.put("seconds", route.millis() / 1e3);
        body.put("meters", route.meters());
        body.put("nodesExamined", route.work().expanded());
        addPoint(body.putArray("fromSnapped"), start.latE7(), start.lonE7());
        body.put("fromSnappedMeters", start.metersAway());
        addPoint(body.putArray("toSnapped"), end.latE7(), end.lonE7());
        body.put("toSnappedMeters", end.metersAway());
        if (withPath.equals("true")) {
            ArrayNode points = body.putArray("path");
            for (int i = 0; i < route.latE7().length; i++) {
                addPoint(points.addArray(), route.latE7()[i], route.lonE7()[i]);
            }
        }
        return json(200, body);
    }

    /** Snaps and searches on the search pool, and waits for the result. */
    private Found search(Router router, int[] from, int[] to, HttpExchange exchange) throws Exception {
        long submitted = System.nanoTime();
        Future<Found> result;
        try {
            result = searchPool.submit(() -> {
                long begun = System.nanoTime();
                try {
                    Optional<Place> start = index.snap(from[0], from[1]);
                    Optional<Place> end = index.snap(to[0], to[1]);
                    Optional<Router.Route> route = start.isPresent() && end.isPresent()
                            ? router.route(start.get(), end.get()) : Optional.empty();
                    return new Found(start, end, route, begun - submitted, System.nanoTime() - begun);
                } finally {
                    searches.increment();
                    waitNanos.add(begun - submitted);
                    searchNanos.add(System.nanoTime() - begun);
                }
            });
        } catch (RejectedExecutionException full) {
            limits.notSearched();
            exchange.getResponseHeaders().set("Retry-After", "1");
            throw new Refusal(503, "busy", "too many requests are waiting; try again shortly");
        }
        try {
            return result.get();
        } catch (InterruptedException e) { // only stop() does this, when time is up
            throw new Refusal(503, "stopping", "the service is stopping");
        } catch (ExecutionException e) {
            throw new IllegalStateException("the search failed", e.getCause());
        }
    }

    private static Map<String, String> parameters(String query) throws Refusal {
        Map<String, String> found = new HashMap<>();
        for (String part : query == null || query.isEmpty() ? new String[0] : query.split("&", -1)) {
            String[] pair = part.split("=", 2);
            String name = decoded(pair[0]);
            if (!PARAMETERS.contains(name)) {
                throw badRequest("unknown parameter; there are from, to, algorithm and path");
            }
            String value = pair.length < 2 ? "" : decoded(pair[1]);
            if (found.put(name, value) != null) {
                throw badRequest(name + " is given more than once");
            }
        }
        return found;
    }

    private static String decoded(String text) throws Refusal {
        try {
            return URLDecoder.decode(text, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) { // its message quotes the request, so it is not passed on
            throw badRequest("a % must be followed by two hexadecimal digits");
        }
    }

    /** A "latitude,longitude" parameter in 1e-7 degrees. */
    private static int[] coordinate(Map<String, String> asked, String name) throws Refusal {
        String[] parts = asked.getOrDefault(name, "").split(",", -1);
        if (parts.length != 2 || !DECIMAL.matcher(parts[0]).matches() || !DECIMAL.matcher(parts[1]).matches()) {
            throw badRequest(name + " must be latitude,longitude in decimal degrees, such as -34.92852,138.6007");
        }
        try {
            return new int[] {Geo.latitudeE7(Double.parseDouble(parts[0])),
                    Geo.longitudeE7(Double.parseDouble(parts[1]))};
        } catch (IllegalArgumentException e) {
            throw badRequest(name + ": " + e.getMessage());
        }
    }

    private static Refusal badRequest(String message) {
        return new Refusal(400, "bad_request", message);
    }

    private static Refusal noRoad(String end) {
        return new Refusal(404, "no_road_nearby", String.format(
                "no mapped road point within %.0f km of %s", Snapper.LIMIT_METERS / 1e3, end));
    }

    private static void addPoint(ArrayNode point, int latE7, int lonE7) {
        point.add(latE7 / 1e7).add(lonE7 / 1e7);
    }

    /** Prometheus text format. */
    private Reply metrics() {
        StringBuilder text = new StringBuilder();
        text.append("# TYPE route_engine_requests_total counter\n");
        requestCounts.forEach((labels, count) -> text.append("route_engine_requests_total{").append(labels)
                .append("} ").append(count.sum()).append('\n'));
        text.append("# TYPE route_engine_searches_running gauge\nroute_engine_searches_running ")
                .append(searchPool.getActiveCount()).append('\n');
        text.append("# TYPE route_engine_searches_waiting gauge\nroute_engine_searches_waiting ")
                .append(searchPool.getQueue().size()).append('\n');
        addSummary(text, "route_engine_search_seconds", searchNanos);
        addSummary(text, "route_engine_search_wait_seconds", waitNanos);
        return new Reply(200, "text/plain; version=0.0.4; charset=utf-8",
                text.toString().getBytes(StandardCharsets.UTF_8));
    }

    private void addSummary(StringBuilder text, String name, LongAdder nanos) {
        text.append("# TYPE ").append(name).append(" summary\n")
                .append(name).append("_sum ").append(nanos.sum() / 1e9).append('\n')
                .append(name).append("_count ").append(searches.sum()).append('\n');
    }

    private static Reply error(int status, String code, String message) {
        ObjectNode body = JSON.createObjectNode();
        body.putObject("error").put("code", code).put("message", message);
        return json(status, body);
    }

    private static Reply json(int status, ObjectNode body) {
        return new Reply(status, "application/json", (text(body) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static String text(ObjectNode node) {
        try {
            return JSON.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ObjectNode event(String level, String name) {
        return JSON.createObjectNode().put("time", Instant.now().toString()).put("level", level).put("event", name);
    }

    private void write(ObjectNode line) {
        log.println(text(line)); // one call, so that lines from different threads do not mix
    }
}
