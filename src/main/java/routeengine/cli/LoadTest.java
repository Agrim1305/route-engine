package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.cli.LoadClient.Outcome;

/**
 * Loads a running service at fixed rates and reports latency, failures and what both sides used. Every
 * answer is compared with the one {@code pfx route} gave. Exit 1 if one differs, if the service counted
 * other replies than arrived here, or if a rate that --must-pass did not.
 */
@Command(name = "load-test", description = "Send route requests to a running service at fixed rates.",
        showDefaultValues = true)
final class LoadTest implements Callable<Integer> {
    enum Verdict { PASSED, FAILED, CLIENT_BEHIND }

    /** How a climb ended: the last rate that passed (0 if none did), and what stopped it. */
    record Climb(int top, String stoppedBy) {}

    interface Attempt {
        Verdict at(int rate, int attempt) throws IOException, InterruptedException;
    }

    private static final class CheckFailed extends RuntimeException {
        CheckFailed(String message) {
            super(message);
        }
    }

    @Option(names = "--port", required = true, description = "Of the service, on this computer.") int port;
    @Option(names = "--answers", required = true,
            description = "What pfx route made of a load-pairs file. Its first half is for warming up.") Path answersFile;
    @Option(names = "--ask", defaultValue = "astar", description = "astar, dijkstra or health.") String ask;
    @Option(names = "--rates", split = ",", description = "Requests a second, one step each.") List<Integer> rates;
    @Option(names = "--climb", split = ":", description = "from:by:to. Go up until a rate fails twice.")
    List<Integer> climb;
    @Option(names = "--again", defaultValue = "0", description = "After a climb, a rate to repeat if it was reached.")
    int again;
    @Option(names = "--seconds", defaultValue = "30", description = "At each rate.") int seconds;
    @Option(names = "--warmup-seconds", defaultValue = "30") int warmupSeconds;
    @Option(names = "--warmup-rate", defaultValue = "500") int warmupRate;
    @Option(names = "--timeout-millis", defaultValue = "2000") int timeoutMillis;
    @Option(names = "--max-late-millis", defaultValue = "1", description = "99%% of requests must leave sooner "
            + "than this after they are due, or the client has fallen behind.") double maxLateMillis;
    @Option(names = "--min-sent-percent", defaultValue = "99", description = "Of the rate asked for, or the client "
            + "has fallen behind.") double minSentPercent;
    @Option(names = "--must-pass", description = "Exit 1 if any rate does not pass.") boolean mustPass;
    @Option(names = "--server-pid", description = "To record the processor time it uses.") Long serverPid;
    @Option(names = "--out", description = "Save the result as JSON.") Path out;
    @Option(names = "--json") boolean json;

    private JsonNode questions;
    private int half;
    private String[] paths;

    @Override
    public Integer call() throws IOException, InterruptedException {
        checkOptions();
        questions = Output.checkRoutes(Output.read(answersFile).path("routes"), answersFile);
        half = questions.size() / 2;
        paths = new String[questions.size()];
        for (int i = 0; i < paths.length; i++) {
            paths[i] = path(questions.get(i));
        }

        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of("pfx load-test --port " + port + " --answers " + answersFile + " --ask " + ask
                + (rates == null ? "" : " --rates " + join(rates, ",")) + (climb == null ? "" : " --climb " + join(climb, ":"))
                + " --again " + again + " --seconds " + seconds + " --warmup-seconds " + warmupSeconds
                + " --warmup-rate " + warmupRate + " --timeout-millis " + timeoutMillis
                + " --max-late-millis " + maxLateMillis + " --min-sent-percent " + minSentPercent
                + (mustPass ? " --must-pass" : "")
                + (serverPid == null ? "" : " --server-pid " + serverPid) + (out == null ? "" : " --out " + out)));
        result.put("ask", ask);
        result.put("pairs", paths.length - half);
        result.put("firstPair", questions.get(half).get("name").asText()); // it says the seed
        result.put("maxLateMillis", maxLateMillis).put("minSentPercent", minSentPercent);
        ArrayNode steps = result.putArray("steps");
        String problem = null;
        try (LoadClient client = new LoadClient(port, timeoutMillis)) {
            LoadClient.Step warmUp = client.run(Arrays.copyOf(paths, half), warmupRate, warmupRate * warmupSeconds);
            result.putObject("warmUp").put("requests", warmUp.replies().length)
                    .put("failed", warmUp.replies().length - count(warmUp, Outcome.OK));
            if (rates != null) {
                for (int rate : rates) {
                    if (step(client, steps.addObject(), rate, 1) != Verdict.PASSED && mustPass) {
                        throw new CheckFailed(rate + " requests a second did not pass: " + describe(steps));
                    }
                }
            } else {
                Climb reached = climb(climb.get(0), climb.get(1), climb.get(2),
                        (rate, attempt) -> step(client, steps.addObject(), rate, attempt));
                result.putObject("climb").put("top", reached.top).put("stoppedBy", reached.stoppedBy);
                if (again > 0 && reached.top >= again) {
                    step(client, steps.addObject().put("repeat", true), again, 1);
                }
            }
        } catch (CheckFailed e) {
            problem = e.getMessage();
            result.put("problem", problem);
        }
        String summary = problem != null ? "FAILED: " + problem
                : result.has("climb") ? ask + ": " + result.at("/climb/top") + " requests a second passed; then stopped by "
                        + result.at("/climb/stoppedBy").asText() + ". Last step: " + describe(steps)
                : ask + ": " + describe(steps);
        Output.emit(result, summary, json, out);
        return problem == null ? 0 : 1;
    }

    /** Goes up until a rate fails twice running, or the client cannot keep up, which says nothing of the service. */
    static Climb climb(int from, int by, int to, Attempt attempt) throws IOException, InterruptedException {
        int top = 0;
        for (int rate = from; rate <= to; rate += by) {
            Verdict verdict = attempt.at(rate, 1);
            if (verdict == Verdict.FAILED) {
                verdict = attempt.at(rate, 2);
            }
            if (verdict != Verdict.PASSED) {
                return new Climb(top, verdict == Verdict.FAILED ? "failures" : "client");
            }
            top = rate;
        }
        return new Climb(top, "highest rate tried");
    }

    /** The client is judged first: if it was late, the failures may be its own doing. */
    static Verdict judge(int rate, double sentPerSecond, double lateP99Millis, double maxLateMillis,
                         double minSentPercent, int requests, int failed) {
        if (100 * sentPerSecond < minSentPercent * rate || lateP99Millis >= maxLateMillis) {
            return Verdict.CLIENT_BEHIND;
        }
        return failed * 100L < requests ? Verdict.PASSED : Verdict.FAILED;
    }

    private Verdict step(LoadClient client, ObjectNode node, int rate, int attempt)
            throws IOException, InterruptedException {
        String[] asked = Arrays.copyOfRange(paths, half, paths.length);
        node.put("perSecond", rate).put("attempt", attempt);
        node.put("started", Instant.now().toString());
        long[] countedBefore = countedByServer(client);
        double clientBefore = clientSeconds();
        double serverBefore = serverSeconds();
        long begun = System.nanoTime();
        LoadClient.Step step = client.run(asked, rate, rate * seconds);
        double wall = (System.nanoTime() - begun) / 1e9;
        double clientUsed = clientSeconds() - clientBefore;
        double serverUsed = serverSeconds() - serverBefore;
        long[] countedAfter = countedByServer(client);
        node.put("ended", Instant.now().toString());

        int requests = step.replies().length;
        int ok = count(step, Outcome.OK);
        int failed = requests - ok;
        node.put("sentPerSecond", step.sentPerSecond());
        double lateP99 = percentiles(node.putObject("lateMillis"), Arrays.stream(step.lateness()));
        node.put("requests", requests).put("ok", ok);
        ObjectNode failures = node.putObject("failures");
        failures.put("busy503", count(step, Outcome.BUSY));
        failures.put("couldNotConnect", count(step, Outcome.COULD_NOT_CONNECT));
        failures.put("closedWithoutReply", count(step, Outcome.CLOSED_WITHOUT_REPLY));
        failures.put("timedOut", count(step, Outcome.TIMED_OUT));
        failures.put("other", count(step, Outcome.OTHER));
        node.put("failedPercent", 100.0 * failed / requests);
        percentiles(node.putObject("latencyMillis"), IntStream.range(0, requests)
                .filter(i -> step.replies()[i].outcome() == Outcome.OK).mapToLong(i -> step.latency()[i]));
        node.put("connectionsOpened", step.connectionsOpened());
        node.put("clientCores", clientUsed / wall);
        if (serverPid != null) {
            node.put("serverCores", serverUsed / wall);
        }
        Verdict verdict = judge(rate, step.sentPerSecond(), lateP99, maxLateMillis, minSentPercent,
                requests, failed);
        node.put("verdict", verdict.name());

        compareAnswers(step, node);
        // The service may have answered requests that this side had given up on, but no others.
        long unseenOk = countedAfter[0] - countedBefore[0] - ok;
        long unseenBusy = countedAfter[1] - countedBefore[1] - count(step, Outcome.BUSY);
        int gaveUp = failed - count(step, Outcome.BUSY);
        if (unseenOk < 0 || unseenBusy < 0 || unseenOk + unseenBusy > gaveUp) {
            throw new CheckFailed("the service's own counts do not match: it sent " + unseenOk + " more 200s and "
                    + unseenBusy + " more 503s than arrived, and " + gaveUp + " requests got neither");
        }
        return verdict;
    }

    private void compareAnswers(LoadClient.Step step, ObjectNode node) throws IOException {
        int wrong = 0;
        String first = null;
        for (int i = 0; i < step.replies().length; i++) {
            if (step.replies()[i].outcome() != Outcome.OK) {
                continue;
            }
            JsonNode got = Output.JSON.readTree(step.replies()[i].body());
            JsonNode asked = questions.get(half + i % (paths.length - half));
            boolean right = ask.equals("health") ? got.path("status").asText().equals("ok")
                    : List.of("millis", "fromSnapped", "toSnapped").stream()
                            .allMatch(name -> asked.has(name) && asked.get(name).equals(got.get(name)));
            if (!right && wrong++ == 0) {
                first = asked.get("name").asText() + ": expected " + asked + ", got " + got;
            }
        }
        node.put("wrongAnswers", wrong);
        if (wrong > 0) {
            throw new CheckFailed(wrong + " wrong answers. " + first);
        }
    }

    /** 200s and 503s the service says it has sent for what we ask. */
    private long[] countedByServer(LoadClient client) throws IOException {
        LoadClient.Reply reply = client.get("/metrics");
        if (reply.outcome() != Outcome.OK) {
            throw new IOException("no answer from /metrics on port " + port + ": " + reply.outcome());
        }
        String text = new String(reply.body(), StandardCharsets.UTF_8);
        long[] counts = new long[2];
        for (int i = 0; i < 2; i++) {
            Matcher line = Pattern.compile("(?m)^route_engine_requests_total\\{path=\"" + (ask.equals("health") ? "/health"
                    : "/route") + "\",status=\"" + (i == 0 ? 200 : 503) + "\"} (\\d+)$").matcher(text);
            counts[i] = line.find() ? Long.parseLong(line.group(1)) : 0;
        }
        return counts;
    }

    private String path(JsonNode question) throws IOException {
        if (ask.equals("health")) {
            return "/health";
        }
        if (!question.path("millis").isNumber()) {
            throw new IOException(answersFile + ": " + question.get("name").asText() + " has no answer to compare with");
        }
        JsonNode from = question.get("from");
        JsonNode to = question.get("to");
        return "/route?from=" + from.get(0) + "," + from.get(1) + "&to=" + to.get(0) + "," + to.get(1)
                + "&algorithm=" + ask;
    }

    private void checkOptions() {
        if (!List.of("astar", "dijkstra", "health").contains(ask)) {
            throw new IllegalArgumentException("--ask must be astar, dijkstra or health, not " + ask);
        }
        if ((rates == null) == (climb == null)) {
            throw new IllegalArgumentException("give one of --rates and --climb");
        }
        if (climb != null && climb.size() != 3) {
            throw new IllegalArgumentException("--climb must be from:by:to, such as 600:200:4000");
        }
        for (int rate : rates == null ? climb : rates) {
            Main.atLeast(1, rates == null ? "--climb" : "--rates", rate);
        }
        Main.atLeast(1, "--seconds", seconds);
        Main.atLeast(1, "--warmup-seconds", warmupSeconds);
        Main.atLeast(1, "--warmup-rate", warmupRate);
        Main.atLeast(1, "--timeout-millis", timeoutMillis);
    }

    private static int count(LoadClient.Step step, Outcome outcome) {
        return (int) Arrays.stream(step.replies()).filter(reply -> reply.outcome() == outcome).count();
    }

    /** Adds p50, p95, p99 and max in milliseconds, or nothing if there are no values. Returns the p99. */
    private static double percentiles(ObjectNode node, LongStream nanos) {
        double[] millis = nanos.mapToDouble(n -> n / 1e6).toArray();
        if (millis.length == 0) {
            return 0;
        }
        double p99 = QueryBench.percentile(millis, 0.99);
        node.put("p50", QueryBench.percentile(millis, 0.5)).put("p95", QueryBench.percentile(millis, 0.95))
                .put("p99", p99).put("max", QueryBench.percentile(millis, 1));
        return p99;
    }

    private static double clientSeconds() {
        return ((com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean())
                .getProcessCpuTime() / 1e9;
    }

    /** Asks ps, because on macOS Java cannot see the processor time of another process. */
    private double serverSeconds() throws IOException {
        if (serverPid == null) {
            return 0;
        }
        Process ps = new ProcessBuilder("ps", "-o", "cputime=", "-p", serverPid.toString()).start();
        String time = new String(ps.getInputStream().readAllBytes(), StandardCharsets.US_ASCII).strip();
        if (time.isEmpty()) {
            throw new IllegalArgumentException("--server-pid " + serverPid + " is not running");
        }
        return seconds(time);
    }

    /** [[days-]hours:]minutes:seconds. macOS gives hundredths; Linux gives whole seconds. */
    static double seconds(String time) {
        double seconds = 0;
        String[] parts = time.split("[-:]");
        for (int i = 0; i < parts.length; i++) {
            seconds = seconds * (parts.length - i == 3 && i > 0 ? 24 : 60) + Double.parseDouble(parts[i]);
        }
        return seconds;
    }

    private static String describe(ArrayNode steps) {
        JsonNode last = steps.get(steps.size() - 1);
        return String.format(Locale.ROOT, "%s a second %s, %.2f%% failed, p50 %.2f p95 %.2f p99 %.2f ms, sent p99 %.2f ms late",
                last.get("perSecond"), last.get("verdict").asText(), last.get("failedPercent").asDouble(),
                last.at("/latencyMillis/p50").asDouble(), last.at("/latencyMillis/p95").asDouble(),
                last.at("/latencyMillis/p99").asDouble(), last.at("/lateMillis/p99").asDouble());
    }

    private static String join(List<Integer> numbers, String separator) {
        return String.join(separator, numbers.stream().map(String::valueOf).toList());
    }
}
