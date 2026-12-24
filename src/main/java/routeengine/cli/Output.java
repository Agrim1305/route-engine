package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Every command prints one line for people, or the whole result with --json, and can save it. */
final class Output {
    static final ObjectMapper JSON = new ObjectMapper();

    private Output() {}

    static void emit(ObjectNode result, String summary, boolean json, Path file) throws IOException {
        String text = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(result) + "\n";
        if (file != null) {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, text);
        }
        System.out.print(json ? text : summary + "\n");
    }

    static JsonNode read(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) { // unlike a File, names the problem if it is missing
            return JSON.readTree(in);
        }
    }

    /** Routes to run, from {@code file}: at least one, and each with a name to report it by. */
    static JsonNode checkRoutes(JsonNode routes, Path file) throws IOException {
        if (!routes.isArray() || routes.isEmpty()) {
            throw new IOException(file + " lists no routes");
        }
        for (int i = 0; i < routes.size(); i++) {
            if (!routes.get(i).path("name").isTextual()) {
                throw new IOException("route " + (i + 1) + " in " + file + " has no name");
            }
        }
        return routes;
    }

    static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
