package routeengine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClaimsTest {
    @Test
    void everyFigureInTheDocsMatchesItsSavedResult() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String name : new String[] {"README.md", "MEASUREMENTS.md", "DECISIONS.md", "LEARN.md", "RESUME_EVIDENCE.md"}) {
            if (Files.exists(Path.of(name))) {
                problems.addAll(Claims.problems(Path.of(name), Path.of(".")));
            }
        }
        assertEquals(List.of(), problems);
    }

    /** A bound must be true of the saved value, not just equal to it once rounded. */
    @Test
    void neverAcceptsABoundThatFlattersTheResult(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("r.json"), "{\"p99\": 1.11, \"rate\": 995.6}");
        Path doc = dir.resolve("doc.md");
        Files.writeString(doc, """
                p99 under 1.1 ms <!-- claim: r.json /p99 -->
                p99 below **1.1** ms <!-- claim: r.json /p99 -->
                rate over 996 <!-- claim: r.json /rate -->
                rate at least 996 <!-- claim: r.json /rate -->
                p99 about 1.1 ms <!-- claim: r.json /p99 -->
                p99 over 1.1 ms <!-- claim: r.json /p99 -->
                rate under 996 <!-- claim: r.json /rate -->
                """);
        List<String> problems = Claims.problems(doc, dir);
        assertEquals(List.of(1, 2, 3, 4),
                problems.stream().map(p -> Integer.parseInt(p.split(":")[1])).toList(), problems.toString());
    }

    @Test
    void catchesWrongRoundedUpAndUncheckableFigures(@TempDir Path dir) throws IOException {
        Files.writeString(dir.resolve("r.json"), "{\"p99\": 1.11, \"bytes\": 8123456, \"nodes\": 90123}");
        Path doc = dir.resolve("doc.md");
        Files.writeString(doc, """
                p99 about 1.1 ms <!-- claim: r.json /p99 -->, size 8.1 MB <!-- claim: r.json /bytes /1e6 -->
                | nodes | 90,123 <!-- claim: r.json /nodes --> |
                p99 1.0 ms <!-- claim: r.json /p99 -->
                nodes 90,000 <!-- claim: r.json /nodes -->
                gone 1 <!-- claim: r.json /missing -->
                gone 1 <!-- claim: nothing.json /p99 -->
                no figure here <!-- claim: r.json /p99 -->
                typo 1 <!-- claim r.json /p99 -->
                """);
        List<String> problems = Claims.problems(doc, dir);
        assertEquals(List.of(3, 4, 5, 6, 7, 8),
                problems.stream().map(p -> Integer.parseInt(p.split(":")[1])).toList(), problems.toString());
    }
}
