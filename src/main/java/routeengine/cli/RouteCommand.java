package routeengine.cli;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import routeengine.graph.Geo;
import routeengine.graph.Graph;
import routeengine.route.Place;
import routeengine.route.RoadIndex;
import routeengine.route.Router;
import routeengine.route.SearchRouter;

@Command(name = "route", description = "Route each from/to pair in a file and report time and distance.")
final class RouteCommand implements Callable<Integer> {
    @Option(names = "--graph", defaultValue = "data/adelaide.graph") Path graphFile;
    @Option(names = "--file", required = true,
            description = "JSON list of {name, from: [lat, lng], to: [lat, lng]}.")
    Path file;
    @Option(names = "--out", description = "Save the result as JSON.") Path out;
    @Option(names = "--json") boolean json;

    @Override
    public Integer call() throws IOException {
        Graph graph = Graph.load(graphFile);
        JsonNode routesAsked = Output.checkRoutes(Output.read(file), file);
        RoadIndex index = new RoadIndex(graph);
        SearchRouter router = SearchRouter.dijkstra(graph); // the reference algorithm
        ObjectNode result = Output.JSON.createObjectNode();
        result.set("run", Stamp.of("pfx route --graph " + graphFile + " --file " + file
                + (out == null ? "" : " --out " + out)));
        result.put("algorithm", "dijkstra");
        result.put("graphSha256", Output.sha256(graphFile));
        ArrayNode routes = result.putArray("routes");
        StringBuilder summary = new StringBuilder();
        int failed = 0;
        for (JsonNode asked : routesAsked) {
            ObjectNode entry = routes.addObject();
            entry.set("name", asked.get("name"));
            entry.set("from", asked.get("from"));
            entry.set("to", asked.get("to"));
            Optional<Place> from = snap(index, asked, "from", entry);
            Optional<Place> to = snap(index, asked, "to", entry);
            Optional<Router.Route> route = from.isPresent() && to.isPresent()
                    ? router.route(from.get(), to.get()) : Optional.empty();
            if (route.isEmpty()) {
                failed++;
                if (!entry.has("problem")) {
                    entry.put("problem", "no route between them");
                }
                summary.append(asked.get("name").asText()).append(": ")
                        .append(entry.get("problem").asText()).append("; ");
                continue;
            }
            entry.put("millis", route.get().millis());
            entry.put("seconds", route.get().millis() / 1e3);
            entry.put("meters", route.get().meters());
            summary.append(String.format(Locale.ROOT, "%s: %.1f min, %.1f km; ", asked.get("name").asText(),
                    route.get().millis() / 6e4, route.get().meters() / 1e3));
        }
        Output.emit(result, summary + "(" + (routes.size() - failed) + " of " + routes.size() + " found)",
                json, out);
        return failed == 0 ? 0 : 1;
    }

    /** Snaps one end of a {name, from, to} entry, noting on {@code entry} how far it moved. */
    static Optional<Place> snap(RoadIndex index, JsonNode asked, String end, ObjectNode entry)
            throws IOException {
        JsonNode point = asked.get(end);
        if (point == null || point.size() != 2 || !point.get(0).isNumber() || !point.get(1).isNumber()) {
            throw new IOException("\"" + end + "\" must be [latitude, longitude] in " + asked);
        }
        Optional<Place> place;
        try {
            place = index.snap(Geo.latitudeE7(point.get(0).asDouble()), Geo.longitudeE7(point.get(1).asDouble()));
        } catch (IllegalArgumentException e) {
            throw new IOException("\"" + end + "\" of \"" + asked.path("name").asText() + "\": " + e.getMessage());
        }
        if (place.isEmpty()) {
            entry.put("problem", "no mapped road point within 1 km of " + end);
        } else {
            entry.putArray(end + "Snapped").add(place.get().latE7() / 1e7).add(place.get().lonE7() / 1e7);
            entry.put(end + "SnappedMeters", place.get().metersAway());
        }
        return place;
    }
}
