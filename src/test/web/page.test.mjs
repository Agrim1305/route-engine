// The page's own arithmetic and words, and the script that makes its files. Run: node --test "src/test/web/*.test.mjs"
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdtempSync, readFileSync, writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import test from 'node:test';
import {BOX, inBox, layOut, lineFinder, readRoads, toDegrees, toSteps} from '../../../web/roads.js';
import {duration, distance, refusal, work} from '../../../web/messages.js';

const web = new URL('../../../web/', import.meta.url);
const read = file => new Uint8Array(readFileSync(new URL(file, web)));

test('reads the road files that are kept, and refuses damaged ones', () => {
  const main = readRoads(read('roads-main.bin'));
  const small = readRoads(read('roads-small.bin'));
  assert.equal(main.length, 4);
  assert.equal(small.length, 1);
  const [w, h] = toSteps(BOX.north, BOX.east);
  for (const line of [...main, ...small].flat()) {
    assert.ok(line.points.length >= 4 && line.stray.every(s => Math.abs(s) <= 0.5));
    assert.ok(line.east > 0 && line.west < w && line.north > 0 && line.south < h, 'touches the box');
  }
  const bytes = read('roads-main.bin');
  assert.throws(() => readRoads(bytes.subarray(0, bytes.length - 1)), /cut short/);
  assert.throws(() => readRoads(new Uint8Array([...bytes, 0])), /too long/);
  assert.throws(() => readRoads(new TextEncoder().encode('<html>')), /not a road file/);
  assert.throws(() => readRoads(new Uint8Array()), /cut short/);
});

test('turns places into steps and back, and knows the box', () => {
  const [lat, lon] = toDegrees(...toSteps(-34.92852, 138.6007));
  assert.ok(Math.abs(lat + 34.92852) < 1e-9 && Math.abs(lon - 138.6007) < 1e-9);
  assert.ok(inBox(-34.9, 138.6));
  for (const place of [[-34.4, 138.6], [-35.4, 138.6], [-34.9, 138.4], [-34.9, 139.2]]) assert.ok(!inBox(...place));
});

test('names never overlap, and move off the route or go', () => {
  const name = (text, x, y, angle = 0) => ({text, width: 60, height: 16, angle, spots: [[x, y], [x, y + 30]]});
  const spots = labels => labels.map(({text, x, y}) => [text, x, y]);
  assert.deepEqual(spots(layOut([name('a', 0, 0), name('b', 10, 5), name('c', 5, 20), name('far', 200, 0)])),
    [['a', 0, 0], ['b', 10, 35], ['far', 200, 0]], 'the first wins, the second moves, the third has no room');
  assert.equal(layOut([name('up', 0, 0, Math.PI / 2), name('beside', 42, 0)]).length, 2, 'an upright name is narrow');
  const onRoute = lineFinder([[-100, 0], [100, 0]]);
  assert.deepEqual(spots(layOut([name('a', 0, 0)], onRoute)), [['a', 0, 30]]);
  assert.deepEqual(layOut([{...name('a', 0, 0), spots: [[0, 2]]}], onRoute), []);
  assert.ok(!onRoute([-10, 12, 10, 20]) && !onRoute([110, -5, 120, 5]) && !lineFinder([])([-9, -9, 9, 9]));
});

test('says what happened in plain words', () => {
  assert.equal(refusal('no_road_nearby'), 'No road near that point. Try closer to a street.');
  assert.equal(refusal('no_route'), 'There is no way to drive between those two points.');
  for (const code of ['wrong_origin', 'internal', undefined, 'constructor']) {
    assert.equal(refusal(code), 'Something went wrong finding that route. Try again.');
  }
  assert.deepEqual([5, 89, 91, 3569, 3571, 7260].map(duration), ['1 min', '1 min', '2 min', '59 min', '1 h 0 min', '2 h 1 min']);
  assert.equal(distance(32461), '32.5 km');
  const smart = {nodesExamined: 959, millis: 240123};
  assert.equal(work(smart), 'The smart search (A*) checked 959 junctions.');
  assert.equal(work(smart, {nodesExamined: 2624, millis: 240123}), 'The smart search (A*) checked 959 junctions. '
    + 'The basic one (Dijkstra) checked 2,624. Both find the same fastest time.');
  assert.equal(work(smart, {nodesExamined: 2624, millis: 240124}), 'The smart search (A*) checked 959 junctions. '
    + 'The basic one (Dijkstra) checked 2,624.', 'not said when it is not so');
});

test('every name can be written with the letters in the font', () => {
  const names = JSON.parse(readFileSync(new URL('names.json', web)));
  const all = Object.values(names).flat().map(([name]) => name);
  assert.ok(all.length > 400);
  for (const name of all) assert.match(name, /^[A-Za-z0-9 '().,-]+$/);
  for (const [name, ...at] of [...names.towns, ...names.suburbs, ...names.landmarks]) assert.ok(inBox(at[0], at[1]), name);
});

test('the script joins roads, drops only what does not matter, and gives the same bytes each time', () => {
  const dir = mkdtempSync(join(tmpdir(), 'map-'));
  const at = (id, x, y) => ({type: 'node', id, lat: BOX.south + y / 1e5, lon: BOX.west + x / 1e5});
  const wiggle = Array.from({length: 60}, (_, i) => [1000 + i * 20, Math.round(1000 + 25 * Math.sin(i / 6) + (i % 2))]);
  const nodes = [...wiggle.map(([x, y], i) => at(i + 1, x, y)), at(100, 5000, 5000), at(101, 5020, 5000), at(102, 5020, 5900)];
  const road = (id, refs, highway, more) => ({type: 'way', id, nodes: refs, tags: {highway, ...more}});
  const ids = wiggle.map((_, i) => i + 1);
  const file = join(dir, 'raw.json');
  writeFileSync(file, JSON.stringify({elements: [...nodes, road(1, ids.slice(0, 30), 'primary'), road(2, ids.slice(29), 'primary'),
    road(3, [100, 101], 'primary'), road(4, [101, 102], 'residential'), road(5, [100, 102], 'primary', {access: 'private'})]}));
  const run = () => {
    execFileSync('python3', ['-I', 'scripts/prepare_map.py', '--from-raw', file, '--out', dir], {cwd: new URL('../../../', import.meta.url)});
    return ['roads-main.bin', 'roads-small.bin'].map(name => readFileSync(join(dir, name)));
  };
  const [main, small] = run();
  assert.deepEqual(run(), [main, small]);
  const classes = readRoads(new Uint8Array(main));
  assert.deepEqual(classes.map(lines => lines.length), [0, 1, 0, 0], 'one line from two ways; the speck and the private road are not here');
  assert.equal(readRoads(new Uint8Array(small))[0].length, 1, 'the speck is drawn with the street it joins');
  const kept = classes[1][0].points;
  assert.ok(kept.length / 2 < wiggle.length, 'some points are dropped');
  for (const [x, y] of wiggle) {
    let nearest = Infinity;
    for (let i = 2; i < kept.length; i += 2) {
      const [ax, ay, dx, dy] = [kept[i - 2], kept[i - 1], kept[i] - kept[i - 2], kept[i + 1] - kept[i - 1]];
      const part = Math.max(0, Math.min(1, ((x - ax) * dx + (y - ay) * dy) / (dx * dx + dy * dy)));
      nearest = Math.min(nearest, Math.hypot(x - ax - part * dx, y - ay - part * dy));
    }
    assert.ok(nearest <= 1.5, `${x},${y} is ${nearest} steps off`);
  }
});
