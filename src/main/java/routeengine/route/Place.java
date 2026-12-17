package routeengine.route;

import routeengine.graph.Graph;

/**
 * A point on the road network where a route can start or end: a graph node, or a shape point part-way
 * along one edge for each direction the road is driven. {@code metersAway} is how far the coordinate
 * asked for was from it.
 */
public record Place(int latE7, int lonE7, double metersAway, int node, int[] edges, int[] points) {
    static Place node(Graph graph, int node, double metersAway) {
        return new Place(graph.lat[node], graph.lon[node], metersAway, node, new int[0], new int[0]);
    }
}
