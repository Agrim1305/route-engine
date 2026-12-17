package routeengine.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

class PlantedBugsCommandTest {
    @Test
    void reportsABugWhoseTargetHasMovedAsNotCaught(@TempDir Path dir) throws Exception {
        Path bugs = dir.resolve("bugs.json");
        Files.writeString(bugs, "[{\"name\": \"moved\", \"file\": \"pom.xml\", "
                + "\"find\": \"no such text\", \"replace\": \"x\", \"test\": \"ClaimsTest\"}]");
        Path out = dir.resolve("out.json");

        int exit = new CommandLine(new Main())
                .execute("planted-bugs", "--bugs", bugs.toString(), "--out", out.toString());

        assertEquals(1, exit);
        JsonNode report = new ObjectMapper().readTree(out.toFile());
        assertEquals(0, report.at("/caught").asInt());
        assertTrue(report.at("/bugs/0/problem").asText().contains("exactly one"), report.toString());
    }
}
