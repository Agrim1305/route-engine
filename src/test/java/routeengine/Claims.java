package routeengine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks figures quoted in a Markdown file against the saved results they cite. A citation follows
 * its figure as {@code <!-- claim: results/x.json /json/pointer -->}, with an optional third part
 * {@code /1e6} dividing the saved value into the unit shown.
 */
final class Claims {
    private static final Pattern MARKER =
            Pattern.compile("<!--\\s*claim:\\s*(\\S+)\\s+(/\\S+)(?:\\s+/(\\S+))?\\s*-->");
    private static final Pattern FIGURE = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

    /** One "file:line: problem" per figure that cannot be confirmed. */
    static List<String> problems(Path doc, Path root) throws IOException {
        List<String> problems = new ArrayList<>();
        List<String> lines = Files.readAllLines(doc);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            String where = doc.getFileName() + ":" + (i + 1) + ": ";
            Matcher marker = MARKER.matcher(line);
            int previousEnd = 0;
            int matched = 0;
            while (marker.find()) {
                matched++;
                String problem = check(line.substring(previousEnd, marker.start()), marker, root);
                if (problem != null) {
                    problems.add(where + problem);
                }
                previousEnd = marker.end();
            }
            // A mistyped citation must not pass silently.
            if (line.split("<!--\\s*claim", -1).length - 1 != matched) {
                problems.add(where + "malformed claim comment");
            }
        }
        return problems;
    }

    private static String check(String text, Matcher marker, Path root) throws IOException {
        Matcher figures = FIGURE.matcher(text);
        String shown = null;
        while (figures.find()) {
            shown = figures.group();
        }
        if (shown == null) {
            return "no figure before the claim";
        }
        Path results = root.resolve(marker.group(1));
        if (!Files.exists(results)) {
            return "missing results file " + marker.group(1);
        }
        JsonNode value = new ObjectMapper().readTree(results.toFile()).at(marker.group(2));
        if (!value.isNumber()) {
            return "no number at " + marker.group(2) + " in " + marker.group(1);
        }
        BigDecimal quoted = new BigDecimal(shown.replace(",", ""));
        BigDecimal scale = new BigDecimal(marker.group(3) == null ? "1" : marker.group(3));
        BigDecimal saved = value.decimalValue().divide(scale, MathContext.DECIMAL64)
                .setScale(quoted.scale(), RoundingMode.HALF_UP);
        return saved.compareTo(quoted) == 0 ? null
                : "says " + shown + " but " + marker.group(1) + " " + marker.group(2) + " gives " + saved;
    }
}
