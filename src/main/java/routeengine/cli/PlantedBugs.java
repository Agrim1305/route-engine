package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Tests the tests: puts each bug from planted-bugs.json into a throwaway copy of the project and
 * requires the named test to fail. The same test must pass on an unmodified copy.
 */
@Command(name = "planted-bugs", description = "Check that the tests catch deliberately planted bugs.")
final class PlantedBugs implements Callable<Integer> {
    private static final Pattern FAILED_TESTS = Pattern.compile("Tests run: \\d+, (Failures: [1-9]|Failures: \\d+, Errors: [1-9])");

    @Option(names = "--bugs", defaultValue = "planted-bugs.json") Path bugs;
    @Option(names = "--out", description = "Save the result as JSON.") Path out;
    @Option(names = "--json") boolean json;

    static boolean caught(int exit, String mavenOutput) {
        return exit != 0 && FAILED_TESTS.matcher(mavenOutput).find();
    }

    static String plant(String source, String find, String replace) {
        int at = source.indexOf(find);
        if (at < 0 || source.indexOf(find, at + 1) >= 0) {
            throw new IllegalStateException("expected exactly one occurrence of: " + find);
        }
        return source.substring(0, at) + replace + source.substring(at + find.length());
    }

    @Override
    public Integer call() throws IOException, InterruptedException {
        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of("pfx planted-bugs --bugs " + bugs + (out == null ? "" : " --out " + out)));
        ArrayNode outcomes = result.putArray("bugs");
        Map<String, Boolean> cleanPasses = new HashMap<>();
        int planted = 0;
        int caught = 0;
        for (JsonNode bug : Output.JSON.readTree(bugs.toFile())) {
            String test = bug.get("test").asText();
            if (!cleanPasses.containsKey(test)) {
                cleanPasses.put(test, runInCopy(test, null).exit() == 0);
            }
            Run run = runInCopy(test, bug);
            boolean isCaught = cleanPasses.get(test) && caught(run.exit(), run.output());
            planted++;
            caught += isCaught ? 1 : 0;
            ObjectNode outcome = outcomes.addObject();
            outcome.put("name", bug.get("name").asText());
            outcome.put("file", bug.get("file").asText());
            outcome.put("test", test);
            outcome.put("passesWithoutBug", cleanPasses.get(test));
            outcome.put("caught", isCaught);
            outcome.put("firstFailure", run.output().lines().filter(l -> l.startsWith("[ERROR]   "))
                    .findFirst().map(l -> l.substring(10)).orElse(""));
        }
        result.put("planted", planted);
        result.put("caught", caught);
        Output.emit(result, "planted bugs caught: " + caught + " of " + planted, json, out);
        return caught == planted ? 0 : 1;
    }

    private record Run(int exit, String output) {}

    private static Run runInCopy(String test, JsonNode bug) throws IOException, InterruptedException {
        Path copy = Files.createTempDirectory("planted-bug");
        try {
            for (String part : new String[] {"pom.xml", "src", "scripts", "results", "README.md", "MEASUREMENTS.md"}) {
                if (Files.exists(Path.of(part))) {
                    copyTree(Path.of(part), copy.resolve(part));
                }
            }
            if (bug != null) {
                Path file = copy.resolve(bug.get("file").asText());
                Files.writeString(file, plant(Files.readString(file),
                        bug.get("find").asText(), bug.get("replace").asText()));
            }
            Process maven = new ProcessBuilder("mvn", "-B", "test", "-Dtest=" + test)
                    .directory(copy.toFile()).redirectErrorStream(true).start();
            String output = new String(maven.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Run(maven.waitFor(), output);
        } finally {
            try (Stream<Path> paths = Files.walk(copy)) {
                paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
            }
        }
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> paths = Files.walk(from)) {
            paths.forEach(path -> {
                try {
                    Files.copy(path, to.resolve(from.relativize(path).toString()));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
        }
    }
}
