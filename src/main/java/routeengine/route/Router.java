package routeengine.route;

import java.util.Optional;

/** Finds the fastest route between two graph nodes. */
public interface Router {
    /** The fastest route, or empty if the goal cannot be reached. */
    Optional<Route> route(int from, int to);

    /**
     * The nodes passed through, the edges between them, travel time, length, and how many nodes had
     * their edges examined on the way to finding it.
     */
    record Route(int[] nodes, int[] edges, int millis, double meters, int nodesExpanded) {}
}
