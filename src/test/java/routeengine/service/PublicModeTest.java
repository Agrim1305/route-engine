package routeengine.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import routeengine.graph.EdgeList;
import routeengine.graph.Graph;
import routeengine.graph.GraphBuilder;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.SearchRouter;

/** The service as the map page sees it, with a clock that only moves when a test moves it. */
@Timeout(60)
class PublicModeTest {
    private static final String PAGE = "http://localhost:8000";
    private static final String ACROSS_TOWN = "from=-34.9285,138.6007&to=-34.9060,138.5940";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static Graph town;

    private final HttpClient client = HttpClient.newHttpClient();
    private final ByteArrayOutputStream log = new ByteArrayOutputStream();
    private volatile Instant now = Instant.parse("2026-12-28T01:00:00Z"); // 11:30 in the morning in Adelaide
    private RouteService service;

    @BeforeAll
    static void buildTheTestGraph() throws IOException {
        town = GraphBuilder.build(EdgeList.read(Path.of("src/test/resources/fixture/cbd.edges.tsv")), true).graph();
    }

    @BeforeEach
    void start() throws IOException {
        start(PAGE, SearchRouter.aStar(town), 4, 16);
    }

    @AfterEach
    void stop() throws InterruptedException {
        service.stop(5);
    }

    @Test
    void aPostGivesTheSameAnswerAsAGetDidAndSaysHowMuchWorkItWas() throws Exception {
        String posted = send(post(ACROSS_TOWN + "&path=true")).body();
        assertTrue(JSON.readTree(posted).at("/nodesExamined").asInt() > 0, posted);
        service.stop(5);
        start(null, SearchRouter.aStar(town), 4, 16);
        assertEquals(send(HttpRequest.newBuilder(uri("/route?" + ACROSS_TOWN + "&path=true"))).body(), posted);
    }

    @Test
    void refusesWhatThePageWouldNotSendInWordsThePageMayRead() throws Exception {
        assertRefused(405, "method_not_allowed", HttpRequest.newBuilder(uri("/route?" + ACROSS_TOWN)).header("Origin", PAGE));
        assertRefused(405, "method_not_allowed", HttpRequest.newBuilder(uri("/route"))
                .method("OPTIONS", BodyPublishers.noBody()));
        assertRefused(403, "wrong_origin", request("/route", ACROSS_TOWN)); // no Origin at all
        for (String other : List.of("http://localhost:8001", "https://localhost:8000", "null", PAGE + "/", PAGE + ".example.com")) {
            assertRefused(403, "wrong_origin", request("/route", ACROSS_TOWN).header("Origin", other));
        }
        assertRefused(400, "bad_request", request("/route?" + ACROSS_TOWN, ACROSS_TOWN).header("Origin", PAGE));
        assertRefused(400, "bad_request", post(""));
        assertRefused(400, "bad_request", post(ACROSS_TOWN + "&algorithm=fastest"));
        assertRefused(400, "bad_request", post(ACROSS_TOWN + "&" + "x".repeat(1024 - ACROSS_TOWN.length() - 1)));
        assertRefused(413, "too_large", post("x".repeat(1025)));
        assertRefused(404, "no_road_nearby", post("from=-34.9285,138.6007&to=-34.9,138.0"));
        assertRefused(404, "not_found", HttpRequest.newBuilder(uri("/metrics")));
        assertRefused(404, "not_found", HttpRequest.newBuilder(uri("/")));
        assertEquals(200, send(HttpRequest.newBuilder(uri("/health"))).statusCode());
    }

    @Test
    void aVisitorGetsTenRequestsAtOnceThenOneASecond() throws Exception {
        for (int i = 0; i < 10; i++) {
            assertEquals(200, send(from("203.0.113.7")).statusCode());
        }
        assertEquals("1", assertRefused(429, "visitor_limit", from("203.0.113.7")));
        assertRefused(429, "visitor_limit", from("198.51.100." + 1 + ", 203.0.113.7")); // the first one is forged
        assertRefused(429, "visitor_limit", from("1.1.1.1").header("X-Forwarded-For", "203.0.113.7"));
        assertEquals(200, send(from("203.0.113.8")).statusCode(), "someone else has their own limit");
        now = now.plusMillis(999);
        assertRefused(429, "visitor_limit", from("203.0.113.7"));
        now = now.plusMillis(1);
        assertEquals(200, send(from("203.0.113.7")).statusCode());
        assertRefused(429, "visitor_limit", from("203.0.113.7"));
        now = now.minusSeconds(3600); // a clock set back gives nothing and breaks nothing
        assertRefused(429, "visitor_limit", from("203.0.113.7"));
    }

    @Test
    void badRequestsUseUpTheVisitorsLimitButNotEveryones() throws Exception {
        for (int visitor = 0; visitor < 3; visitor++) {
            for (int i = 0; i < 10; i++) {
                assertRefused(400, "bad_request", post("from=here").header("X-Forwarded-For", "203.0.113." + visitor));
            }
            assertRefused(429, "visitor_limit", from("203.0.113." + visitor));
        }
        assertEquals(16, allowedAtOnce(17), "none of those 33 counted");
    }

    @Test
    void everyoneTogetherGetsSixteenAtOnceThenFiveASecond() throws Exception {
        assertEquals(16, allowedAtOnce(17));
        now = now.plusMillis(199);
        assertEquals("1", assertRefused(429, "rate_limit", from("192.0.2.1")));
        now = now.plusMillis(1);
        assertEquals(1, allowedAtOnce(2));
        assertEquals(200, send(HttpRequest.newBuilder(uri("/health"))).statusCode());
    }

    @Test
    void theDaysRoutesRunOutAndComeBackAtMidnightInAdelaide() throws Exception {
        for (int i = 0; i < 2_000; i++) {
            now = now.plusMillis(200);
            assertEquals(200, send(from("10.0." + i / 250 + "." + i % 250)).statusCode(), "request " + (i + 1));
        }
        now = Instant.parse("2026-12-28T13:29:30Z"); // 11:59:30 at night, in summer time
        assertEquals("31", assertRefused(429, "daily_limit", from("192.0.2.1")));
        assertRefused(400, "bad_request", post("from=here"));
        assertEquals(200, send(HttpRequest.newBuilder(uri("/health"))).statusCode());
        now = Instant.parse("2026-12-28T13:30:00Z");
        assertEquals(200, send(from("192.0.2.1")).statusCode());
    }

    @Test
    void aNewServiceStartsFromZero() throws Exception {
        assertEquals(16, allowedAtOnce(17));
        service.stop(5);
        start(PAGE, SearchRouter.aStar(town), 4, 16);
        assertEquals(16, allowedAtOnce(17));
    }

    @Test
    void aRequestThereWasNoRoomForDoesNotCountTowardsTheDay() {
        Limits limits = new Limits(() -> now);
        for (int i = 0; i < 3 * Limits.DAILY; i++) {
            now = now.plusMillis(200);
            assertNull(limits.search());
            limits.notSearched();
        }
    }

    @Test
    void aFullPoolSaysBusyAndNotThatALimitWasReached() throws Exception {
        service.stop(5);
        CountDownLatch release = new CountDownLatch(1);
        Router real = SearchRouter.aStar(town);
        start(PAGE, (from, to) -> {
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return real.route(from, to);
        }, 1, 1);
        List<CompletableFuture<HttpResponse<String>>> three = List.of(sendAsync(from("192.0.2.1")),
                sendAsync(from("192.0.2.2")), sendAsync(from("192.0.2.3")));
        CompletableFuture.anyOf(three.toArray(CompletableFuture[]::new)).join(); // only a refusal can come back yet
        release.countDown();
        List<Integer> statuses = three.stream().map(reply -> reply.join().statusCode()).sorted().toList();
        assertEquals(List.of(200, 200, 503), statuses);
    }

    @Test
    void aVisitorIsTheLastForwardedAddressOrAWholeHomeNetwork() throws Exception {
        InetAddress connection = InetAddress.getByName("192.0.2.1");
        String direct = Limits.visitorOf(null, connection);
        String forwarded = Limits.visitorOf("203.0.113.7", connection);
        assertNotEquals(direct, forwarded);
        assertEquals(forwarded, Limits.visitorOf("9.9.9.9, 2001:db8::1 ,203.0.113.7 ", connection));
        assertEquals(forwarded, Limits.visitorOf("::ffff:203.0.113.7", connection), "the same address written as IPv6");
        assertEquals(Limits.visitorOf("2001:db8:1:2::1", connection), Limits.visitorOf("2001:db8:1:2:ffff:1:2:3", connection));
        assertNotEquals(Limits.visitorOf("2001:db8:1:2::1", connection), Limits.visitorOf("2001:db8:1:3::1", connection));
        for (String junk : List.of("", ",", "localhost", "abc", "1.2.3", "1.2.3.4.5", "256.1.1.1", "1.2.3.4:80", ":::", "fe80::1%en0")) {
            assertEquals(direct, Limits.visitorOf(junk, connection), junk);
        }
    }

    @Test
    void remembersOnlySoManyVisitorsAndForgetsTheLongestUnseen() {
        Limits limits = new Limits(() -> now);
        for (int i = 0; i < 10; i++) {
            assertNull(limits.visitor("old"));
            assertNull(limits.visitor("recent"));
        }
        for (int i = 0; i < Limits.VISITORS - 2; i++) {
            limits.visitor("other " + i);
        }
        assertEquals("visitor_limit", limits.visitor("recent").code(), "all of them fit");
        limits.visitor("one too many");
        assertEquals("visitor_limit", limits.visitor("recent").code());
        assertNull(limits.visitor("old"), "forgotten, so it starts again");
    }

    @Test
    void logsNoCoordinateAndNoNetworkAddress() throws Exception {
        String visitor = "203.0.113.7";
        send(from(visitor));
        send(post("from=-34.9285,138.6007&to=-34.9,138.0").header("X-Forwarded-For", visitor));
        send(post("from=-34.9285,938.6007&to=-34.9,138.0").header("X-Forwarded-For", visitor));
        send(request("/route", ACROSS_TOWN).header("Origin", "http://" + visitor));
        send(request("/route?" + ACROSS_TOWN, ACROSS_TOWN).header("Origin", PAGE).header("X-Forwarded-For", visitor));
        send(HttpRequest.newBuilder(uri("/route?" + ACROSS_TOWN)));
        for (int i = 0; i < 10; i++) {
            send(from(visitor));
        }
        service.stop(5);
        List<String> lines = log.toString(StandardCharsets.UTF_8).lines().toList();
        assertEquals(18, lines.size(), "a start, 16 requests and a stop");
        assertTrue(lines.stream().anyMatch(line -> line.contains("visitor_limit")), "one of each kind");
        for (String line : lines) {
            assertFalse(RouteServiceTest.hasACoordinate(JSON.readTree(line)), line);
            assertFalse(line.contains("203.0") || line.contains("203, 0") || !line.contains("\"start\"") && line.contains("127.0"), line);
        }
    }

    @Test
    void aBrokenPercentCodeIsABadRequest() throws Exception {
        for (String broken : List.of("%", "%zz", "%2", "%-1", "%%", "hidden%", "hidden%zz", "\u0000%\uFFFF%")) {
            for (String body : List.of(broken, broken + "=1", "from=" + broken, "from=-34.9285,138.6007" + broken,
                    ACROSS_TOWN + "&path=" + broken, ACROSS_TOWN + "&" + broken)) {
                now = now.plusSeconds(1);
                assertRefused(400, "bad_request", post(body));
            }
        }
        assertLogHasOnlyKnownThings();
    }

    @Test
    void noBodyOfRandomBytesBreaksIt() throws Exception {
        Random random = new Random(1);
        byte[] likely = "%%%&&==,,..--+019azAF \u0000\u00e9from=to=path=algorithm=".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < 2_000; i++) {
            byte[] body = new byte[random.nextInt(60)];
            random.nextBytes(body);
            if (i % 2 == 0) { // half of them look more like a real one
                for (int j = 0; j < body.length; j++) {
                    body[j] = likely[random.nextInt(likely.length)];
                }
            }
            byte[] start = (i % 4 < 2 ? "" : "from=-34.9285,138.6007&to=").getBytes(StandardCharsets.UTF_8);
            now = now.plusSeconds(1);
            HttpResponse<String> reply = send(HttpRequest.newBuilder(uri("/route")).timeout(Duration.ofSeconds(10))
                    .header("Origin", PAGE).POST(BodyPublishers.ofByteArrays(List.of(start, body))));
            assertEquals(400, reply.statusCode(), "body " + i + ": " + reply.body());
        }
        assertLogHasOnlyKnownThings();
    }

    @Test
    void aBodyThatCannotBeReadIsABadRequest() throws Exception {
        for (String rest : List.of("Content-Length: 50\r\n\r\nfrom=hidden", // and then nothing more
                "Transfer-Encoding: chunked\r\n\r\nzz\r\nfrom=hidden\r\n0\r\n\r\n",
                "Transfer-Encoding: chunked\r\n\r\n-5\r\nfrom=hidden\r\n0\r\n\r\n",
                "Transfer-Encoding: chunked\r\n\r\nffffffffff\r\nfrom=hidden\r\n0\r\n\r\n",
                "Transfer-Encoding: chunked\r\n\r\n2\r\nfrom=hidden\r\n0\r\n\r\n",
                "Transfer-Encoding: chunked\r\n\r\n32\r\nfrom=hidden")) {
            now = now.plusSeconds(1);
            try (Socket socket = new Socket(InetAddress.getLoopbackAddress(), service.port())) {
                socket.setSoTimeout(10_000);
                socket.getOutputStream().write(("POST /route HTTP/1.1\r\nHost: localhost\r\nOrigin: " + PAGE + "\r\n" + rest)
                        .getBytes(StandardCharsets.US_ASCII));
                socket.shutdownOutput();
                String reply = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8)).readLine();
                assertEquals("HTTP/1.1 400 Bad Request", reply, rest);
            }
        }
        assertLogHasOnlyKnownThings();
        assertEquals(6, log.toString(StandardCharsets.UTF_8).lines().filter(line -> line.contains("bad_request")).count(),
                "a line for each");
    }

    /** Stops the service, then checks that no line has a trace, an unknown field or words from a request. */
    private void assertLogHasOnlyKnownThings() throws Exception {
        service.stop(5);
        Set<String> known = Set.of("time", "level", "event", "request", "path", "error", "status", "millis", "sent");
        List<String> lines = log.toString(StandardCharsets.UTF_8).lines().filter(line -> line.contains("\"request\"")).toList();
        assertFalse(lines.isEmpty());
        for (String line : lines) {
            JsonNode fields = JSON.readTree(line);
            fields.fieldNames().forEachRemaining(name -> assertTrue(known.contains(name), line));
            assertEquals("info /route bad_request", fields.at("/level").asText() + " " + fields.at("/path").asText()
                    + " " + fields.at("/error").asText(), line);
            assertFalse(line.contains("hidden"), line);
            assertFalse(RouteServiceTest.hasACoordinate(fields), line);
        }
    }

    @Test
    void packsLongRepliesOnlyForThoseWhoCanReadThem() throws Exception {
        HttpRequest.Builder asked = post(ACROSS_TOWN + "&path=true");
        HttpResponse<byte[]> plain = client.send(asked.build(), BodyHandlers.ofByteArray());
        HttpResponse<byte[]> packed = client.send(asked.header("Accept-Encoding", "br, gzip;q=0.8").build(), BodyHandlers.ofByteArray());
        assertTrue(plain.headers().firstValue("Content-Encoding").isEmpty());
        assertEquals("gzip", packed.headers().firstValue("Content-Encoding").orElse(""));
        assertEquals("Accept-Encoding", plain.headers().firstValue("Vary").orElse(""));
        assertTrue(packed.body().length < plain.body().length / 2, packed.body().length + " of " + plain.body().length);
        assertArrayEquals(plain.body(), new GZIPInputStream(new ByteArrayInputStream(packed.body())).readAllBytes());

        HttpResponse<String> small = send(post(ACROSS_TOWN).header("Accept-Encoding", "gzip"));
        assertTrue(small.headers().firstValue("Content-Encoding").isEmpty(), "not worth it");
        assertEquals(200, JSON.readTree(small.body()).has("millis") ? small.statusCode() : 0);
    }

    @Test
    void readsAcceptEncoding() {
        for (String yes : List.of("gzip", "GZIP", "deflate, gzip", "gzip, br", "gzip;q=0.5", "gzip; q=1.0, br", "br;q=0,gzip")) {
            assertTrue(RouteService.readsGzip(List.of(yes)), yes);
        }
        for (String no : List.of("", "br", "gzip;q=0", "gzip; q=0.000", "gzip;q=0, br", "xgzip", "gzipped")) {
            assertFalse(RouteService.readsGzip(List.of(no)), no);
        }
        assertTrue(RouteService.readsGzip(List.of("br", "gzip")), "two headers");
        assertFalse(RouteService.readsGzip(null));
    }

    private void start(String page, Router aStar, int threads, int queue) throws IOException {
        service = new RouteService(new RoadIndex(town), Map.of("astar", aStar, "dijkstra", SearchRouter.dijkstra(town)),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), threads, queue, page, () -> now,
                new PrintStream(log, true, StandardCharsets.UTF_8));
        service.start(JSON.createObjectNode());
    }

    /** How many of this many requests, each from a new visitor and none waiting for time to pass, are answered. */
    private int allowedAtOnce(int requests) throws Exception {
        int allowed = 0;
        for (int i = 0; i < requests; i++) {
            HttpResponse<String> reply = send(from("192.0.2." + (100 + i)));
            allowed += reply.statusCode() == 200 ? 1 : 0;
            assertTrue(reply.statusCode() == 200 || reply.body().contains("rate_limit"), reply.body());
        }
        return allowed;
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + service.port() + path);
    }

    private HttpRequest.Builder request(String path, String body) {
        return HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10)).POST(BodyPublishers.ofString(body));
    }

    private HttpRequest.Builder post(String body) {
        return request("/route", body).header("Origin", PAGE);
    }

    private HttpRequest.Builder from(String forwardedFor) {
        return post(ACROSS_TOWN).header("X-Forwarded-For", forwardedFor);
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return client.send(request.build(), BodyHandlers.ofString());
    }

    private CompletableFuture<HttpResponse<String>> sendAsync(HttpRequest.Builder request) {
        return client.sendAsync(request.build(), BodyHandlers.ofString());
    }

    /** Checks a refusal, and that the page may read it. Gives its Retry-After. */
    private String assertRefused(int status, String code, HttpRequest.Builder request) throws Exception {
        HttpResponse<String> reply = send(request);
        assertEquals(status, reply.statusCode(), reply.body());
        assertEquals(code, JSON.readTree(reply.body()).at("/error/code").asText());
        assertEquals(PAGE, reply.headers().firstValue("Access-Control-Allow-Origin").orElse("none"), code);
        assertEquals("Retry-After", reply.headers().firstValue("Access-Control-Expose-Headers").orElse("none"));
        return reply.headers().firstValue("Retry-After").orElse("");
    }
}
