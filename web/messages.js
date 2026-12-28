// What the page says. The codes are the service's own (RouteService.java and Limits.java).

export const OUTSIDE = 'That is outside the map. Pick a point in Greater Adelaide.';
export const STARTING = 'Starting the server…';
export const SILENT = 'The route server is not answering. The map still works; try again later.';

const REFUSALS = {
  no_road_nearby: 'No road near that point. Try closer to a street.',
  no_route: 'There is no way to drive between those two points.',
  busy: 'Busy right now. Try again in a moment.',
  visitor_limit: 'That was a lot of routes. Try again in a few seconds.',
  rate_limit: 'The map is popular right now. Try again in a few seconds.',
  daily_limit: "Today's routes are used up. They come back at midnight, Adelaide time.",
};

export const refusal = code => (Object.hasOwn(REFUSALS, code) ? REFUSALS[code]
  : 'Something went wrong finding that route. Try again.');

export function duration(seconds) {
  const minutes = Math.max(1, Math.round(seconds / 60));
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

export const distance = meters => `${(meters / 1000).toFixed(1)} km`;

/** How much work each search did, once there is an answer from it. They are compared to the millisecond. */
export function work(smart, basic) {
  const count = reply => reply.nodesExamined.toLocaleString('en-AU');
  return `The smart search (A*) checked ${count(smart)} junctions.`
    + (basic ? ` The basic one (Dijkstra) checked ${count(basic)}.` : '')
    + (basic && basic.millis === smart.millis ? ' Both find the same fastest time.' : '');
}
