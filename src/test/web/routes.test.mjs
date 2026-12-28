// Routes stay on the roads the page draws. Needs target/pfx.jar. Uses the small graph in the repo unless GRAPH says otherwise:
//   GRAPH=data/adelaide.graph BOX=-35.34,138.44,-34.51,139.09 ROUTES=400 node --test src/test/web/routes.test.mjs
import assert from 'node:assert/strict';
import {execFileSync, spawn} from 'node:child_process';
import {readFileSync} from 'node:fs';
import {join} from 'node:path';
import {createInterface} from 'node:readline';
import {test} from 'node:test';
import {fileURLToPath} from 'node:url';
import {readRoads, toSteps} from '../../../web/roads.js';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const jar = ['-jar', process.env.JAR ?? join(root, 'target/pfx.jar')];
const MOST = 3; // metres
const [NORTH, EAST] = [1.112, 1.112 * Math.cos(34.93 * Math.PI / 180)]; // metres in a step
const CELL = 100; // metres

/** A function giving the metres from a place to the nearest road drawn, or Infinity past CELL. */
function roadsDrawn() {
  const cells = new Map();
  const read = file => readRoads(new Uint8Array(readFileSync(join(root, 'web', file))));
  for (const {points} of [...read('roads-main.bin'), ...read('roads-small.bin')].flat()) {
    for (let i = 2; i < points.length; i += 2) {
      const piece = [points[i - 2] * EAST, points[i - 1] * NORTH, points[i] * EAST, points[i + 1] * NORTH];
      const [ax, ay, bx, by] = piece;
      for (let x = Math.floor(Math.min(ax, bx) / CELL); x <= Math.floor(Math.max(ax, bx) / CELL); x++) {
        for (let y = Math.floor(Math.min(ay, by) / CELL); y <= Math.floor(Math.max(ay, by) / CELL); y++) {
          const key = x * 1e5 + y;
          if (!cells.has(key)) cells.set(key, []);
          cells.get(key).push(piece);
        }
      }
    }
  }
  return (x, y) => {
    let nearest = Infinity;
    for (const reach of [0, 1]) { // the next cells only if this one leaves doubt
      for (let i = -reach; i <= reach; i++) {
        for (let j = -reach; j <= reach; j++) {
          for (const [ax, ay, bx, by] of cells.get((Math.floor(x / CELL) + i) * 1e5 + Math.floor(y / CELL) + j) ?? []) {
            const [dx, dy] = [bx - ax, by - ay];
            const part = Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy || 1)));
            nearest = Math.min(nearest, Math.hypot(x - ax - part * dx, y - ay - part * dy));
          }
        }
      }
      if (nearest < 1) break;
    }
    return nearest;
  };
}

test(`routes stay within ${MOST} metres of the roads drawn`, async t => {
  let graph = process.env.GRAPH;
  if (!graph) {
    graph = join(root, 'target/routes-test.graph');
    execFileSync('java', [...jar, 'build-graph', '--edges', join(root, 'src/test/resources/fixture/cbd.edges.tsv'), '--out', graph]);
  }
  const service = spawn('java', [...jar, 'serve', '--graph', graph, '--port', '0'], {stdio: ['ignore', 'pipe', 'inherit']});
  t.after(() => service.kill());
  const lines = createInterface({input: service.stdout});
  const port = await new Promise(resolve => { lines.once('line', line => resolve(JSON.parse(line).port)); });

  const [south, west, north, east] = (process.env.BOX ?? '-34.945,138.58,-34.9,138.62').split(',').map(Number);
  let seed = 1;
  const random = () => (seed = seed * 48271 % 2147483647) / 2147483647;
  const place = () => `${south + random() * (north - south)},${west + random() * (east - west)}`;
  const nearest = roadsDrawn();
  assert.ok(nearest(...metres([-34.9285, 138.2])) > MOST, 'the sea is not a road');
  const wanted = Number(process.env.ROUTES ?? 200);
  const worst = [];
  let checked = 0;
  for (let tries = 0; worst.length < wanted; tries++) {
    assert.ok(tries < wanted * 5, 'most places have a route between them');
    const reply = await fetch(`http://127.0.0.1:${port}/route?from=${place()}&to=${place()}&path=true`);
    const {path} = await reply.json();
    if (!reply.ok) continue; // no road within a kilometre
    let far = 0;
    for (let i = 1; i < path.length; i++) {
      const [[ax, ay], [bx, by]] = [metres(path[i - 1]), metres(path[i])];
      const steps = Math.ceil(Math.hypot(bx - ax, by - ay) / 5) || 1;
      for (let s = 0; s <= steps; s++, checked++) far = Math.max(far, nearest(ax + (bx - ax) * s / steps, ay + (by - ay) * s / steps));
    }
    worst.push(far);
  }
  t.diagnostic(JSON.stringify({routes: worst.length, placesChecked: checked, farthestMetres: Number(Math.max(...worst).toFixed(2))}));
  assert.ok(Math.max(...worst) <= MOST, `${Math.max(...worst)} metres off`);
});

const metres = ([lat, lon]) => {
  const [x, y] = toSteps(lat, lon);
  return [x * EAST, y * NORTH];
};
