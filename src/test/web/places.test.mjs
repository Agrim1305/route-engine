// Finding places by name, the roads of a route, and the drive along it.
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import test from 'node:test';
import {Drive, METRES_A_SECOND, SPEEDS, follow} from '../../../web/drive.js';
import {Places, changes, mainRoads, plain} from '../../../web/places.js';
import {readStreets, toSteps} from '../../../web/roads.js';

const web = new URL('../../../web/', import.meta.url);
const read = file => new Uint8Array(readFileSync(new URL(file, web)));
const places = new Places(JSON.parse(readFileSync(new URL('names.json', web))));
places.addStreets(['road-names.bin', 'street-names.bin'].flatMap(file => readStreets(read(file))));
const labels = text => places.find(text).found.map(({label}) => label);

test('search: towns, suburbs, landmarks and streets, however they are typed', () => {
  assert.equal(labels('norw')[0], 'Norwood');
  assert.equal(labels('MT BARKER')[0], 'Mount Barker');
  assert.equal(labels("st peter's")[0], 'St Peters', 'St is not Street at the start of a name');
  assert.equal(labels('rundle mall')[0], 'Rundle Mall');
  assert.equal(labels('pulteney st')[0], 'Pulteney Street, near Adelaide');
  assert.equal(plain(' High  St., near Willunga'), 'high street willunga');
  assert.deepEqual(places.find('  '), {found: [], more: false});
});

test('search: a street many suburbs share is listed once for each, and a suburb narrows it', () => {
  const {found, more} = places.find('high street');
  assert.ok(found.length === 6 && more);
  assert.ok(found.every(({name, about}) => name === 'High Street' && about.startsWith('near ')));
  assert.equal(new Set(found.map(({label}) => label)).size, 6, 'none twice');
  assert.equal(labels('high st willunga')[0], 'High Street, near Willunga');
  const [x, y] = toSteps(-35.27, 138.555);
  const willunga = places.find('high street, willunga').found[0];
  assert.ok(Math.hypot(willunga.x - x, willunga.y - y) < 3000, 'and it is the one there');
});

test('search: small typos are forgiven, and nonsense finds nothing', () => {
  assert.equal(labels('glenleg')[0], 'Glenelg', 'two letters swapped are one change');
  assert.equal(labels('hihg street')[0].split(',')[0], 'High Street');
  assert.ok(labels('king wiliam').some(label => label.startsWith('King William Street')));
  for (const none of ['starbucks', '12 high street', 'zzzz']) assert.deepEqual(labels(none), [], none);
  assert.deepEqual([['glenleg', 'glenelg'], ['norwod', 'norwood parade'], ['abc', 'xyz']].map(pair => changes(...pair)), [1, 1, 3]);
});

/** Two roads that cross at (1000, 1000), one of them with no name past x = 2000. */
const crossing = () => {
  const some = new Places({towns: [['Here', -35.34, 138.44]], mainSuburbs: [], landmarks: [], suburbs: []});
  some.addStreets([{text: 'Long Road', rank: 0, spots: [{x: 1000, y: 1000, angle: 0, room: 1640}]},
    {text: 'Cross Street', rank: 4, spots: [{x: 1000, y: 1000, angle: -Math.PI / 2, room: 1000}]}]);
  return some;
};

test('road names: no name where it is not certain, and every metre is accounted for', () => {
  const some = crossing();
  assert.equal(some.road(1300, 1000, 0), 'Long Road');
  assert.equal(some.road(1000, 1000), null, 'at the corner it could be either');
  assert.equal(some.road(1000, 1000, 0), 'Long Road', 'unless the way it goes tells them apart');
  assert.equal(some.road(1300, 1030, 0), null, 'too far from it');
  const metres = 3000 * 1.112 * 0.82;
  const runs = some.along([500, 1000, 3500, 1000], [0, metres]);
  assert.deepEqual(runs.map(({name}) => name), ['Long Road', null], 'crossing a street is not taking it');
  assert.equal(runs[0].from, 0);
  assert.equal(runs[1].from, runs[0].to);
  assert.equal(runs[1].to, metres);
});

test('road names: a long gap inside one road is that road, but only if no other was near in it', () => {
  const metres = 4000 * 1.112 * 0.82; // of which about 1.8 km have no name
  const named = more => {
    const some = new Places({towns: [['Here', -35.34, 138.44]], mainSuburbs: [], landmarks: [], suburbs: []});
    some.addStreets([{text: 'Long Road', rank: 0, spots: [{x: 500, y: 1000, angle: 0, room: 900}, {x: 3500, y: 1000, angle: 0, room: 900}]}, ...more]);
    return some.along([0, 1000, 4000, 1000], [0, metres]).map(({name}) => name);
  };
  assert.deepEqual(named([]), ['Long Road']);
  const beside = y => [{text: 'Other Road', rank: 0, spots: [{x: 2000, y, angle: 0, room: 60}]}]; // too short to be on it, but it is there
  assert.deepEqual(named(beside(1005)), ['Long Road', null, 'Long Road']);
  assert.deepEqual(named(beside(1050)), ['Long Road'], 'one further off does not matter');
});

test('the saved example: every metre of it is on one road or the rest, and they add up to its distance', () => {
  const {smart, basic, roads, about} = JSON.parse(readFileSync(new URL('example.json', web)));
  assert.equal(roads[0].from, 0);
  roads.slice(1).forEach(({from}, i) => assert.equal(from, roads[i].to, 'no gap and no overlap'));
  assert.equal(roads.reduce((sum, {from, to}) => sum + to - from, 0), Math.round(smart.meters));
  const {rows, rest} = mainRoads(roads, smart.meters, 5);
  assert.equal(rows.reduce((sum, {tenths}) => sum + tenths, rest), Math.round(smart.meters / 100), 'and so does what is listed');
  assert.equal(smart.millis, basic.millis);
  assert.match(about.roadNames.from, /^OpenStreetMap download as of .*, sha256 [0-9a-f]{64}$/);
});

test('road names: what is listed adds up to the distance shown', () => {
  const runs = [['A', 1260], [null, 840], ['B', 460], ['A', 360], ['C', 30]];
  let at = 0;
  const roads = runs.map(([name, long]) => ({name, from: at, to: at += long}));
  assert.deepEqual(mainRoads(roads, 2950, 5), {rows: [{name: 'A', tenths: 16}, {name: 'B', tenths: 5}], rest: 9});
  assert.deepEqual(mainRoads(roads, 2950, 1), {rows: [{name: 'A', tenths: 16}], rest: 14});
  const up = [{name: 'A', from: 0, to: 160}, {name: 'B', from: 160, to: 310}]; // both round up, the total does not
  const {rows, rest} = mainRoads(up, 310, 5);
  assert.equal(rows.reduce((sum, {tenths}) => sum + tenths, rest), 3);
});

const corner = () => new Drive([0, 0, 1000, 0, 1000, 1000], 1800); // east, then north

test('drive: one steady speed along the route, whatever the speed chosen, and it ends at the end', () => {
  for (const speed of SPEEDS) {
    const drive = corner();
    drive.speed = speed;
    for (let i = 0; i < 10; i++) drive.advance(100);
    assert.ok(Math.abs(drive.at - METRES_A_SECOND * speed) < 1e-6 || drive.at === 1800, `${speed}x`);
  }
  assert.deepEqual(SPEEDS, [4, 2, 1, 0.5, 0.25, 0.1]);
  const drive = corner();
  drive.on = false;
  drive.advance(1000);
  assert.equal(drive.at, 0, 'paused');
  drive.on = true;
  drive.advance(1e6);
  assert.deepEqual([drive.x, drive.y, drive.at, drive.left, drive.arrived], [1000, 1000, 1800, 0, true]);
});

test('drive: the road ahead points up when close, and north when far out or with reduced motion', () => {
  const settle = (zoom, calm) => {
    const drive = corner();
    const view = {x: 500, y: 500, zoom, turn: 0, low: 0.5};
    drive.join(view, zoom);
    drive.on = false;
    for (let i = 0; i < 400; i++) follow(view, drive, 16, calm);
    return view;
  };
  const near = settle(0.9, false);
  assert.ok(Math.abs(near.turn + Math.PI / 2) < 0.01, 'east is up'); // the map turns a quarter to the left
  assert.ok(Math.abs(near.x) < 1 && Math.abs(near.y) < 1 && Math.abs(near.zoom - 0.9) < 0.01, 'on the car');
  assert.ok(Math.abs(settle(0.05, false).turn) < 1e-6);
  assert.equal(settle(0.9, true).turn, 0);
});
