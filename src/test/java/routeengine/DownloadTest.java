package routeengine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs the download step against a local stand-in for Overpass that misbehaves. */
class DownloadTest {
    private static final String TILE = "{\"osm3s\":{\"timestamp_osm_base\":\"2026-01-01T00:00:00Z\"},"
            + "\"elements\":[{\"type\":\"way\",\"id\":1,\"nodes\":[1,2],\"tags\":{\"highway\":\"residential\"}},"
            + "{\"type\":\"node\",\"id\":1,\"lat\":-34.9,\"lon\":138.6},"
            + "{\"type\":\"node\",\"id\":2,\"lat\":-34.901,\"lon\":138.6}]}";
    private static final String TIMED_OUT = "{\"osm3s\":{\"timestamp_osm_base\":\"2026-01-01T00:00:00Z\"},"
            + "\"elements\":[],\"remark\":\"runtime error: Query timed out\"}";

    /** A busy server can answer the whole area with 502 every time while still serving small ones. */
    @Test
    void splitsAnAreaThatKeepsGettingGatewayErrors(@TempDir Path dir) throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String query = URLDecoder.decode(
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8),
                    StandardCharsets.UTF_8);
            requests.incrementAndGet();
            byte[] body = TILE.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(query.contains("(-35.35,138.43,-34.5,139.1)") ? 502 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            Path out = dir.resolve("out.tsv");
            Process p = new ProcessBuilder("python3", "-I", "scripts/prepare_data.py",
                    "--endpoint", "http://127.0.0.1:" + server.getAddress().getPort() + "/api",
                    "--retry-seconds", "0", "--date", "2025-01-01T00:00:00Z",
                    "--raw-dir", dir.resolve("raw").toString(), "--out", out.toString())
                    .redirectErrorStream(true).start();
            String log = new String(p.getInputStream().readAllBytes());
            assertEquals(0, p.waitFor(), "prepare_data.py failed: " + log);
            assertEquals(7, requests.get(), "three tries at the whole area, then four quarters");
        } finally {
            server.stop(0);
        }
    }

    /** 502 once, then a query timeout for the whole area, then each quarter succeeds. */
    @Test
    void retriesAGatewayErrorThenSplitsATimedOutAreaAndDeduplicatesTiles(@TempDir Path dir)
            throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            int n = requests.incrementAndGet();
            byte[] body = (n == 2 ? TIMED_OUT : TILE).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(n == 1 ? 502 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            Path out = dir.resolve("out.tsv");
            Process p = new ProcessBuilder("python3", "-I", "scripts/prepare_data.py",
                    "--endpoint", "http://127.0.0.1:" + server.getAddress().getPort() + "/api",
                    "--retry-seconds", "0", "--date", "2025-01-01T00:00:00Z",
                    "--raw-dir", dir.resolve("raw").toString(), "--out", out.toString())
                    .redirectErrorStream(true).start();
            String log = new String(p.getInputStream().readAllBytes());
            assertEquals(0, p.waitFor(), "prepare_data.py failed: " + log);

            JsonNode report = new ObjectMapper().readTree(dir.resolve("out.tsv.report.json").toFile());
            assertEquals(6, requests.get(), "502, timeout, then four quarters");
            assertEquals(4, report.at("/tiles").size());
            assertEquals(2, report.at("/nodes").asInt(), "the same way in four tiles counts once");
            assertEquals(2, report.at("/directedSegments").asInt());
        } finally {
            server.stop(0);
        }
    }
}
