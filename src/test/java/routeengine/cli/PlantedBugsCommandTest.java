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
        String bug = "{\"name\": \"moved\", \"file\": \"pom.xml\", "
                + "\"find\": \"no such text\", \"replace\": \"x\", \"test\": \"ClaimsTest\"}";
        String inADocument = bug.replace("pom.xml", "README.md");
        Files.writeString(bugs, "[" + String.join(",", bug, bug, inADocument) + "]");
        Path out = dir.resolve("out.json");

        int exit = new CommandLine(new Main())
                .execute("planted-bugs", "--bugs", bugs.toString(), "--out", out.toString());

        assertEquals(1, exit);
        JsonNode report = new ObjectMapper().readTree(out.toFile());
        assertEquals(0, report.at("/caught").asInt());
        assertEquals(3, report.at("/planted").asInt());
        assertEquals(1, report.at("/distinctCodeChanges").asInt(), "one is repeated, one changes a document");
        assertTrue(report.at("/bugs/0/problem").asText().contains("exactly one"), report.toString());
    }
}
