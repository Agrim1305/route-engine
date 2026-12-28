package routeengine.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import routeengine.graph.EdgeList;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.graph.TestGraphs;
import routeengine.route.Place;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.SearchRouter;

@Timeout(60)
class RouteServiceTest {
    private static final String ACROSS_TOWN = "/route?from=-34.9285,138.6007&to=-34.9060,138.5940";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static Graph town;

    private final HttpClient client = HttpClient.newHttpClient();
    private final ByteArrayOutputStream log = new ByteArrayOutputStream();
    private final CountDownLatch release = new CountDownLatch(1);
    private RouteService service;

    @BeforeAll
    static void buildTheTestGraph() throws IOException {
        town = GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true).graph();
    }

    @AfterEach
    void stop() throws InterruptedException {
        release.countDown();
        if (service != null) {
            service.stop(5);
        }
    }

    @Test
    void routesBetweenTwoPointsWithEitherAlgorithm() throws Exception {
        start(town, SearchRouter.aStar(town), 4, 16);
        JsonNode aStar = ok(ACROSS_TOWN);
        RoadIndex index = new RoadIndex(town);
        Place from = index.snap(-349_285_000, 1_386_007_000).orElseThrow();
        Place to = index.snap(-349_060_000, 1_385_940_000).orElseThrow();
        Router.Route expected = SearchRouter.dijkstra(town).route(from, to).orElseThrow();
        assertEquals("astar", aStar.at("/algorithm").asText(), "the default");
        assertEquals(expected.millis(), aStar.at("/millis").asInt());
        assertEquals(expected.millis() / 1e3, aStar.at("/seconds").asDouble());
        assertEquals(expected.meters(), aStar.at("/meters").asDouble(), 1e-6);
        assertEquals(from.latE7() / 1e7, aStar.at("/fromSnapped/0").asDouble());
        assertEquals(from.lonE7() / 1e7, aStar.at("/fromSnapped/1").asDouble());
        assertEquals(from.metersAway(), aStar.at("/fromSnappedMeters").asDouble());
        assertEquals(to.latE7() / 1e7, aStar.at("/toSnapped/0").asDouble());
        assertEquals(to.metersAway(), aStar.at("/toSnappedMeters").asDouble());
        assertFalse(aStar.has("path"), "only sent when asked for");

        JsonNode dijkstra = ok(ACROSS_TOWN + "&algorithm=dijkstra&path=true");
        assertEquals("dijkstra", dijkstra.at("/algorithm").asText());
        assertEquals(expected.millis(), dijkstra.at("/millis").asInt());
        assertEquals(expected.latE7().length, dijkstra.at("/path").size());
        assertEquals(dijkstra.at("/fromSnapped"), dijkstra.at("/path/0"));
        assertEquals(dijkstra.at("/toSnapped"), dijkstra.at("/path/" + (expected.latE7().length - 1)));
        assertFalse(ok(ACROSS_TOWN.replace(",", "%2C") + "&path=false").has("path"));
    }

    @Test
    void refusesARequestItCannotRead() throws Exception {
        start(town, SearchRouter.aStar(town), 4, 16);
        String good = "from=-34.9285,138.6007&to=-34.9060,138.5940";
        for (String query : List.of("", "?", "?from=-34.9285,138.6007", "?to=-34.9285,138.6007", "?" + good + "&",
                "?" + good + "&algoritm=dijkstra", "?" + good + "&algorithm=fastest", "?" + good + "&algorithm=",
                "?" + good + "&path=yes", "?" + good + "&path", "?" + good + "&to=-34.9060,138.5940",
                "?from=138.6007,-34.9285&to=-34.9060,138.5940", // longitude first
                "?from=394.5682296,568.0974&to=-34.9060,138.5940", "?from=-34.9285,180.1&to=-34.9060,138.5940",
                "?from=-34.9285&to=-34.9060,138.5940", "?from=-34.9285,138.6007,0&to=-34.9060,138.5940",
                "?from=NaN,138.6007&to=-34.9060,138.5940", "?from=-34d,138.6007&to=-34.9060,138.5940",
                "?from=0x1p3,138.6007&to=-34.9060,138.5940", "?from=1e1,138.6007&to=-34.9060,138.5940",
                "?from=+-34.9285,138.6007&to=-34.9060,138.5940", "?from=,&to=,")) {
            assertRefused(400, "bad_request", get("/route" + query));
        }
        String message = JSON.readTree(get("/route?from=394.5,138.6&to=-34.9,138.6").body()).at("/error/message").asText();
        assertEquals("from: latitude 394.5 is not between -90 and 90", message);
        assertTrue(get("/metrics").body().contains("route_engine_search_seconds_count 0\n"), "none reached the pool");
    }

    @Test
    void saysWhyThereIsNoRoute() throws Exception {
        start(town, SearchRouter.aStar(town), 4, 16);
        HttpResponse<String> atSea = get("/route?from=-34.9285,138.6007&to=-34.9,138.0");
        assertRefused(404, "no_road_nearby", atSea);
        assertTrue(atSea.body().contains("no mapped road point within 1 km of to"), atSea.body());
        assertRefused(404, "no_road_nearby", get("/route?from=-90,0&to=-34.9285,138.6007"));
        stop();

        Graph oneWay = TestGraphs.deadEnd();
        start(oneWay, SearchRouter.aStar(oneWay), 4, 16);
        ok("/route?from=-34.9,138.6&to=-34.901,138.6");
        assertRefused(404, "no_route", get("/route?from=-34.901,138.6&to=-34.9,138.6"));
    }

    @Test
    void answersOnlyItsOwnAddressesAndOnlyGet() throws Exception {
        start(town, SearchRouter.aStar(town), 4, 16);
        for (String path : List.of("/", "/routexyz", "/route/", "/health/x")) {
            assertRefused(404, "not_found", get(path));
        }
        HttpResponse<String> post = client.send(HttpRequest.newBuilder(uri("/route"))
                .POST(HttpRequest.BodyPublishers.ofString("x")).build(), HttpResponse.BodyHandlers.ofString());
        assertRefused(405, "method_not_allowed", post);
        assertEquals("GET", post.headers().firstValue("Allow").orElse(""));
        HttpResponse<String> head = client.send(HttpRequest.newBuilder(uri("/health"))
                .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(405, head.statusCode());
        assertEquals("ok", ok("/health").at("/status").asText());
    }

    @Test
    void aBugGivesACleanAnswerAndAStackTraceOnlyInTheLog() throws Exception {
        start(town, (from, to) -> {
            throw new IllegalStateException("kaboom");
        }, 4, 16);
        HttpResponse<String> reply = get(ACROSS_TOWN);
        assertRefused(500, "internal", reply);
        assertFalse(reply.body().contains("kaboom") || reply.body().contains("Exception"), reply.body());
        assertTrue(reply.body().contains("request 1"), reply.body());
        JsonNode line = logged("request").get(0);
        assertEquals("error", line.at("/level").asText());
        assertEquals(1, line.at("/request").asInt());
        assertTrue(line.at("/trace").asText().contains("IllegalStateException: kaboom"), line.toString());
    }

    @Test
    void aFullPoolRefusesTheNextRequestAndStillAnswersTheOnesItAccepted() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> accepted = fillThePool();
        HttpResponse<String> refused = get(ACROSS_TOWN);
        assertRefused(503, "busy", refused);
        assertEquals("1", refused.headers().firstValue("Retry-After").orElse(""));
        assertRefused(400, "bad_request", get("/route"));

        release.countDown();
        for (CompletableFuture<HttpResponse<String>> reply : accepted) {
            assertEquals(200, reply.get(10, TimeUnit.SECONDS).statusCode());
        }
        ok(ACROSS_TOWN); // room again
    }

    @Test
    void healthAndMetricsAnswerWhileThePoolIsFull() throws Exception {
        List<CompletableFuture<HttpResponse<String>>> accepted = fillThePool();
        assertEquals("ok", ok("/health").at("/status").asText());
        String metrics = get("/metrics").body();
        assertTrue(metrics.contains("route_engine_searches_running 4\n"), metrics);
        assertTrue(metrics.contains("route_engine_searches_waiting 16\n"), metrics);
        assertTrue(accepted.stream().noneMatch(CompletableFuture::isDone), "the pool was full throughout");
    }

    @Test
    void countsRequestsWithoutNamingUnknownAddresses() throws Exception {
        start(town, SearchRouter.aStar(town), 4, 16);
        ok(ACROSS_TOWN);
        ok(ACROSS_TOWN);
        get("/route");
        get("/one");
        get("/two");
        HttpResponse<String> metrics = get("/metrics");
        assertTrue(metrics.headers().firstValue("Content-Type").orElse("").startsWith("text/plain; version=0.0.4"));
        for (String wanted : List.of("route_engine_requests_total{path=\"/route\",status=\"200\"} 2\n",
                "route_engine_requests_total{path=\"/route\",status=\"400\"} 1\n",
                "route_engine_requests_total{path=\"other\",status=\"404\"} 2\n",
                "route_engine_search_seconds_count 2\n", "route_engine_search_wait_seconds_count 2\n",
                "route_engine_searches_running ", "route_engine_searches_waiting 0\n")) {
            assertTrue(metrics.body().contains(wanted), wanted + " is not in:\n" + metrics.body());
        }
    }

    @Test
    void logsOneJsonLineARequestAndNeverACoordinate() throws Exception {
        start(town, SearchRouter.aStar(town), 3, 7);
        ok(ACROSS_TOWN);
        get("/route?from=-34.9285,138.6007&to=-34.9,138.0");
        get("/route?from=-34.9285,938.6007&to=-34.9,138.0");
        get("/route/-34.9285,138.6007");
        List<JsonNode> requests = logged("request");
        assertEquals(4, requests.size());
        JsonNode found = requests.get(0);
        for (String field : List.of("time", "request", "path", "status", "millis", "algorithm", "waitMillis",
                "searchMillis", "nodesExamined")) {
            assertTrue(found.has(field), field + " is not in " + found);
        }
        assertEquals("no_road_nearby", requests.get(1).at("/error").asText());
        assertEquals("other", requests.get(3).at("/path").asText());
        assertEquals(3, logged("start").get(0).at("/threads").asInt());
        assertEquals(7, logged("start").get(0).at("/queue").asInt());
        for (JsonNode line : lines()) {
            assertFalse(hasACoordinate(line), line.toString());
        }
    }

    @Test
    void tellsACoordinateInTheLogFromAClockTime() throws Exception {
        assertFalse(hasACoordinate(JSON.readTree("{\"time\":\"2026-12-28T02:31:34.932589732Z\",\"millis\":138.6007}")));
        for (String field : List.of("\"asked\":\"from=-34.9285,138.6007\"", "\"lat\":-34.9285", "\"lon\":138.6007",
                "\"latE7\":-349285000", "\"time\":\"-34.9285\"", "\"millis\":\"138.6007\"")) {
            assertTrue(hasACoordinate(JSON.readTree("{" + field + "}")), field);
        }
    }

    /** Whether a log line has part of an Adelaide coordinate anywhere but in a real clock time or duration. */
    private static boolean hasACoordinate(JsonNode line) {
        ObjectNode rest = line.deepCopy();
        if (rest.path("time").asText().matches("\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d(\\.\\d+)?Z")) {
            rest.remove("time");
        }
        for (String duration : List.of("millis", "waitMillis", "searchMillis")) {
            if (rest.path(duration).isNumber()) {
                rest.remove(duration);
            }
        }
        return Pattern.compile("34\\.9|[19]38\\.|349\\d{6}|138\\d{7}").matcher(rest.toString()).find();
    }

    @Test
    void stoppingLetsAcceptedRequestsFinishAndTakesNoNewOnes() throws Exception {
        start(town, held(town), 1, 1);
        List<CompletableFuture<HttpResponse<String>>> accepted = List.of(send(ACROSS_TOWN), send(ACROSS_TOWN));
        awaitMetric("route_engine_searches_running 1\n");
        awaitMetric("route_engine_searches_waiting 1\n");
        CompletableFuture<Void> stopping = CompletableFuture.runAsync(() -> {
            try {
                service.stop(20);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        while (accepts(service.port())) {
            Thread.onSpinWait();
        }
        assertFalse(stopping.isDone(), "still waiting for the two it accepted");

        release.countDown();
        for (CompletableFuture<HttpResponse<String>> reply : accepted) {
            assertEquals(200, reply.get(10, TimeUnit.SECONDS).statusCode());
        }
        stopping.get(10, TimeUnit.SECONDS);
        service = null;
        List<JsonNode> lines = lines();
        assertTrue(lines.get(lines.size() - 1).at("/allRequestsFinished").asBoolean(), lines.toString());
        assertEquals(2, lines.stream().filter(l -> l.at("/path").asText().equals("/route")).count());
    }

    @Test
    void stoppingCutsOffARequestThatTakesTooLong() throws Exception {
        start(town, held(town), 1, 1);
        CompletableFuture<HttpResponse<String>> stuck = send(ACROSS_TOWN);
        awaitMetric("route_engine_searches_running 1\n");
        service.stop(1);
        service = null;
        List<JsonNode> lines = lines();
        JsonNode last = lines.get(lines.size() - 1);
        assertEquals("stop", last.at("/event").asText(), lines.toString());
        assertFalse(last.at("/allRequestsFinished").asBoolean());
        JsonNode cutOff = lines.stream().filter(l -> l.at("/path").asText().equals("/route")).findFirst().orElseThrow();
        assertEquals("stopping", cutOff.at("/error").asText(), "a cut-off is not a bug: " + cutOff);
        assertTrue(stuck.handle((reply, error) -> error != null).get(10, TimeUnit.SECONDS), "no reply was sent");
    }

    private void start(Graph graph, Router aStar, int threads, int queue) throws IOException {
        service = new RouteService(new RoadIndex(graph),
                Map.of("astar", aStar, "dijkstra", SearchRouter.dijkstra(graph)),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), threads, queue, null,
                new PrintStream(log, true, StandardCharsets.UTF_8));
        service.start(JSON.createObjectNode());
    }

    /** A router that waits until {@link #release}, then routes as usual. */
    private Router held(Graph graph) {
        SearchRouter real = SearchRouter.aStar(graph);
        return (from, to) -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                return Optional.empty();
            }
            return real.route(from, to);
        };
    }

    /** Starts a service at its default size with every search thread and every waiting place taken. */
    private List<CompletableFuture<HttpResponse<String>>> fillThePool() throws Exception {
        start(town, held(town), 4, 16);
        List<CompletableFuture<HttpResponse<String>>> accepted = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            accepted.add(send(ACROSS_TOWN));
        }
        awaitMetric("route_engine_searches_waiting 16\n");
        awaitMetric("route_engine_searches_running 4\n");
        return accepted;
    }

    private void awaitMetric(String wanted) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        String metrics;
        do {
            metrics = get("/metrics").body();
            assertTrue(System.nanoTime() < deadline, "never saw " + wanted + "in:\n" + metrics);
        } while (!metrics.contains(wanted));
    }

    private static boolean accepts(int port) {
        try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), port)) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private URI uri(String pathAndQuery) {
        return URI.create("http://127.0.0.1:" + service.port() + pathAndQuery);
    }

    private HttpRequest request(String pathAndQuery) {
        return HttpRequest.newBuilder(uri(pathAndQuery)).timeout(Duration.ofSeconds(10)).build();
    }

    private HttpResponse<String> get(String pathAndQuery) throws Exception {
        return client.send(request(pathAndQuery), HttpResponse.BodyHandlers.ofString());
    }

    private CompletableFuture<HttpResponse<String>> send(String pathAndQuery) {
        return client.sendAsync(request(pathAndQuery), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode ok(String pathAndQuery) throws Exception {
        HttpResponse<String> reply = get(pathAndQuery);
        assertEquals(200, reply.statusCode(), reply.body());
        assertEquals("application/json", reply.headers().firstValue("Content-Type").orElse(""));
        return JSON.readTree(reply.body());
    }

    private static void assertRefused(int status, String code, HttpResponse<String> reply) throws IOException {
        assertEquals(status, reply.statusCode(), reply.request().uri() + " gave " + reply.body());
        JsonNode error = JSON.readTree(reply.body()).at("/error");
        assertEquals(code, error.at("/code").asText(), reply.body());
        assertFalse(error.at("/message").asText().isBlank(), reply.body());
    }

    /** Stops the service, so that every line has been written, and returns the lines of one kind. */
    private List<JsonNode> logged(String event) throws Exception {
        if (service != null) {
            service.stop(5);
            service = null;
        }
        return lines().stream().filter(line -> line.at("/event").asText().equals(event)).toList();
    }

    private List<JsonNode> lines() throws IOException {
        List<JsonNode> lines = new ArrayList<>();
        for (String line : log.toString(StandardCharsets.UTF_8).lines().toList()) {
            lines.add(JSON.readTree(line));
        }
        return lines;
    }
}
