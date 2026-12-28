// The page's own arithmetic and words, and the script that makes its files. Run: node --test "src/test/web/*.test.mjs"
import assert from 'node:assert/strict';
import {execFileSync} from 'node:child_process';
import {mkdtempSync, readFileSync, writeFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import test from 'node:test';
import {Names, boxes, crosses, touch} from '../../../web/names.js';
import {BOX, inBox, readRoads, readStreets, toDegrees, toSteps} from '../../../web/roads.js';
import {duration, distance, mayPass, refusal, tenths, verdict} from '../../../web/messages.js';

const web = new URL('../../../web/', import.meta.url);
const read = file => new Uint8Array(readFileSync(new URL(file, web)));

test('reads the road files that are kept, and refuses damaged ones', () => {
  const main = readRoads(read('roads-main.bin'));
  const small = readRoads(read('roads-small.bin'));
  assert.equal(main.length, 4);
  assert.equal(small.length, 1);
  const [w, h] = toSteps(BOX.north, BOX.east);
  for (const line of [...main, ...small].flat()) {
    assert.ok(line.points.length >= 4);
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

test('reads the water, parks and street names that are kept, and refuses damaged ones', () => {
  const [sea, lakes, river, parks] = readRoads(read('water-parks.bin'));
  for (const shape of [...sea, ...lakes, ...parks]) {
    assert.deepEqual([...shape.points.slice(0, 2)], [...shape.points.slice(-2)], 'closed');
  }
  const inside = (shapes, lat, lon) => { // how many times they wind round a place, which is how a canvas fills them
    const [x, y] = toSteps(lat, lon);
    let turns = 0;
    for (const {points: p} of shapes) {
      for (let i = 2; i < p.length; i += 2) {
        if ((p[i - 1] > y) === (p[i + 1] > y)) continue;
        if (x < p[i - 2] + (y - p[i - 1]) / (p[i + 1] - p[i - 1]) * (p[i] - p[i - 2])) turns += p[i + 1] > p[i - 1] ? 1 : -1;
      }
    }
    return turns !== 0;
  };
  for (const [what, shapes, lat, lon, wanted] of [
    ['Gulf St Vincent', sea, -34.95, 138.2, true], ['Victoria Square', sea, -34.9285, 138.6, false], ['Glenelg', sea, -34.9804, 138.516, false],
    ['far out west', sea, -34.3, 138.1, true], ['Yorke Peninsula', sea, -34.6, 137.7, false], ['Murray Bridge', sea, -35.12, 139.27, false],
    ['Happy Valley Reservoir', lakes, -35.0718, 138.572, true], ['Victoria Square', lakes, -34.9285, 138.6, false],
    ['Belair National Park', parks, -35.015, 138.66, true], ['Victoria Square', parks, -34.9285, 138.6, false]]) {
    assert.equal(inside(shapes, lat, lon), wanted, what);
  }
  assert.ok(river.length > 0);
  for (const file of ['road-names.bin', 'street-names.bin']) {
    const bytes = read(file);
    const streets = readStreets(bytes);
    assert.ok(streets.length > 400);
    for (const {text, rank, spots} of streets) {
      assert.match(text, /^[A-Za-z0-9 '().,&-]+$/, 'only letters the font has');
      assert.ok(rank >= 0 && rank <= 5 && spots.length > 0);
      for (const {angle, room} of spots) assert.ok(Math.abs(angle) <= Math.PI / 2 + 1e-9 && room > 0, `${text} is not upside down`);
    }
    assert.throws(() => readStreets(bytes.subarray(0, bytes.length - 1)), /cut short/);
    assert.throws(() => readStreets(new Uint8Array([...bytes, 0])), /too long/);
  }
  assert.throws(() => readStreets(read('roads-main.bin')), /not a file of names/);
});

/** A screen of 400 by 400 and the names that would like to be on it. */
let now = 0;
const screen = more => ({now: now += 1000, zoom: 1, width: 400, height: 400, quota: {place: 10}, settled: true, gap: () => 0, hit: () => false,
  spots: ({at}) => [{x: at[0], y: at[1], angle: 0, width: 60, height: 16, fits: true, roomy: true}], ...more});
const named = (text, tier, ...at) => ({text, tier, at, kind: 'place', from: 0, until: Infinity});
const after = (names, labels, view, frames = 1) => {
  for (let i = 0; i < frames; i++) names.update(labels, {...view, now: now += 1000}, 1000);
  return [...names.shown.keys()].map(({text}) => text).sort();
};

test('names: more important ones win, up to the limit, and never touch', () => {
  const labels = [named('town', 0, 100, 100), named('other town', 0, 130, 105), named('suburb', 2, 200, 200), named('street', 3, 300, 300)];
  assert.deepEqual(after(new Names(), labels, screen()), ['street', 'suburb', 'town'], 'the second town would touch the first');
  assert.deepEqual(after(new Names(), labels, screen({quota: {place: 2}})), ['suburb', 'town']);
  assert.deepEqual(after(new Names(), labels, screen({zoom: 0.5, quota: {place: 0}})), []);
  assert.deepEqual(after(new Names(), [named('edge', 0, 35, 100)], screen()), [], 'not cut off by the side of the screen');
  const names = new Names();
  assert.deepEqual(after(names, labels.slice(2), screen({quota: {place: 1}})), ['suburb']);
  assert.deepEqual(after(names, labels, screen({quota: {place: 1}}), 2), ['town'], 'a town that comes into view takes the place of a suburb');
});

test('names: one that is showing stays put while another as important comes near', () => {
  const [a, b] = [named('a', 1, 100, 100), named('b', 1, 170, 100)];
  const names = new Names();
  assert.deepEqual(after(names, [b], screen()), ['b']);
  assert.deepEqual(after(names, [a, b], screen(), 3), ['b'], 'a is listed first but b was there');
  b.at = [168, 100]; // 8 pixels from where a would be
  assert.deepEqual(after(names, [a, b], screen(), 3), ['b']);
  assert.deepEqual(after(names, [named('late', 1, 300, 300), b], screen({settled: false})), ['b'], 'none come in during a zoom');
});

test('names: gone at once from under something, gently otherwise', () => {
  const label = named('a', 1, 100, 100);
  const names = new Names();
  after(names, [label], screen());
  names.update([label], screen({quota: {place: 0}}), 60);
  assert.ok(names.shown.get(label).solid > 0.5, 'fading');
  assert.equal(names.update([label], screen({hit: () => true}), 1), true);
  assert.equal(names.shown.size, 0);
  names.update([label], screen({now}), 1000);
  assert.equal(names.shown.size, 0, 'and not straight back');
  assert.deepEqual(after(names, [label], screen()), ['a']);
});

test('names: knows where a sloping name is and whether a line crosses it', () => {
  const slope = boxes({x: 0, y: 0, angle: Math.PI / 4, width: 100, height: 14});
  assert.ok(touch(slope, [[30, 30, 34, 34]]) && !touch(slope, [[30, -34, 34, -30]]), 'only along the slope');
  assert.deepEqual(boxes({x: 10, y: 10, width: 20, height: 10}), [[0, 5, 20, 15]]);
  const line = [[-100, 0], [100, 0]];
  assert.ok(crosses(line, [[-10, -5, 10, 5]], 0) && !crosses(line, [[-10, 5, 10, 15]], 4) && crosses(line, [[-10, 5, 10, 15]], 6));
  assert.ok(!crosses([], [[0, 0, 9, 9]], 5) && !crosses([[-20, 0], [0, 20]], [[-20, 15, -15, 20]], 1), 'passes the corner');
});

test('says what happened in plain words', () => {
  assert.equal(refusal('no_road_nearby'), 'No road near that point. Try closer to a street.');
  assert.equal(refusal('no_route'), 'There is no way to drive between those two points.');
  for (const code of ['wrong_origin', 'internal', undefined, 'constructor']) {
    assert.equal(refusal(code), 'Something went wrong finding that route. Try again.');
  }
  assert.deepEqual([5, 89, 91, 3569, 3571, 7260].map(duration), ['1 min', '1 min', '2 min', '59 min', '1 h 0 min', '2 h 1 min']);
  assert.equal(distance(32461), '32.5 km');
  assert.deepEqual([3, 10, 242].map(tenths), ['300 m', '1.0 km', '24.2 km']);
  assert.deepEqual(['busy', 'visitor_limit', 'rate_limit', 'daily_limit', 'no_route', 'no_road_nearby'].map(mayPass), [true, true, true, false, false, false]);
});

test('says what the two searches show, and no more', () => {
  const smart = {nodesExamined: 959, millis: 240123};
  const said = basic => verdict(smart, basic).replaceAll('\u00a0', ' ');
  assert.equal(said({nodesExamined: 2624, millis: 240123}), 'Both searches found the same fastest time. A* checked 2.7 times fewer junctions.');
  assert.equal(said({nodesExamined: 500, millis: 240123}), 'Both searches found the same fastest time. This time A* checked 1.9 times more junctions.');
  assert.equal(said({nodesExamined: 960, millis: 240123}), 'Both searches found the same fastest time. They checked about as many junctions.');
  assert.equal(said({nodesExamined: 2624, millis: 240124}),
    'The two searches disagree: A* found 240.123 seconds and Dijkstra 240.124. That should not happen.', 'not said when it is not so');
  assert.match(said(null), /could not be checked/);
  for (const basic of [null, smart, {nodesExamined: 2624, millis: 240123}, {nodesExamined: 2, millis: 1}]) {
    assert.ok(!verdict(smart, basic).includes('A* '), 'A* is never left alone at the end of a line');
  }
});

test('every name can be written with the letters in the font', () => {
  const names = JSON.parse(readFileSync(new URL('names.json', web)));
  const all = Object.values(names).flat().map(([name]) => name);
  assert.ok(all.length > 400);
  for (const name of all) assert.match(name, /^[A-Za-z0-9 '().,-]+$/);
  for (const [name, ...at] of [...names.towns, ...names.mainSuburbs, ...names.suburbs, ...names.landmarks]) assert.ok(inBox(at[0], at[1]), name);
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
