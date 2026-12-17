package routeengine.route;

import java.util.Optional;

/** Finds the fastest route between two places on the road network. */
public interface Router {
    /** The fastest route, or empty if the goal cannot be reached. */
    Optional<Route> route(Place from, Place to);

    /** Travel time, length, what it took to find, and the path as points in 1e-7 degrees. */
    record Route(int millis, double meters, Work work, int[] latE7, int[] lonE7) {}

    /**
     * Nodes whose edges were examined, nodes given a travel time (A* computes its estimate once for
     * each), and examinations that repeated an earlier one because a cheaper way turned up later.
     */
    record Work(int expanded, int reached, int reopened) {}
}
