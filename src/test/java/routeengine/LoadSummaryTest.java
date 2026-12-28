package routeengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Runs scripts/summarise_load.py on made-up runs whose answers can be worked out. */
class LoadSummaryTest {
    @TempDir Path dir;

    private record Run(int exit, String output) {}

    private static Run python(String... args) throws Exception {
        List<String> command = new ArrayList<>(List.of("python3", "-I", "scripts/summarise_load.py"));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(p.waitFor(), output);
    }

    private JsonNode part(String name) throws Exception {
        Run run = python("part", name, dir.toString(), "c");
        assertEquals(0, run.exit, run.output);
        return summary(name);
    }

    private JsonNode summary(String name) throws Exception {
        return new ObjectMapper().readTree(dir.resolve(name + ".json").toFile());
    }

    private void write(String name, String fields, String... steps) throws Exception {
        Path file = dir.resolve(name + ".json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "{\"run\":{\"commit\":\"c\"}," + fields + "\"steps\":[" + String.join(",", steps) + "]}");
    }

    /** One step; its p95 and p99 are twice and three times its p50. */
    private static String step(int rate, String verdict, double p50) {
        return "{\"perSecond\":" + rate + ",\"verdict\":\"" + verdict + "\",\"failedPercent\":0,\"requests\":200,"
                + "\"sentPerSecond\":1,\"lateMillis\":{},\"clientCores\":1,\"serverCores\":1,\"failures\":{\"busy503\":"
                + (verdict.equals("FAILED") ? 10 : 0) + "},\"latencyMillis\":{\"p50\":" + p50 + ",\"p95\":" + 2 * p50
                + ",\"p99\":" + 3 * p50 + "},\"waitMillis\":{\"p50\":0,\"p95\":" + p50 + ",\"p99\":" + p50 + "}}";
    }

    private static String repeat(int rate, double p50) {
        return step(rate, "PASSED", p50).replaceFirst("\\{", "{\"repeat\":true,");
    }

    /** Noise with a 10% gap, so 20% is allowed, and a client that manages 4,000. */
    @BeforeEach
    void noiseAndHealth() throws Exception {
        double[] p50s = {1.0, 1.05, 0.95, 1.0, 1.0};
        for (int i = 0; i < 5; i++) {
            write("noise/astar-" + (i + 1), "", step(1000, "PASSED", p50s[i]));
        }
        write("health/health-1", "", step(2000, "PASSED", 1), step(4000, "PASSED", 1));
        assertEquals(20, part("noise").at("/p50/allowedPercent").asDouble(), 1e-9);
        assertEquals(4000, part("health").at("/top").asInt());
    }

    @Test
    void quietNoiseStillAllowsFivePerCentAndABadRunCannotBeUsed() throws Exception {
        for (int i = 1; i <= 5; i++) {
            write("noise/astar-" + i, "", step(1000, "PASSED", 1));
        }
        assertEquals(5, part("noise").at("/p95/allowedPercent").asDouble());
        write("noise/astar-3", "", step(1000, "CLIENT_BEHIND", 1));
        assertTrue(python("part", "noise", dir.toString(), "c").output.contains("cannot be judged"));
        write("noise/astar-3", "\"problem\":\"4 wrong answers\",", step(1000, "PASSED", 1));
        assertTrue(python("part", "noise", dir.toString(), "c").output.contains("4 wrong answers"));
    }

    private void check(double same, double slowed) throws Exception {
        for (int i = 1; i <= 3; i++) {
            write("check/base-" + i, "", step(1000, "PASSED", 1));
            // The middle run decides, so one odd run must not.
            write("check/same-" + i, "", step(1000, "PASSED", i == 1 ? 9 : same));
            write("check/slowed-" + i, "", step(1000, "PASSED", i == 1 ? 0.1 : slowed));
        }
    }

    @Test
    void theCheckWorksOnlyIfTheSameCommitPassesAndTheSlowedOneFails() throws Exception {
        check(1.19, 1.21);
        JsonNode worked = part("check");
        assertFalse(worked.at("/same/tooSlow").asBoolean());
        assertTrue(worked.at("/slowed/tooSlow").asBoolean());
        assertEquals(21, worked.at("/slowed/p50/slowerPercent").asDouble(), 1e-6);
        assertEquals("ok", python("state", "check", dir.toString(), "c").output.strip());
        assertEquals("missing", python("state", "check", dir.toString(), "another").output.strip());

        for (double[] bad : new double[][] {{1, 1.19}, {1.21, 1.5}}) { // missed, and a false alarm
            check(bad[0], bad[1]);
            assertEquals(1, python("part", "check", dir.toString(), "c").exit);
            assertEquals("bad", python("state", "check", dir.toString(), "c").output.strip(), "kept, not run again");
        }
    }

    /** Three runs of an algorithm, each passing every 200 up to its top rate, with one p50 throughout. */
    private void climbs(String name, String stoppedBy, int[] tops, double... p50s) throws Exception {
        for (int i = 0; i < 3; i++) {
            double p50 = p50s[i];
            List<String> steps = new ArrayList<>();
            for (int rate = 600; rate <= tops[i]; rate += 200) {
                steps.add(step(rate, "PASSED", p50));
            }
            steps.add(step(tops[i] + 200, "FAILED", 9));
            steps.add(step(tops[i] + 200, "FAILED", 9));
            steps.add(repeat(1000, i == 2 ? 1.21 * p50 : 1.19 * p50));
            write("climb/" + name + "-" + (i + 1), "\"climb\":{\"top\":" + tops[i] + ",\"stoppedBy\":\"" + stoppedBy
                    + "\"},", steps.toArray(String[]::new));
        }
    }

    @Test
    void theMiddleRunIsTheHeadlineAndHeatIsMarked() throws Exception {
        climbs("astar", "failures", new int[] {2000, 1600, 1800}, 1, 1, 1);
        climbs("dijkstra", "failures", new int[] {1400, 1400, 1200}, 1, 1, 1);
        JsonNode climb = part("climb");
        assertEquals(1800, climb.at("/astar/middle/top").asInt());
        assertEquals(3, climb.at("/astar/middle/latencyMillis/p99").asDouble(), "at that rate, not the failed one");
        assertEquals(1600, climb.at("/astar/lowestTop").asInt());
        assertEquals("astar", climb.at("/default").asText());
        assertTrue(climb.at("/why").asText().contains("above Dijkstra's highest"));
        assertEquals(1200, climb.at("/highestRateAllPassed/perSecond").asInt());
        assertFalse(climb.at("/astar/runs/0/heat/affected").asBoolean(), "19% slower, 20% allowed");
        assertTrue(climb.at("/astar/runs/2/heat/affected").asBoolean(), "21% slower");
        assertTrue(climb.at("/clientManagedMoreOnHealth").asBoolean());
        assertEquals("1800,2250", python("queue-rates", dir.toString()).output.strip());
    }

    @Test
    void theDefaultChangesOnlyOnAClearDifference() throws Exception {
        int[] equal = {1400, 1400, 1400};
        climbs("astar", "failures", equal, 1, 1.1, 1.2); // p99s 3 to 3.6: the runs differ by 0.6
        climbs("dijkstra", "failures", equal, 0.95, 0.95, 0.95); // 0.45 lower than A*'s middle
        assertDefault("astar", "a tie");
        climbs("dijkstra", "failures", equal, 0.8, 0.8, 0.8); // 0.9 lower
        assertDefault("dijkstra", "lower p99");
        climbs("dijkstra", "failures", new int[] {1600, 1600, 1600}, 9, 9, 9);
        assertDefault("dijkstra", "above A*'s highest");
        // If the client stopped A*, its real top rate is not known to be lower.
        climbs("astar", "client", equal, 1, 1, 1);
        assertDefault("astar", "lower p99");
    }

    /** What happened in the real run: the top rates were apart, but the client had ended one of the lower runs. */
    @Test
    void neverSaysTheTopRatesOverlapWhenTheyDoNot() throws Exception {
        climbs("astar", "failures", new int[] {1800, 1800, 1800}, 1, 1, 1);
        climbs("dijkstra", "client", new int[] {1200, 1200, 1200}, 2, 2, 2);
        assertDefault("astar", "the client ended a run with a lower top rate, so the top rates do not decide; it has the lower p99");
        climbs("dijkstra", "client", new int[] {1200, 1200, 1200}, 1, 1, 1);
        assertDefault("astar", "the client ended a run with a lower top rate, so the top rates do not decide; the p99s differ by no more");
        climbs("dijkstra", "client", new int[] {1800, 1800, 1800}, 2, 2, 2);
        assertDefault("astar", "the top rates overlap; it has the lower p99");
    }

    private void assertDefault(String name, String why) throws Exception {
        JsonNode climb = part("climb");
        assertEquals(name, climb.at("/default").asText());
        assertTrue(climb.at("/why").asText().contains(why), climb.at("/why").asText());
    }

    @Test
    void queueSizesReportWaitingAndRefusals() throws Exception {
        assertTrue(python("part", "queue", dir.toString(), "c").output.contains("run the climb part first"));
        climbs("astar", "failures", new int[] {1600, 1600, 1600}, 1, 1, 1);
        climbs("dijkstra", "failures", new int[] {1200, 1200, 1200}, 1, 1, 1);
        part("climb");
        for (int size : new int[] {4, 16, 64}) {
            for (int run = 1; run <= 3; run++) {
                write("queue/queue" + size + "-" + run, "", step(1600, "PASSED", size), step(2000, "FAILED", run));
            }
        }
        JsonNode queue = part("queue");
        assertEquals(64, queue.at("/sizes/64/0/waitMillis/p99").asDouble());
        assertEquals(2000, queue.at("/sizes/4/1/perSecond").asInt());
        assertEquals(5, queue.at("/sizes/4/1/busyPercent").asDouble(), "10 of 200");
        assertEquals(2, queue.at("/sizes/4/1/waitMillis/p95").asDouble(), "the middle run");
    }

    @Test
    void logsAreCountedInTheStepTheyBelongTo() throws Exception {
        write("one", "", "{\"started\":\"2026-12-25T00:00:10Z\",\"ended\":\"2026-12-25T00:00:20.5Z\"}",
                "{\"started\":\"2026-12-25T00:00:21Z\",\"ended\":\"2026-12-25T00:00:31Z\"}");
        String request = "{\"time\":\"2026-12-25T00:00:%s\",\"path\":\"/route\",\"status\":200,\"waitMillis\":%s}\n";
        Files.writeString(dir.resolve("log"), "{\"event\":\"start\",\"queue\":16}\n" + request.formatted("09.9Z", 99)
                + request.formatted("10.000001Z", 1) + request.formatted("20.123456Z", 3)
                + "{\"time\":\"2026-12-25T00:00:15Z\",\"path\":\"/route\",\"status\":503}\n"
                + request.formatted("25Z", 7) + "{\"event\":\"stop\"}\n");
        Files.writeString(dir.resolve("gc"), "[2026-12-25T00:00:01.000+0000] Using G1\n"
                + "[2026-12-25T00:00:09.000+0000] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 9M->1M(20M) 50.000ms\n"
                + "[2026-12-25T00:00:12.000+0000] GC(1) Pause Young (Normal) (G1 Evacuation Pause) 9M->1M(20M) 1.500ms\n"
                + "[2026-12-25T00:00:13.000+0000] GC(2) Concurrent Mark Cycle 80.000ms\n"
                + "[2026-12-25T00:00:20.400+0000] GC(3) Pause Remark 9M->1M(20M) 0.250ms\n");
        Run run = python("run", dir + "/one.json", dir + "/log", dir + "/gc", dir + "/gc");
        assertEquals(0, run.exit, run.output);
        JsonNode one = summary("one");
        assertEquals(16, one.at("/server/queue").asInt());
        assertEquals(2, one.at("/steps/0/serverGc/pauses").asInt());
        assertEquals(1.75, one.at("/steps/0/serverGc/totalMillis").asDouble());
        assertEquals(1.5, one.at("/steps/0/serverGc/longestMillis").asDouble());
        assertEquals(1, one.at("/steps/0/waitMillis/p50").asDouble());
        assertEquals(3, one.at("/steps/0/waitMillis/p99").asDouble());
        assertEquals(0, one.at("/steps/1/clientGc/pauses").asInt());
        assertEquals(7, one.at("/steps/1/waitMillis/p50").asDouble());
    }

    /** The figures in the docs come from these summaries, so they must still follow from the saved runs. */
    @Test
    void theSavedSummariesFollowFromTheSavedRuns() throws Exception {
        Path saved = Path.of("results/load");
        try (Stream<Path> files = Files.walk(saved)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path copy = dir.resolve("saved").resolve(saved.relativize(file));
                Files.createDirectories(copy.getParent());
                Files.copy(file, copy);
            }
        }
        ObjectMapper json = new ObjectMapper();
        String copies = dir.resolve("saved").toString();
        String commit = json.readTree(saved.resolve("climb.json").toFile()).at("/commit").asText();
        for (String part : new String[] {"noise", "health", "climb", "queue", "check"}) {
            Run run = python("part", part, copies, commit);
            assertEquals(0, run.exit, run.output);
            assertEquals(Files.readString(saved.resolve(part + ".json")), Files.readString(Path.of(copies, part + ".json")));
        }
        Path report = dir.resolve("report.json");
        Run run = python("report", copies, commit, report.toString());
        assertEquals(0, run.exit, run.output);
        assertEquals(Files.readString(Path.of("results/load-report.json")), Files.readString(report));

        // Counted here a second way.
        long checked = 0;
        for (String part : new String[] {"noise", "climb", "queue", "check"}) {
            try (Stream<Path> files = Files.list(saved.resolve(part))) {
                for (Path file : files.filter(f -> f.toString().matches(".*-\\d\\.json")).toList()) {
                    for (JsonNode step : json.readTree(file.toFile()).at("/steps")) {
                        checked += step.at("/ok").asLong();
                    }
                }
            }
        }
        assertEquals(checked, json.readTree(report.toFile()).at("/replies/checked").asLong());
    }
}
