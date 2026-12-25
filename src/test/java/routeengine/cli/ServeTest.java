package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.BufferedReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class ServeTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    /** The real program in a JVM of its own, ended the way a terminal or a process manager ends it. */
    @Test
    void startsAnswersAndStopsCleanly(@TempDir Path dir) throws Exception {
        Path graph = buildGraph(dir);
        Process pfx = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("java.class.path"), Main.class.getName(),
                "serve", "--graph", graph.toString(), "--port", "0", "--threads", "2", "--queue", "5")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try (BufferedReader log = pfx.inputReader()) {
            JsonNode start = JSON.readTree(log.readLine());
            assertEquals("start", start.at("/event").asText());
            assertEquals("127.0.0.1", start.at("/host").asText(), "this computer only, unless asked");
            assertEquals(2, start.at("/threads").asInt());
            assertEquals(5, start.at("/queue").asInt());
            assertEquals(Output.sha256(graph), start.at("/graphSha256").asText());
            assertTrue(start.at("/edges").asInt() > 0, start.toString());

            HttpResponse<String> reply = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                    "http://127.0.0.1:" + start.at("/port").asInt()
                            + "/route?from=-34.9285,138.6007&to=-34.9060,138.5940")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, reply.statusCode(), reply.body());

            pfx.toHandle().destroy(); // SIGTERM, as from kill; destroy() would also close the log
            List<String> rest = log.lines().toList();
            assertEquals(2, rest.size(), rest.toString());
            assertEquals("request", JSON.readTree(rest.get(0)).at("/event").asText());
            JsonNode stop = JSON.readTree(rest.get(1));
            assertEquals("stop", stop.at("/event").asText());
            assertTrue(stop.at("/allRequestsFinished").asBoolean());
            assertTrue(pfx.waitFor(10, TimeUnit.SECONDS));
        } finally {
            pfx.destroyForcibly();
        }
    }

    @Test
    void refusesToStartOnABadGraphAndSaysHowToBuildOne(@TempDir Path dir) throws Exception {
        Path good = buildGraph(dir);
        byte[] bytes = Files.readAllBytes(good);
        Path bad = dir.resolve("bad.graph");

        assertRefuses("no such file: " + bad, bad);
        Files.writeString(bad, "short");
        assertRefuses("shorter than a header", bad);
        Files.write(bad, little(bytes).putInt(4, 1).array());
        assertRefuses("an older graph format", bad);
        Files.write(bad, Arrays.copyOf(bytes, bytes.length - 4));
        assertRefuses("does not match the header", bad);
        Files.write(bad, little(bytes).putDouble(24, 20).array());
        assertRefuses("driven faster than the top speed", bad);
        // Header, no nodes, no edges, and the one offset an empty graph has.
        Files.write(bad, little(Arrays.copyOf(bytes, 36))
                .putInt(8, 0).putInt(12, 0).putInt(16, 0).putInt(32, 0).array());
        assertRefuses("the graph has no roads", bad);
    }

    @Test
    void refusesSettingsThatCannotWork(@TempDir Path dir) throws Exception {
        String graph = buildGraph(dir).toString();
        assertTrue(errorFrom("--threads", "0").contains("--threads must be at least 1, not 0"));
        assertTrue(errorFrom("--queue", "0").contains("--queue must be at least 1, not 0"));
        assertTrue(errorFrom("--threads", "4", "--queue", "196").contains("together must be under 200"));
        assertTrue(errorFrom("--port", "70000").contains("70000"));
        try (ServerSocket taken = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            String port = String.valueOf(taken.getLocalPort());
            String error = errorFrom("--graph", graph, "--port", port);
            assertTrue(error.contains("cannot listen on 127.0.0.1 port " + port), error);
        }
    }

    private static ByteBuffer little(byte[] bytes) {
        return ByteBuffer.wrap(bytes.clone()).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static Path buildGraph(Path dir) {
        Path graph = dir.resolve("cbd.graph");
        assertEquals(0, Main.commandLine().execute("build-graph", "--edges",
                "src/test/resources/fixture/cbd.edges.tsv", "--out", graph.toString()));
        return graph;
    }

    private static void assertRefuses(String problem, Path graph) {
        String error = errorFrom("--graph", graph.toString(), "--port", "0");
        assertTrue(error.contains("will not start: ") && error.contains(problem), error);
        assertTrue(error.contains("./pfx build-graph"), error);
    }

    /** What `serve` says when it must exit with 2, which has to be one line. */
    private static String errorFrom(String... options) {
        StringWriter errors = new StringWriter();
        String[] args = Stream.concat(Stream.of("serve"),
                Arrays.stream(options)).toArray(String[]::new);
        assertEquals(2, Main.commandLine().setErr(new PrintWriter(errors)).execute(args), errors.toString());
        assertEquals(1, errors.toString().strip().lines().count(), errors.toString());
        return errors.toString();
    }
}
