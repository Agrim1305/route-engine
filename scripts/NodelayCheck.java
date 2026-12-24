import com.sun.net.httpserver.HttpServer;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Times small replies from the JDK's HTTP server on one reused connection, with
 * sun.net.httpserver.nodelay off and on. The server reads the setting once, so each run is a JVM of its
 * own; off and on take turns. Prints JSON. An indicative check of one setting, not a benchmark.
 *
 * <p>java scripts/NodelayCheck.java > results/nodelay-check.json
 */
public class NodelayCheck {
    private static final int RUNS = 3;
    private static final int WARMUP = 200;
    private static final int REQUESTS = 200;

    public static void main(String[] args) throws Exception {
        if (args.length > 0) {
            System.out.println(medianMillis());
            return;
        }
        List<String> off = new ArrayList<>();
        List<String> on = new ArrayList<>();
        for (int run = 0; run < RUNS; run++) {
            off.add(inFreshJvm(false));
            on.add(inFreshJvm(true));
        }
        System.out.printf(Locale.ROOT, """
                {
                  "command": "java scripts/NodelayCheck.java",
                  "date": "%s",
                  "jdk": "%s",
                  "os": "%s %s",
                  "requestsPerRun": %d,
                  "warmupPerRun": %d,
                  "medianMillisByRun": {"nodelayOff": %s, "nodelayOn": %s}
                }
                """, Instant.now(), System.getProperty("java.runtime.version"), System.getProperty("os.name"),
                System.getProperty("os.version"), REQUESTS, WARMUP, off, on);
    }

    private static String inFreshJvm(boolean nodelay) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(System.getProperty("java.home") + "/bin/java",
                "-Dsun.net.httpserver.nodelay=" + nodelay, "scripts/NodelayCheck.java", "one-run")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        if (process.waitFor() != 0) {
            throw new IOException("a run failed");
        }
        return out;
    }

    private static String medianMillis() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        byte[] body = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
        server.createContext("/", exchange -> {
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        double[] millis = new double[REQUESTS];
        try (Socket socket = new Socket(server.getAddress().getAddress(), server.getAddress().getPort())) {
            socket.setTcpNoDelay(true); // so that only the server's side is being compared
            InputStream in = new BufferedInputStream(socket.getInputStream());
            byte[] request = "GET / HTTP/1.1\r\nHost: localhost\r\n\r\n".getBytes(StandardCharsets.US_ASCII);
            for (int i = -WARMUP; i < REQUESTS; i++) {
                long start = System.nanoTime();
                socket.getOutputStream().write(request);
                String head = "";
                while (!head.endsWith("\r\n\r\n")) {
                    int next = in.read();
                    if (next < 0) {
                        throw new IOException("connection closed");
                    }
                    head += (char) next;
                }
                if (in.readNBytes(body.length).length != body.length) {
                    throw new IOException("short reply");
                }
                if (i >= 0) {
                    millis[i] = (System.nanoTime() - start) / 1e6;
                }
            }
        } finally {
            server.stop(0);
        }
        Arrays.sort(millis);
        return String.format(Locale.ROOT, "%.3f", (millis[REQUESTS / 2 - 1] + millis[REQUESTS / 2]) / 2);
    }
}
