// Finding places by name, and saying which roads a route takes. Everything here runs in the browser: nothing typed is sent.
import {STEPS, toSteps, toDegrees} from './roads.js';

const EAST = Math.cos(34.93 * Math.PI / 180); // a step east is this much shorter than a step north
const METRES = 111200 / STEPS; // in a step
const CELL = 400; // steps
const MOST = 6; // results shown at once

const NEAR = 9;    // metres: a route this close to a named road may be on it
const CLEAR = 5;   // metres: and it must be this much closer than any road of another name
const TURN = 0.3;  // the sine of the most a road may turn away from the route
const SAMPLE = 25; // metres between the places looked at along a route
const JOIN = 1000; // metres: a gap this short between two parts of the same road is that road, whatever else is near
const SHORT = 75;  // metres: a road for less than this is one being crossed

const SHORTENED = {st: 'street', rd: 'road', ave: 'avenue', av: 'avenue', tce: 'terrace', ter: 'terrace', hwy: 'highway',
  dr: 'drive', ct: 'court', cres: 'crescent', pl: 'place', pde: 'parade', bvd: 'boulevard', gr: 'grove'};

/** Names as they are compared: small letters, no punctuation, and "st" written out unless it begins a name (St Peters). */
export function plain(text) {
  const words = text.toLowerCase().replace(/['’.]/g, '').split(/[^a-z0-9]+/).filter(word => word && word !== 'near');
  return words.map((word, i) => (i === 0 ? (word === 'mt' ? 'mount' : word)
    : Object.hasOwn(SHORTENED, word) ? SHORTENED[word] : word)).join(' ');
}

/** The fewest changes that turn `typed` into the beginning of `name`. Two letters swapped are one change. */
export function changes(typed, name) {
  let before, last, row = Array.from({length: name.length + 1}, (_, j) => j);
  for (let i = 1; i <= typed.length; i++) {
    [before, last, row] = [last, row, [i]];
    for (let j = 1; j <= name.length; j++) {
      row[j] = Math.min(last[j] + 1, row[j - 1] + 1, last[j - 1] + (typed[i - 1] !== name[j - 1]));
      if (i > 1 && j > 1 && typed[i - 1] === name[j - 2] && typed[i - 2] === name[j - 1]) row[j] = Math.min(row[j], before[j - 2] + 1);
    }
  }
  return Math.min(...row);
}

export class Places {
  /** `names` is names.json. */
  constructor({towns, mainSuburbs, landmarks, suburbs}) {
    const rows = (list, rank, about) => list.map(([name, lat, lon]) => {
      const [x, y] = toSteps(lat, lon);
      return {name, x, y, rank, about, label: name, key: plain(name)};
    });
    this.centres = [...rows(towns, 0, 'Town'), ...rows(mainSuburbs, 1, 'Suburb'), ...rows(suburbs, 2, 'Suburb')];
    this.rows = [...this.centres, ...rows(landmarks, 1, 'Landmark')];
    this.grid = null; // the straight parts of named roads, by cell, once the street names are here
  }

  /** The name of the nearest suburb's centre. We have no boundaries, so it is only ever "near" that suburb. */
  suburb(x, y) {
    let nearest = Infinity, name;
    for (const each of this.centres) {
      const far = ((each.x - x) * EAST) ** 2 + (each.y - y) ** 2;
      if (far < nearest) [nearest, name] = [far, each.name];
    }
    return name;
  }

  /** Adds the streets of readStreets: one row for each suburb a name is found near, as many streets share a name. */
  addStreets(streets) {
    this.grid = new Map();
    const known = new Set();
    for (const {text, spots} of streets) {
      const key = plain(text);
      for (const spot of spots) {
        this.#addToGrid(text, spot);
        const suburb = this.suburb(spot.x, spot.y);
        const label = `${text}, near ${suburb}`;
        if (known.has(label)) continue;
        known.add(label);
        this.rows.push({name: text, x: spot.x, y: spot.y, rank: 3, about: `near ${suburb}`, label, key, suburb: plain(suburb)});
      }
    }
  }

  #addToGrid(text, spot) {
    const half = spot.room / 2 / METRES;
    const [dx, dy] = [Math.cos(spot.angle) / EAST, -Math.sin(spot.angle)];
    const parts = Math.max(1, Math.ceil(half / 200));
    const cells = new Set();
    for (let i = -parts; i <= parts; i++) cells.add(cell(spot.x + dx * half * i / parts, spot.y + dy * half * i / parts));
    for (const each of cells) {
      if (!this.grid.has(each)) this.grid.set(each, []);
      this.grid.get(each).push({text, spot});
    }
  }

  /** The named roads at a place, nearest first, as [name, metres]. Only those going at `angle` on the map, if that is known. */
  #roads(x, y, angle) {
    const nearest = new Map();
    for (let i = -1; i <= 1; i++) {
      for (let j = -1; j <= 1; j++) {
        for (const {text, spot} of this.grid?.get(cell(x + i * CELL, y + j * CELL)) ?? []) {
          if (angle !== undefined && Math.abs(Math.sin(angle - spot.angle)) > TURN) continue;
          const [east, south] = [(x - spot.x) * EAST * METRES, (spot.y - y) * METRES];
          const [cos, sin] = [Math.cos(spot.angle), Math.sin(spot.angle)];
          const past = Math.max(0, Math.abs(east * cos + south * sin) - spot.room / 2);
          const far = Math.hypot(east * sin - south * cos, past);
          if (far < (nearest.get(text) ?? Infinity)) nearest.set(text, far);
        }
      }
    }
    return [...nearest].sort((a, b) => a[1] - b[1]);
  }

  /** The named road at a place. Null if there is none or it could be another. */
  road(x, y, angle) {
    return certain(this.#roads(x, y, angle));
  }

  /** What to call a place someone pointed at. */
  describe(x, y) {
    const road = this.road(x, y);
    return `${road ? `${road}, ` : ''}near ${this.suburb(x, y)}`;
  }

  /** The best matches for what was typed, and whether there were more. */
  find(text) {
    const typed = plain(text);
    if (!typed) return {found: [], more: false};
    const words = typed.split(' ');
    const scored = [];
    for (const row of this.rows) {
      const score = closeness(row, typed, words);
      if (score !== null) scored.push([score + row.rank * 0.4 + row.key.length / 1000, row]);
    }
    if (scored.length < 3 && typed.length > 3) {
      const already = new Set(scored.map(([, row]) => row));
      const most = typed.length > 6 ? 2 : 1;
      for (const row of this.rows) {
        if (already.has(row)) continue;
        const whole = row.suburb ? `${row.key} ${row.suburb}` : row.key;
        const count = changes(typed, whole.slice(0, typed.length + most));
        if (count <= most) scored.push([10 + count * 4 + row.rank + Math.abs(row.key.length - typed.length) / 100, row]);
      }
    }
    const byScore = (a, b) => a[0] - b[0]; // sorting keeps the roomiest street first among equals
    const times = new Map();
    for (const each of scored.sort(byScore)) { // one name, found near many suburbs, does not crowd out the others
      const {name} = each[1];
      each[0] += 0.1 * (times.get(name) ?? 0);
      times.set(name, (times.get(name) ?? 0) + 1);
    }
    scored.sort(byScore);
    return {found: scored.slice(0, MOST).map(([, row]) => row), more: scored.length > MOST};
  }

  /**
   * The roads of a route in order, as {name, from, to} in metres along it. The name is null where it is not certain.
   * `points` are in steps, and `reach` is how far along each is, in metres.
   */
  along(points, reach) {
    const total = reach.at(-1);
    const count = Math.max(1, Math.round(total / SAMPLE)), gap = total / count;
    let runs = [];
    for (let k = 0, i = 1; k < count; k++) {
      const at = (k + 0.5) * gap;
      while (i < reach.length - 1 && reach[i] < at) i++;
      const part = (at - reach[i - 1]) / (reach[i] - reach[i - 1] || 1);
      const [ax, ay, bx, by] = points.slice(2 * i - 2, 2 * i + 2);
      const roads = this.#roads(ax + (bx - ax) * part, ay + (by - ay) * part, Math.atan2(ay - by, (bx - ax) * EAST));
      runs.push({name: certain(roads), from: k * gap, to: (k + 1) * gap, near: roads.filter(([, far]) => far <= NEAR).map(([name]) => name)});
    }
    runs = filled(runs);
    for (const run of runs) if (run.to - run.from < SHORT) run.name = null;
    return filled(runs).map(({name, from, to}) => ({name, from, to}));
  }
}

const cell = (x, y) => Math.floor(x / CELL) * 1000 + Math.floor(y / CELL);

const certain = ([first, second]) => (first && first[1] <= NEAR && (!second || second[1] - first[1] >= CLEAR) ? first[0] : null);

const joined = runs => runs.reduce((all, run) => {
  const last = all.at(-1);
  if (last?.name === run.name) [last.to, last.near] = [run.to, last.near.concat(run.near)];
  else all.push({...run});
  return all;
}, []);

/** The runs with each gap inside one road, such as a junction or a bend, given that road's name. A long gap only if no other road was near in it. */
const filled = runs => {
  const all = joined(runs);
  return joined(all.map((run, i) => {
    const name = all[i - 1]?.name;
    const inside = !run.name && name && name === all[i + 1]?.name;
    return inside && (run.to - run.from <= JOIN || run.near.every(each => each === name)) ? {...run, name} : run;
  }));
};

/** How well a row fits, 0 the best, or null. The words typed may go on into the suburb: "high street willunga". */
function closeness({key, suburb}, typed, words) {
  if (key === typed) return 0;
  if (key.startsWith(typed)) return 1;
  if (` ${key}`.includes(` ${typed}`)) return 2;
  const all = suburb ? [...key.split(' '), ...suburb.split(' ')] : key.split(' ');
  let at = 0;
  for (const word of words) {
    while (at < all.length && !all[at].startsWith(word)) at++;
    if (at++ >= all.length) return null;
  }
  return 3;
}

/** The main named roads of a route, in order, and all the rest as one. In tenths of a kilometre, so that they add up to the total shown. */
export function mainRoads(runs, meters, most) {
  const roads = new Map();
  for (const {name, from, to} of runs) if (name) roads.set(name, (roads.get(name) ?? 0) + to - from);
  const main = new Set([...roads].sort((a, b) => b[1] - a[1]).slice(0, most).map(([name]) => name));
  const rows = [...roads].filter(([name]) => main.has(name)).map(([name, long]) => ({name, tenths: Math.round(long / 100)})).filter(({tenths}) => tenths > 0);
  const rest = Math.round(meters / 100) - rows.reduce((sum, {tenths}) => sum + tenths, 0);
  if (rest < 0) rows.reduce((a, b) => (b.tenths > a.tenths ? b : a)).tenths += rest; // each was rounded up
  return {rows, rest: Math.max(0, rest)};
}

/** Where a place is, for the service. */
export const degrees = ({x, y}) => toDegrees(x, y).map(value => value.toFixed(6)).join();
