package routeengine.route;

import java.util.Optional;

/** Finds the fastest route between two places on the road network. */
public interface Router {
    /** The fastest route, or empty if the goal cannot be reached. */
    Optional<Route> route(Place from, Place to);

    /**
     * Travel time, length, how many nodes had their edges examined to find it, and the path as points
     * in 1e-7 degrees.
     */
    record Route(int millis, double meters, int nodesExpanded, int[] latE7, int[] lonE7) {}
}
