package routeengine.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import routeengine.graph.TestGraphs;
import routeengine.route.RoadIndex;

/**
 * The JDK's server reads its settings once, when the first server in a JVM is created, so setting them
 * late does nothing and says nothing. This asks the server itself what it is using, in a fresh JVM.
 */
class ServerSettingsTest {
    @Test
    @Timeout(60)
    void theSettingsAreOnBeforeTheServerIsCreated() throws Exception {
        Process jvm = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "--add-opens", "jdk.httpserver/sun.net.httpserver=ALL-UNNAMED",
                "-cp", System.getProperty("java.class.path"), ServerSettingsTest.class.getName())
                .redirectErrorStream(true).start();
        String output = new String(jvm.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        assertEquals(0, jvm.waitFor(), output);
        assertEquals("nodelay true, connections 200, request 10 s, reply 10 s", output);
    }

    /** Run in the fresh JVM. */
    public static void main(String[] args) throws Exception {
        new RouteService(new RoadIndex(TestGraphs.deadEnd()), Map.of(),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1, 1, null, System.out);
        System.out.println("nodelay " + inUse("noDelay") + ", connections " + inUse("getMaxConnections")
                + ", request " + inUse("getMaxReqTime") + " s, reply " + inUse("getMaxRspTime") + " s");
        System.exit(0);
    }

    private static Object inUse(String getter) throws ReflectiveOperationException {
        Method method = Class.forName("sun.net.httpserver.ServerConfig").getDeclaredMethod(getter);
        method.setAccessible(true);
        return method.invoke(null);
    }
}
