package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import routeengine.cli.LoadClient.Outcome;
import routeengine.cli.LoadTest.Climb;
import routeengine.cli.LoadTest.Verdict;
import routeengine.graph.Graph;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.SearchRouter;
import routeengine.service.RouteService;

/** The load test's logic. Nothing here depends on how fast this machine is. */
@Timeout(60)
class LoadTestTest {
    private static final String OK = "HTTP/1.1 200 OK\r\nContent-length: 2\r\n\r\nhi";

    /** What a fake server does with the n-th request it reads, counting from 1. Returning null hangs up. */
    private interface Script {
        String reply(int request) throws Exception;
    }

    /** Speaks raw HTTP, so that it can misbehave. */
    private static final class FakeServer implements AutoCloseable {
        final ServerSocket listening = new ServerSocket(0, 100, InetAddress.getLoopbackAddress());
        final AtomicInteger requests = new AtomicInteger();

        FakeServer(Script script) throws IOException {
            Thread.startVirtualThread(() -> {
                try {
                    while (true) {
                        Socket socket = listening.accept();
                        Thread.startVirtualThread(() -> serve(socket, script));
                    }
                } catch (IOException closed) {
                    // the test is over
                }
            });
        }

        private void serve(Socket socket, Script script) {
            try (socket) {
                InputStream in = socket.getInputStream();
                OutputStream reply = socket.getOutputStream();
                int ends = 0;
                for (int c; (c = in.read()) >= 0; ) {
                    ends = c == '\n' ? ends + 1 : c == '\r' ? ends : 0;
                    if (ends == 2) {
                        String text = script.reply(requests.incrementAndGet());
                        if (text == null) {
                            return;
                        }
                        reply.write(text.getBytes(StandardCharsets.US_ASCII));
                        ends = 0;
                    }
                }
            } catch (Exception e) {
                // the client left
            }
        }

        LoadClient client(int timeoutMillis) {
            return new LoadClient(listening.getLocalPort(), timeoutMillis);
        }

        @Override
        public void close() throws IOException {
            listening.close();
        }
    }

    private static long count(LoadClient.Step step, Outcome outcome) {
        return Arrays.stream(step.replies()).filter(r -> r.outcome() == outcome).count();
    }

    @Test
    void sendsEveryRequestWhileTheFirstIsStillUnanswered() throws Exception {
        CountDownLatch all = new CountDownLatch(20);
        try (FakeServer server = new FakeServer(n -> {
            all.countDown();
            all.await(); // no reply to anyone until all 20 have come
            return OK;
        }); LoadClient client = server.client(20_000)) {
            LoadClient.Step step = client.run(new String[] {"/"}, 1000, 20);
            assertEquals(20, count(step, Outcome.OK));
            assertEquals(20, step.connectionsOpened(), "none was free");
        }
    }

    @Test
    void latencyCountsFromWhenTheRequestWasDue() throws Exception {
        try (FakeServer server = new FakeServer(n -> OK); LoadClient client = server.client(5000)) {
            // As if the client had been held up for half a second before it could send anything.
            LoadClient.Step late = client.run(new String[] {"/"}, 1000, 10, System.nanoTime() - 500_000_000);
            assertEquals(10, count(late, Outcome.OK));
            for (int i = 0; i < 10; i++) {
                assertTrue(late.lateness()[i] >= 490_000_000, "sent late: " + late.lateness()[i]);
                assertTrue(late.latency()[i] >= late.lateness()[i], "the delay is part of the latency");
            }
            assertTrue(late.sentPerSecond() < 25, "10 requests in over 0.5 s, not the 1,000 a second asked for");
        }
    }

    @Test
    void aServerThatHangsUpIsAskedOnceAndCounted() throws Exception {
        try (FakeServer server = new FakeServer(n -> null); LoadClient client = server.client(5000)) {
            LoadClient.Step step = client.run(new String[] {"/"}, 1000, 10);
            assertEquals(10, count(step, Outcome.CLOSED_WITHOUT_REPLY));
            assertEquals(10, server.requests.get(), "one attempt each");
        }
        // The same on a connection that has already worked, where the JDK's client would try again.
        try (FakeServer server = new FakeServer(n -> n == 1 ? OK : null); LoadClient client = server.client(5000)) {
            assertEquals(Outcome.OK, client.get("/").outcome());
            assertEquals(Outcome.CLOSED_WITHOUT_REPLY, client.get("/").outcome());
            assertEquals(2, server.requests.get());
        }
    }

    @Test
    void eachFailureHasItsOwnCount() throws Exception {
        assertEquals(Outcome.BUSY, outcome("HTTP/1.1 503 Service Unavailable\r\nContent-Length: 2\r\n\r\nno"));
        assertEquals(Outcome.OTHER, outcome("HTTP/1.1 500 Internal Server Error\r\nContent-Length: 2\r\n\r\nno"));
        try (FakeServer server = new FakeServer(n -> {
            Thread.sleep(60_000);
            return OK;
        }); LoadClient client = server.client(100)) {
            assertEquals(Outcome.TIMED_OUT, client.get("/").outcome());
        }
        try (FakeServer server = new FakeServer(n -> n == 1 ? "HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nhalf" : null);
                LoadClient client = server.client(100)) {
            assertEquals(Outcome.TIMED_OUT, client.get("/").outcome(), "the rest never came");
        }
        int nobody;
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            nobody = taken.getLocalPort();
        }
        try (LoadClient client = new LoadClient(nobody, 1000)) {
            LoadClient.Step step = client.run(new String[] {"/"}, 1000, 3);
            assertEquals(3, count(step, Outcome.COULD_NOT_CONNECT));
            assertEquals(0, step.connectionsOpened());
        }
        // Not a whole reply with a length: counted, and never taken for a success.
        try (FakeServer server = new FakeServer(n -> "HTTP/1.1 200 OK\r\n\r\n"); LoadClient client = server.client(1000)) {
            assertEquals(3, count(client.run(new String[] {"/"}, 1000, 3), Outcome.OTHER));
        }
    }

    private static Outcome outcome(String reply) throws Exception {
        try (FakeServer server = new FakeServer(n -> reply); LoadClient client = server.client(5000)) {
            return client.get("/").outcome();
        }
    }

    @Test
    void reusesAFreeConnectionUnlessTheServerSaysNo() throws Exception {
        assertEquals(1, opened(OK));
        assertEquals(5, opened(OK.replace("\r\n\r\n", "\r\nConnection: close\r\n\r\n")));
    }

    /** Connections used for five requests, one after another. */
    private static int opened(String reply) throws Exception {
        try (FakeServer server = new FakeServer(n -> reply); LoadClient client = server.client(5000)) {
            int opened = 0;
            for (int i = 0; i < 5; i++) {
                opened += client.run(new String[] {"/"}, 1000, 1).connectionsOpened();
            }
            return opened;
        }
    }

    @Test
    void aRatePassesWithUnderOnePerCentFailedAndOnlyIfTheClientKeptUp() {
        assertEquals(Verdict.PASSED, LoadTest.judge(1000, 1000, 0.99, 1, 99, 30_000, 299));
        assertEquals(Verdict.FAILED, LoadTest.judge(1000, 1000, 0.99, 1, 99, 30_000, 300), "exactly 1%");
        assertEquals(Verdict.CLIENT_BEHIND, LoadTest.judge(1000, 1000, 1, 1, 99, 30_000, 0));
        assertEquals(Verdict.CLIENT_BEHIND, LoadTest.judge(1000, 989, 0.1, 1, 99, 30_000, 30_000), "not the service's");
    }

    @Test
    void aClimbTriesAFailedRateOnceMoreAndStopsWhenItFailsAgain() throws Exception {
        List<String> tried = new ArrayList<>();
        Climb climb = LoadTest.climb(600, 200, 4000, (rate, attempt) -> {
            tried.add(rate + "/" + attempt);
            return rate == 1200 || rate == 800 && attempt == 1 ? Verdict.FAILED : Verdict.PASSED;
        });
        assertEquals(new Climb(1000, "failures"), climb);
        assertEquals(List.of("600/1", "800/1", "800/2", "1000/1", "1200/1", "1200/2"), tried);

        assertEquals(new Climb(600, "client"), LoadTest.climb(600, 200, 4000,
                (rate, attempt) -> rate == 800 ? Verdict.CLIENT_BEHIND : Verdict.PASSED));
        assertEquals(new Climb(0, "failures"), LoadTest.climb(600, 200, 4000, (rate, attempt) -> Verdict.FAILED));
        assertEquals(new Climb(4000, "highest rate tried"),
                LoadTest.climb(600, 200, 4000, (rate, attempt) -> Verdict.PASSED));
    }

    @Test
    void readsProcessorTimeAsPsWritesIt() {
        assertEquals(2.66, LoadTest.seconds("0:02.66"), 1e-9);
        assertEquals(125 * 60 + 1.5, LoadTest.seconds("125:01.50"), 1e-9);
        assertEquals(3600 + 2 * 60 + 3, LoadTest.seconds("01:02:03"), 1e-9);
        assertEquals(2 * 86400 + 3600 + 2 * 60 + 3, LoadTest.seconds("2-01:02:03"), 1e-9);
    }

    /** The commands the script runs, against the real service on the test graph. */
    @Test
    void loadsTheRealServiceAndRefusesAWrongAnswer(@TempDir Path dir) throws Exception {
        String graphFile = dir.resolve("cbd.graph").toString();
        String pairs = dir.resolve("pairs.json").toString();
        String answers = dir.resolve("answers.json").toString();
        assertEquals(0, run("build-graph", "--edges", "src/test/resources/fixture/cbd.edges.tsv", "--out", graphFile));
        assertEquals(0, run("load-pairs", "--graph", graphFile, "--pairs", "20", "--out", pairs));
        assertEquals(0, run("route", "--graph", graphFile, "--file", pairs, "--out", answers));
        Graph graph = Graph.load(Path.of(graphFile));
        SearchRouter right = SearchRouter.aStar(graph);

        // Generous limits on the client: this checks the plumbing, not this machine.
        String[] options = {"--answers", answers, "--seconds", "1", "--warmup-seconds", "1", "--warmup-rate", "20",
            "--max-late-millis", "10000", "--min-sent-percent", "1", "--server-pid", String.valueOf(ProcessHandle.current().pid())};
        Path out = dir.resolve("climb.json");
        assertEquals(0, load(graph, right, options, "--climb", "20:20:40", "--again", "20", "--out", out.toString()));
        JsonNode result = Output.read(out);
        assertEquals(40, result.at("/climb/top").asInt());
        assertEquals(3, result.get("steps").size(), "two rates, then the first again");
        assertTrue(result.at("/steps/2/repeat").asBoolean());
        JsonNode step = result.at("/steps/1");
        assertEquals(40, step.at("/requests").asInt());
        assertEquals(40, step.at("/ok").asInt());
        assertTrue(step.at("/latencyMillis/p50").asDouble() > 0, step.toString());
        assertTrue(step.has("serverCores"), step.toString());
        assertEquals("seed 1 pair 0", result.at("/firstPair").asText());
        assertEquals(0, load(graph, right, options, "--rates", "20", "--ask", "health"));

        Router wrong = (from, to) -> right.route(from, to).map(route -> new Router.Route(route.millis() + 1,
                route.meters(), route.work(), route.latE7(), route.lonE7()));
        Path bad = dir.resolve("bad.json");
        assertEquals(1, load(graph, wrong, options, "--rates", "20", "--out", bad.toString()));
        assertEquals(20, Output.read(bad).at("/steps/0/wrongAnswers").asInt());
        assertTrue(Output.read(bad).at("/problem").asText().contains("seed 1 pair 0"));

        // A service that cannot answer fails the rate; that is a result, unless the rate must pass.
        Router broken = (from, to) -> {
            throw new IllegalStateException("broken");
        };
        assertEquals(0, load(graph, broken, options, "--rates", "20", "--out", bad.toString()));
        assertEquals(20, Output.read(bad).at("/steps/0/failures/other").asInt());
        assertFalse(Output.read(bad).at("/steps/0/latencyMillis").has("p50"), "no success to time");
        assertEquals(1, load(graph, broken, options, "--rates", "20", "--must-pass", "--out", bad.toString()));
        assertTrue(Output.read(bad).at("/problem").asText().startsWith("20 requests a second did not pass"));
    }

    @Test
    void refusesOptionsThatCannotWork(@TempDir Path dir) {
        for (String[] bad : new String[][] {{"--ask", "fastest", "--rates", "5"}, {}, {"--rates", "5", "--climb", "1:1:2"},
            {"--climb", "600:200"}, {"--climb", "600:0:4000"}, {"--rates", "0"}, {"--rates", "5", "--seconds", "0"},
            {"--rates", "5"}}) { // the last has no answers file
            String[] args = concat(new String[] {"load-test", "--port", "1", "--answers", dir + "/none.json"}, bad);
            assertEquals(2, run(args), Arrays.toString(bad));
        }
    }

    private static int load(Graph graph, Router router, String[] options, String... more) throws Exception {
        RouteService service = new RouteService(new RoadIndex(graph), Map.of("astar", router),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 4, 16,
                new PrintStream(OutputStream.nullOutputStream()));
        ObjectNode about = Output.JSON.createObjectNode();
        service.start(about);
        try {
            return run(concat(concat(new String[] {"load-test", "--port", String.valueOf(service.port())}, options), more));
        } finally {
            service.stop(5);
        }
    }

    private static String[] concat(String[] first, String[] second) {
        String[] both = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, both, first.length, second.length);
        return both;
    }

    private static int run(String... args) {
        return Main.commandLine().setErr(new PrintWriter(new StringWriter())).execute(args);
    }
}
