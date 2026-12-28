// What the page says. The codes are the service's own (RouteService.java and Limits.java).

export const OUTSIDE = 'That is outside the map. Pick a point in Greater Adelaide.';
export const STARTING = 'Starting the server…';
export const NO_MATCH = 'No match. Try a suburb, street or landmark. House numbers, most shops and some small streets are not included.';
export const MORE = 'There are more. Add a suburb, like "High Street Willunga".';
export const SAME = 'Those are the same place. Choose somewhere further away.';
export const NO_MAP = 'The map could not be loaded. Check your connection and reload the page.';
export const SILENT = 'The route server is not answering. The map still works; try again later.';

const REFUSALS = {
  no_road_nearby: 'No road near that point. Try closer to a street.',
  no_route: 'There is no way to drive between those two points.',
  busy: 'Busy right now. Try again in a moment.',
  visitor_limit: 'That was a lot of routes. Try again in a few seconds.',
  rate_limit: 'The map is popular right now. Try again in a few seconds.',
  daily_limit: "Today's routes are used up. They come back at midnight, Adelaide time.",
};

/** Whether asking the same again soon could go better. */
export const mayPass = code => !['no_road_nearby', 'no_route', 'daily_limit'].includes(code);

export const refusal = code => (Object.hasOwn(REFUSALS, code) ? REFUSALS[code]
  : 'Something went wrong finding that route. Try again.');

export function duration(seconds) {
  const minutes = Math.max(1, Math.round(seconds / 60));
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

export const distance = meters => `${(meters / 1000).toFixed(1)} km`;

/** A distance to the nearest 100 metres, given in tenths of a kilometre. */
export const tenths = count => (count < 10 ? `${count * 100} m` : `${(count / 10).toFixed(1)} km`);

/** What the two searches' replies show, said only as far as they show it. A* stays on the line with its next word. `basic` is null if it never came. */
export function verdict(smart, basic) {
  if (!basic) return "Dijkstra's reply did not arrive, so A*\u00a0could not be checked against it this time.";
  if (basic.millis !== smart.millis) {
    return `The two searches disagree: A*\u00a0found ${smart.millis / 1000} seconds and Dijkstra ${basic.millis / 1000}. That should not happen.`;
  }
  const [less, more] = [basic.nodesExamined / smart.nodesExamined, smart.nodesExamined / basic.nodesExamined];
  return 'Both searches found the same fastest time. ' + (less >= 1.05 ? `A*\u00a0checked ${less.toFixed(1)} times fewer junctions.`
    : more >= 1.05 ? `This time A*\u00a0checked ${more.toFixed(1)} times more junctions.` : 'They checked about as many junctions.');
}
