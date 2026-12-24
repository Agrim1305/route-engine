package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;

/**
 * Tests the tests: puts each bug from planted-bugs.json into a throwaway copy of the last commit and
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
        Set<List<String>> codeChanges = new HashSet<>(); // one change can be planted for two tests
        int planted = 0;
        int caught = 0;
        for (JsonNode bug : Output.JSON.readTree(bugs.toFile())) {
            planted++;
            if (!bug.get("file").asText().endsWith(".md")) {
                codeChanges.add(List.of(bug.get("file").asText(), bug.get("find").asText(), bug.get("replace").asText()));
            }
            String test = bug.get("test").asText();
            ObjectNode outcome = outcomes.addObject();
            outcome.put("name", bug.get("name").asText());
            outcome.put("file", bug.get("file").asText());
            outcome.put("test", test);
            Path copy = Files.createTempDirectory("planted-bug");
            try {
                export(copy);
                Path file = copy.resolve(bug.get("file").asText());
                String broken;
                try {
                    broken = plant(Files.readString(file), bug.get("find").asText(), bug.get("replace").asText());
                } catch (IOException | IllegalStateException e) {
                    outcome.put("caught", false);
                    outcome.put("problem", "could not plant: " + e.getMessage());
                    continue;
                }
                if (!cleanPasses.containsKey(test)) {
                    cleanPasses.put(test, maven(copy, test).exit() == 0);
                }
                Files.writeString(file, broken);
                Run run = maven(copy, test);
                boolean isCaught = cleanPasses.get(test) && caught(run.exit(), run.output());
                caught += isCaught ? 1 : 0;
                outcome.put("passesWithoutBug", cleanPasses.get(test));
                outcome.put("caught", isCaught);
                outcome.put("firstFailure", run.output().lines().filter(l -> l.startsWith("[ERROR]   "))
                        .findFirst().map(l -> l.substring(10)).orElse(""));
            } finally {
                delete(copy);
            }
        }
        result.put("planted", planted);
        result.put("distinctCodeChanges", codeChanges.size());
        result.put("caught", caught);
        Output.emit(result, "planted bugs caught: " + caught + " of " + planted + " ("
                + codeChanges.size() + " distinct code changes)", json, out);
        return caught == planted ? 0 : 1;
    }

    private record Run(int exit, String output) {}

    /** The last commit, so that the commit stamped on the result is exactly what was tested. */
    private static void export(Path to) throws IOException, InterruptedException {
        List<Process> pipeline = ProcessBuilder.startPipeline(List.of(
                new ProcessBuilder("git", "archive", "HEAD").redirectError(ProcessBuilder.Redirect.INHERIT),
                new ProcessBuilder("tar", "-x", "-C", to.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)));
        for (Process process : pipeline) {
            if (process.waitFor() != 0) {
                throw new IOException("could not copy the last commit (is this a git repository?)");
            }
        }
    }

    private static Run maven(Path project, String test) throws IOException, InterruptedException {
        Process maven = new ProcessBuilder("mvn", "-B", "test", "-Dtest=" + test)
                .directory(project.toFile()).redirectErrorStream(true).start();
        String output = new String(maven.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        return new Run(maven.waitFor(), output);
    }

    private static void delete(Path directory) throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).map(Path::toFile).forEach(File::delete);
        }
    }
}
