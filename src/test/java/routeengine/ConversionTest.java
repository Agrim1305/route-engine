package routeengine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs scripts/prepare_data.py on a hand-written OSM extract and checks the tag rules.
 * Node with OSM id N sits at latitude -34.9 - N/1000, so output nodes can be named by id.
 */
class ConversionTest {
    static Set<String> edges;
    static JsonNode report;

    @BeforeAll
    static void convert(@TempDir Path dir) throws Exception {
        StringBuilder elements = new StringBuilder();
        for (int id = 1; id <= 16; id++) {
            elements.append(String.format("{\"type\":\"node\",\"id\":%d,\"lat\":%.7f,\"lon\":138.6000000},",
                    id, -34.9 - id / 1000.0));
        }
        elements.append(String.join(",",
                way(100, "1,2,3", "\"highway\":\"residential\""),
                way(101, "3,4", "\"highway\":\"primary\",\"oneway\":\"yes\""),
                way(102, "4,5", "\"highway\":\"primary\",\"oneway\":\"-1\""),
                way(103, "5,6", "\"highway\":\"tertiary\",\"junction\":\"roundabout\""),
                way(104, "6,7", "\"highway\":\"motorway\""),
                way(105, "7,8", "\"highway\":\"residential\",\"access\":\"private\""),
                way(106, "8,9", "\"highway\":\"residential\",\"access\":\"private\",\"motor_vehicle\":\"yes\""),
                way(107, "9,10", "\"highway\":\"residential\",\"maxspeed\":\"40\""),
                way(108, "10,11", "\"highway\":\"primary\",\"maxspeed\":\"50;60\""),
                way(109, "11,12", "\"highway\":\"secondary\",\"maxspeed\":\"signals\""),
                way(110, "12,13", "\"highway\":\"trunk\",\"maxspeed:forward\":\"70\",\"maxspeed:backward\":\"90\""),
                way(111, "13,14", "\"highway\":\"residential\",\"oneway\":\"reversible\""),
                way(112, "14,15", "\"highway\":\"residential\",\"maxspeed\":\"500\""),
                way(113, "15,16", "\"highway\":\"motorway\",\"oneway\":\"no\",\"maxspeed\":\"AU:rural\"")));
        Path raw = dir.resolve("raw.json");
        Files.writeString(raw, "{\"elements\":[" + elements + "]}");
        Path out = dir.resolve("out.tsv");

        Process p = new ProcessBuilder("python3", "-I", "scripts/prepare_data.py",
                "--from-raw", raw.toString(), "--out", out.toString())
                .redirectErrorStream(true).start();
        String log = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), "prepare_data.py failed: " + log);

        edges = readEdges(out);
        report = new ObjectMapper().readTree(dir.resolve("out.tsv.report.json").toFile());
    }

    static String way(long id, String nodes, String tags) {
        return "{\"type\":\"way\",\"id\":" + id + ",\"nodes\":[" + nodes + "],\"tags\":{" + tags + "}}";
    }

    /** Edges as "fromId>toId@kmh". */
    static Set<String> readEdges(Path file) throws Exception {
        List<String> lines = Files.readAllLines(file);
        int n = Integer.parseInt(lines.get(1).split(" ")[1]);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            long latE7 = Long.parseLong(lines.get(2 + i).split(" ")[0]);
            ids.add(Math.round((-349_000_000 - latE7) / 10_000.0));
        }
        Set<String> result = new TreeSet<>();
        for (String line : lines.subList(3 + n, lines.size())) {
            String[] f = line.split(" ");
            result.add(ids.get(Integer.parseInt(f[0])) + ">" + ids.get(Integer.parseInt(f[1])) + "@" + f[2]);
        }
        return result;
    }

    @Test
    void appliesOnewayAccessAndSpeedRules() {
        Set<String> expected = new TreeSet<>(List.of(
                "1>2@50", "2>1@50", "2>3@50", "3>2@50", // two-way residential, default 50
                "3>4@60",                               // oneway=yes
                "5>4@60",                               // oneway=-1 runs against node order
                "5>6@60",                               // roundabout implies one-way
                "6>7@100",                              // motorway implies one-way
                "8>9@50", "9>8@50",                     // motor_vehicle=yes overrides access=private
                "9>10@40", "10>9@40",
                "10>11@50", "11>10@50",                 // "50;60" takes the lower
                "11>12@60", "12>11@60",                 // unparseable falls back to the default
                "12>13@70", "13>12@90",                 // directional maxspeed
                "14>15@50", "15>14@50",                 // 500 km/h is a tag error
                "15>16@100", "16>15@100"));             // oneway=no beats the motorway default
        assertEquals(expected, edges);
    }

    @Test
    void reportsWhatItDroppedAndGuessed() {
        assertEquals(1, report.at("/waysDroppedNoCarAccess").asInt());
        assertEquals(1, report.at("/waysDroppedReversible").asInt());
        assertEquals(22, report.at("/directedSegments").asInt());
        // 500 and "signals" are unparseable; 40, 50;60, 70, 90 and AU:rural are tagged.
        assertEquals(1, report.at("/unparsedMaxspeed/signals").asInt());
        assertEquals(1, report.at("/unparsedMaxspeed/500").asInt());
        assertEquals(14, report.at("/directedSegmentsDefaultSpeed").asInt());
    }
}
