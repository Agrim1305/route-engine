// What each road is really called: the name of the nearest road in the OpenStreetMap download the graph was built from.
// make_example.mjs names the saved example's roads with it. Run by itself, it measures how often the page names a road wrongly
// or not at all, on random routes from the real service. Needs target/pfx.jar, the full graph and data/raw:
//   node scripts/road_names.mjs --seed 5
import {spawn} from 'node:child_process';
import {createHash} from 'node:crypto';
import {readFileSync} from 'node:fs';
import {createInterface} from 'node:readline';
import {fileURLToPath} from 'node:url';
import {reaches} from '../web/drive.js';
import {Places} from '../web/places.js';
import {STEPS, readStreets, toSteps} from '../web/roads.js';

const root = fileURLToPath(new URL('../', import.meta.url));
const METRE = 111200 / STEPS; // in a step
const EAST = METRE * Math.cos(34.93 * Math.PI / 180); // in a step east
const CELL = 200; // metres
const ON = 2;     // metres: a route is on a road this close
const TIE = 0.3;  // metres: roads this nearly as close as the nearest count too, as where two meet
const SAMPLE = 25; // metres between the places looked at along a route
export const HOW = `every ${SAMPLE} m, the name of the nearest road in the download, if within ${ON} m; any within ${TIE} m of the nearest counts`;

export const web = file => new Uint8Array(readFileSync(`${root}web/${file}`));

/** The page's own names, from its own files. */
export function pagePlaces() {
  const places = new Places(JSON.parse(new TextDecoder().decode(web('names.json'))));
  places.addStreets(['road-names.bin', 'street-names.bin'].flatMap(file => readStreets(web(file))));
  return places;
}

/** The download: `at(x, y)` gives the names a road there has, null among them if one has none, or null if no road is there. */
export function download() {
  const {tiles: [{file, sha256, serverTimestampOsmBase}]} = JSON.parse(readFileSync(`${root}data/adelaide.edges.tsv.report.json`));
  const bytes = readFileSync(`${root}data/raw/${file}`);
  if (createHash('sha256').update(bytes).digest('hex') !== sha256) throw new Error(`data/raw/${file} is not the download the graph was built from`);
  const nodes = new Map(), cells = new Map();
  const {elements} = JSON.parse(bytes);
  for (const {type, id, lat, lon} of elements) {
    if (type !== 'node') continue;
    const [x, y] = toSteps(lat, lon);
    nodes.set(id, [x * EAST, y * METRE]);
  }
  for (const {type, nodes: ids, tags} of elements) {
    if (type !== 'way') continue;
    for (let i = 1; i < ids.length; i++) {
      const [a, b] = [nodes.get(ids[i - 1]), nodes.get(ids[i])];
      if (!a || !b) continue;
      const span = k => [Math.floor(Math.min(a[k], b[k]) / CELL), Math.floor(Math.max(a[k], b[k]) / CELL)];
      const [[west, east], [south, north]] = [span(0), span(1)];
      for (let x = west; x <= east; x++) {
        for (let y = south; y <= north; y++) {
          const key = x * 1e5 + y;
          if (!cells.has(key)) cells.set(key, []);
          cells.get(key).push([a, b, tags?.name ?? null]);
        }
      }
    }
  }
  const at = (x, y) => {
    [x, y] = [x * EAST, y * METRE];
    const far = [];
    for (let i = -1; i <= 1; i++) {
      for (let j = -1; j <= 1; j++) {
        for (const [[ax, ay], [bx, by], name] of cells.get((Math.floor(x / CELL) + i) * 1e5 + Math.floor(y / CELL) + j) ?? []) {
          const [dx, dy] = [bx - ax, by - ay];
          const part = Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy || 1)));
          far.push([Math.hypot(x - ax - part * dx, y - ay - part * dy), name]);
        }
      }
    }
    const nearest = Math.min(Infinity, ...far.map(([metres]) => metres));
    return nearest > ON ? null : new Set(far.filter(([metres]) => metres <= nearest + TIE).map(([, name]) => name));
  };
  return {at, file, sha256, asOf: serverTimestampOsmBase};
}

/** The places looked at along a route, as [x, y, from, to]: in steps, and the metres each stands for. */
function* samples(points, reach) {
  const count = Math.max(1, Math.round(reach.at(-1) / SAMPLE)), gap = reach.at(-1) / count;
  for (let k = 0, i = 1; k < count; k++) {
    const middle = (k + 0.5) * gap;
    while (i < reach.length - 1 && reach[i] < middle) i++;
    const part = (middle - reach[i - 1]) / (reach[i] - reach[i - 1] || 1);
    yield [0, 1].map(j => points[2 * i - 2 + j] + (points[2 * i + j] - points[2 * i - 2 + j]) * part).concat(k * gap, (k + 1) * gap);
  }
}

/** The roads of a route as the download names them, as Places.along gives them. Where two meet, it stays on the one it was on. */
export function rawRoads({at}, points, reach) {
  const runs = [];
  for (const [x, y, from, to] of samples(points, reach)) {
    const names = at(x, y) ?? new Set([null]);
    const last = runs.at(-1);
    const name = last?.name && names.has(last.name) ? last.name : [...names].find(each => each) ?? null;
    if (last?.name === name) last.to = to;
    else runs.push({name, from, to});
  }
  return runs;
}

/** Starts the real service on the full graph. `ask(from, to, algorithm, path)` gives its reply, or null if it has none. */
export async function serve() {
  const program = spawn('java', ['-jar', `${root}target/pfx.jar`, 'serve', '--graph', `${root}data/adelaide.graph`, '--port', '0'],
    {stdio: ['ignore', 'pipe', 'inherit']});
  const {port, graphSha256} = await new Promise((resolve, reject) => {
    createInterface({input: program.stdout}).once('line', line => resolve(JSON.parse(line)));
    program.once('exit', () => reject(new Error('the service did not start')));
  });
  const ask = async (from, to, algorithm, path) => {
    const reply = await fetch(`http://127.0.0.1:${port}/route?from=${from}&to=${to}&algorithm=${algorithm}&path=${path}`);
    return reply.ok ? reply.json() : null;
  };
  return {ask, graphSha256, stop: () => program.kill()};
}

/** The shares of the distance named rightly, wrongly and not at all, over random routes. */
async function measure(seed, wanted, service, truth, places) {
  let state = seed;
  const random = () => (state = state * 48271 % 2147483647) / 2147483647;
  const place = () => [-35.3 + random() * 0.7, 138.48 + random() * 0.35].map(value => value.toFixed(6)).join();
  const metres = {right: 0, otherRoadsName: 0, namedButHasNone: 0, blankButHasAName: 0, blankAndHasNone: 0, noRoadNear: 0};
  let routes = 0;
  while (routes < wanted) {
    const reply = await service.ask(place(), place(), 'astar', true);
    if (!reply || reply.path.length < 2) continue;
    routes++;
    const points = reply.path.flatMap(each => toSteps(...each));
    const reach = reaches(points, reply.meters);
    const runs = places.along(points, reach);
    for (const [x, y, from, to] of samples(points, reach)) {
      const names = truth.at(x, y);
      const {name} = runs.find(run => (from + to) / 2 < run.to) ?? runs.at(-1);
      metres[!names ? 'noRoadNear' : name ? (names.has(name) ? 'right' : [...names].some(each => each) ? 'otherRoadsName' : 'namedButHasNone')
        : names.has(null) ? 'blankAndHasNone' : 'blankButHasAName'] += to - from;
    }
  }
  const total = Object.values(metres).reduce((a, b) => a + b);
  const percent = value => Number((100 * value / total).toFixed(2));
  return {seed, routes, kilometres: Math.round(total / 1000), wrongPercent: percent(metres.otherRoadsName + metres.namedButHasNone),
    blankPercent: percent(metres.blankButHasAName + metres.blankAndHasNone),
    percent: Object.fromEntries(Object.entries(metres).map(([what, value]) => [what, percent(value)]))};
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const seed = Number(process.argv[process.argv.indexOf('--seed') + 1]) || 5;
  const service = await serve();
  try {
    const truth = download();
    const result = {command: `node scripts/road_names.mjs --seed ${seed}`, rightNameIs: HOW, download: {file: truth.file, sha256: truth.sha256, asOf: truth.asOf},
      graphSha256: service.graphSha256, ...await measure(seed, 150, service, truth, pagePlaces())};
    console.log(JSON.stringify(result, null, 2));
  } finally {
    service.stop();
  }
}
