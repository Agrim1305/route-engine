// Makes web/example.json, the route the page opens with, from the service's own replies. Its road names come from the
// OpenStreetMap download, not from the page's name files. Needs target/pfx.jar, the full graph and data/raw:
//   node scripts/make_example.mjs
// With --check it writes nothing, and fails if the service or the download now gives something else.
import assert from 'node:assert/strict';
import {readFileSync, writeFileSync} from 'node:fs';
import {reaches} from '../web/drive.js';
import {toSteps} from '../web/roads.js';
import {HOW, download, rawRoads, serve} from './road_names.mjs';

const FILE = new URL('../web/example.json', import.meta.url);
const FROM = {label: 'Victoria Square', at: '-34.928520,138.600700'};
const TO = {label: 'Mount Barker', at: '-35.066610,138.858820'};

const service = await serve();
let example;
try {
  const [smart, basic] = [await service.ask(FROM.at, TO.at, 'astar', true), await service.ask(FROM.at, TO.at, 'dijkstra', false)];
  const points = smart.path.flatMap(place => toSteps(...place));
  const source = download();
  const roads = rawRoads(source, points, reaches(points, smart.meters))
    .map(({name, from, to}) => ({name, from: Math.round(from), to: Math.round(to)}));
  example = {about: {madeBy: 'node scripts/make_example.mjs', graphSha256: service.graphSha256,
    roadNames: {from: `OpenStreetMap download as of ${source.asOf}, sha256 ${source.sha256}`, how: HOW}, licence: 'see map-data-licence.txt'},
  from: FROM.label, to: TO.label, smart, basic, roads};
} finally {
  service.stop();
}

if (process.argv.includes('--check')) {
  assert.deepEqual(JSON.parse(readFileSync(FILE)), example);
  console.log('web/example.json is what the service and the download give');
} else {
  writeFileSync(FILE, `${JSON.stringify(example)}\n`);
  console.log(`${example.smart.path.length} points, ${example.roads.length} roads, graph ${example.about.graphSha256}`);
}
