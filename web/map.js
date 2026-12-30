import {readRoads, readStreets, boxed, toSteps, toDegrees, inBox, BOX, STEPS} from './roads.js';
import {Names, crosses} from './names.js';
import {Places, degrees, mainRoads} from './places.js';
import {Drive, SPEEDS, between, follow, reaches} from './drive.js';
import {refusal, mayPass, duration, distance, tenths, verdict, OUTSIDE, STARTING, SILENT, NO_MATCH, MORE, SAME, NO_MAP} from './messages.js';

const SERVICE = document.querySelector('meta[name="route-service"]').content;
const EAST = Math.cos(34.93 * Math.PI / 180); // a step east is this much shorter than a step north
const METRE = STEPS / 111200; // steps
const CLOSEST = 1.2; // pixels to a step
const [WIDE, HIGH] = toSteps(BOX.north, BOX.east);

const DAY = {land: '#f3f4f0', sea: '#b5dae6', lake: '#9fcfdf', park: '#cbe4be', ink: '#17201d', name: '#36413d', water: '#113d50', green: '#245231',
  route: '#e0350f', edge: '#ffffff', done: '#a7aea9',
  pens: ['#4b5752', '#727e79', '#99a39e', '#bcc4be', '#d5dad4'], close: ['#a2aca7', '#b3bcb7', '#c1c9c4', '#cbd1cc', '#d2d8d2']};
const NIGHT = {land: '#161a19', sea: '#0f2d38', lake: '#17404e', park: '#1d3324', ink: '#f2f5f3', name: '#ccd5d0', water: '#8ac6db', green: '#93c59c',
  route: '#ff6a47', edge: '#161a19', done: '#5b6560',
  pens: ['#b9c3be', '#8d9893', '#626d68', '#424b47', '#2d3431'], close: ['#6d7873', '#5f6965', '#535d58', '#464f4b', '#3a423e']};

// From the largest roads to the smallest. `from` is the zoom, in pixels to a step, a class appears at, `width` is
// its pixels at CITY and `grow` how fast it widens with the zoom. Close up, roads are quieter so that the route stands out.
const CITY = 0.06;
const PENS = [
  {width: 3.1, grow: 0.36, from: 0},     // motorway, trunk
  {width: 2.4, grow: 0.42, from: 0},     // primary
  {width: 1.6, grow: 0.54, from: 0},     // secondary
  {width: 1.15, grow: 0.64, from: 0.012}, // tertiary
  {width: 0.75, grow: 0.72, from: 0.034}, // everything else
];

// The zooms that names appear at. Places are named first, then main roads, then streets.
const MAIN_SUBURBS_FROM = 0.0135;
const SUBURBS_FROM = 0.045;
const LANDMARKS_FROM = 0.12;
const STREETS_FROM = 0.25;
const NAME = { // sizes are for a phone and a computer
  town: {size: [16, 19], weight: 800, ink: 'ink'},
  sea: {size: [15, 17], weight: 600, ink: 'water'},
  mainSuburb: {size: [14, 16], weight: 700, ink: 'ink'},
  landmark: {size: [14, 15], weight: 700, ink: 'green'},
  suburb: {size: [14, 15], weight: 600, ink: 'name'},
  road: {size: [13, 14], weight: 600, ink: 'name'},
};
const SEA_NAME = {phone: [-34.93, 138.455], computer: [-34.93, 138.27]};
const TRIPS = [['Victoria Square', 'Mount Barker'], ['Glenelg', 'Tea Tree Gully'], ['Gawler', 'Willunga'], ['Port Adelaide', 'Norwood']];
const PATIENCE = 30000; // ms to wait for the service, which may have to start first
const REACH = 24; // pixels from an end that a finger may take hold of it

const $ = id => document.getElementById(id);
const canvas = $('map');
const pen = canvas.getContext('2d', {alpha: false});
const calm = matchMedia('(prefers-reduced-motion: reduce)');
const night = matchMedia('(prefers-color-scheme: dark)');
const upright = matchMedia('(max-width: 640px)'); // the panel is a sheet at the bottom
let ink;
// The place at the middle of the screen's width and `low` of the way down it, in steps; the pixels to a step; and how far the map is turned.
const view = {x: 0, y: 0, zoom: 0, turn: 0, low: 0.5};
let width, height, farthest;
let classes = [];
let ends = [null, null]; // the start and the end: {x, y, label, tapped}
let held = null;    // the end being dragged, and where it was
let route = null;   // what is drawn: its points in steps, how far along each is, its roads, and how much has been drawn
let drive = null;
let labels = [];    // every name there is so far, the most important first
let shapes = null;  // the sea, lakes, the River Torrens and parks
let places = null;
let zoomed = 0;     // when the zoom last changed
let stirred = 0;    // when the drive was last touched
let before = 0;     // when the last frame was drawn
let searched = 0;   // when new names were last looked for
const names = new Names();
let asked = 0;      // counts questions, so that a late answer to an old one is dropped
let waiting = false;

let cos = 1, sin = 0; // of view.turn
const turned = (x, y) => [(x - view.x) * EAST * view.zoom, (view.y - y) * view.zoom];
const across = (x, y) => {
  const [east, south] = turned(x, y);
  return width / 2 + cos * east - sin * south;
};
const down = (x, y) => {
  const [east, south] = turned(x, y);
  return height * view.low + sin * east + cos * south;
};
const onScreen = ({x, y}) => [across(x, y), down(x, y)];
function placeAt(px, py) {
  const [right, below] = [(px - width / 2) / view.zoom, (py - height * view.low) / view.zoom];
  return [view.x + (cos * right + sin * below) / EAST, view.y - (cos * below - sin * right)];
}
/** The box of the map that is on the screen, with some pixels more. */
const inView = more => boxed([[-more, -more], [width + more, -more], [-more, height + more], [width + more, height + more]]
  .flatMap(corner => placeAt(...corner)));
const meets = ({west, south, east, north}) => l => l.east > west && l.west < east && l.north > south && l.south < north;

/** Calls step with how much is done, from 0 to 1, until it is or the function this returns is called. */
function animate(ms, step) {
  let on = true;
  const begun = performance.now();
  const next = now => {
    if (!on) return;
    const part = Math.min(1, Math.max(0, now - begun) / ms);
    step(part);
    if (part < 1) requestAnimationFrame(next);
  };
  if (calm.matches) step(1);
  else requestAnimationFrame(next);
  return () => { on = false; };
}

/** Adds a line to the current path. Points nearer than the eye can tell are passed over. */
function trace({points}) {
  let px, py;
  for (let i = 0; i < points.length; i += 2) {
    const x = across(points[i], points[i + 1]), y = down(points[i], points[i + 1]);
    if (i === 0) {
      pen.moveTo(x, y);
    } else if (i + 2 < points.length && Math.abs(x - px) + Math.abs(y - py) < 0.7) {
      continue;
    } else {
      pen.lineTo(x, y);
    }
    px = x;
    py = y;
  }
}

const mix = (a, b, part) => `#${[1, 3, 5].map(i => Math.round(parseInt(a.slice(i, i + 2), 16) * (1 - part) + parseInt(b.slice(i, i + 2), 16) * part)
  .toString(16).padStart(2, '0')).join('')}`;

function draw(now) {
  waiting = false;
  if (drive) driveOn(now);
  [cos, sin] = [Math.cos(view.turn), Math.sin(view.turn)];
  pen.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
  pen.fillStyle = ink.land;
  pen.fillRect(0, 0, width, height);
  pen.lineCap = pen.lineJoin = 'round';
  const seen = meets(inView(15));
  const stroke = (lines, colour, thick) => {
    pen.strokeStyle = colour;
    pen.lineWidth = thick;
    pen.beginPath();
    for (const line of lines.filter(seen)) trace(line);
    pen.stroke();
  };
  if (shapes) {
    const [sea, lakes, river, parks] = shapes;
    for (const [each, colour] of [[parks, ink.park], [sea, ink.sea], [lakes, ink.lake]]) {
      pen.fillStyle = colour;
      pen.beginPath();
      for (const shape of each.filter(seen)) trace(shape);
      pen.fill();
    }
    stroke(river, ink.lake, Math.max(1.5, 20 * METRE * view.zoom));
  }
  const near = Math.max(0, Math.min(1, Math.log2(view.zoom / 0.08) / 3.2));
  for (let c = classes.length - 1; c >= 0; c--) {
    const {width: thick, grow, from} = PENS[c];
    if (view.zoom < from) continue;
    pen.globalAlpha = from ? Math.min(1, 0.25 + (view.zoom / from - 1) * 1.6) : 1; // it comes in gently
    stroke(classes[c], mix(ink.pens[c], ink.close[c], near), thick * (view.zoom / CITY) ** grow);
  }
  if (route) {
    const thick = (small() ? 0.8 : 1) * (1 + near * 0.9);
    const at = drive ? drive.at : 0;
    pen.globalAlpha = held ? 0.35 : 1; // an end is being moved: this is the old way
    if (route.shown > 0) stroke([part(0, route.shown)], ink.edge, 9 * thick);
    if (at > 0) stroke([part(0, at)], ink.done, 5 * thick);
    if (route.shown > at) stroke([part(at, route.shown)], ink.route, 5 * thick);
  }
  pen.globalAlpha = 1;
  writeNames(now);
  ends.forEach((end, i) => end && !(drive && Math.hypot(...onScreen(end).map((v, k) => v - onScreen(drive)[k])) < 30) && pin(...onScreen(end), i));
  if (drive) {
    car();
    if (drive.on || now - stirred < 2500) redraw();
  }
}

/** The part of the route between two distances along it, in metres. */
function part(from, to) {
  const {points, reach} = route;
  if (from <= 0 && to >= reach.at(-1)) return route;
  const some = [];
  const add = (i, metres) => { // the place that far along, between points i - 1 and i
    const share = (metres - reach[i - 1]) / (reach[i] - reach[i - 1] || 1);
    some.push(points[2 * i - 2] + (points[2 * i] - points[2 * i - 2]) * share, points[2 * i - 1] + (points[2 * i + 1] - points[2 * i - 1]) * share);
  };
  let i = 1;
  while (i < reach.length - 1 && reach[i] < from) i++;
  add(i, from);
  for (; i < reach.length - 1 && reach[i] < to; i++) some.push(points[2 * i], points[2 * i + 1]);
  add(i, to);
  return boxed(some);
}

const small = () => Math.min(width, height) < 600; // a phone, whichever way up
const pinSize = () => (small() ? 7 : 8);

function pin(x, y, i) { // the start is round and the end square
  const size = pinSize();
  pen.beginPath();
  if (i) pen.roundRect(x - size, y - size, 2 * size, 2 * size, 4);
  else pen.arc(x, y, size, 0, 7);
  pen.lineWidth = 8;
  pen.strokeStyle = ink.edge;
  pen.stroke();
  pen.fillStyle = i ? ink.route : ink.edge;
  pen.fill();
  pen.lineWidth = 4;
  pen.strokeStyle = i ? ink.route : ink.ink;
  pen.stroke();
}

function car() {
  pen.save();
  pen.translate(...onScreen(drive));
  pen.rotate(drive.heading + view.turn + Math.PI / 2);
  pen.beginPath();
  for (const [x, y] of [[0, -17], [12, 13], [0, 7], [-12, 13]]) pen.lineTo(x, y);
  pen.closePath();
  pen.lineWidth = 7;
  pen.strokeStyle = ink.edge;
  pen.stroke();
  pen.fillStyle = ink.ink;
  pen.fill();
  pen.restore();
}

/** The names of places, or of streets, as labels for Names. */
const label = (style, tier, from, until, text, more) => ({text, kind: 'place', style, tier, from, until, ...more});
function placeLabels({towns, mainSuburbs, landmarks, suburbs}) {
  const places = (rows, ...how) => rows.map(([text, lat, lon]) => label(...how, text, {place: toSteps(lat, lon)}));
  return [
    ...places(towns, 'town', 0, 0, Infinity),
    label('sea', 1, 0, SUBURBS_FROM, 'Gulf St Vincent', {place: [...toSteps(...SEA_NAME.phone), ...toSteps(...SEA_NAME.computer)]}),
    ...places(mainSuburbs, 'mainSuburb', 2, MAIN_SUBURBS_FROM, Infinity),
    ...places(landmarks, 'landmark', 3, LANDMARKS_FROM, Infinity),
    ...places(suburbs, 'suburb', 4, SUBURBS_FROM, Infinity),
  ];
}
const streetLabels = (streets, tier, from, until = Infinity) => streets.flatMap(({text, rank, spots}) =>
  spots.map(spot => label('road', tier + rank, from, until, text, {kind: 'road', spot, place: [spot.x, spot.y]})));
/** Main roads have spots for the suburb view, ranked from 3, and others that follow the road closely enough for the streets. */
const mainRoadLabels = roads => [
  ...streetLabels(roads.filter(({rank}) => rank > 2), 2, SUBURBS_FROM, STREETS_FROM),
  ...streetLabels(roads.filter(({rank}) => rank < 3), 5, STREETS_FROM),
];
function addLabels(more) {
  const room = each => each.spot?.room ?? 0;
  for (const each of more) Object.assign(each, boxed(each.place)); // so that a label far from the screen costs nothing
  labels = [...labels, ...more].sort((a, b) => a.tier - b.tier || room(b) - room(a));
  redraw();
}

/** The most names of each kind at once, 12 in all on a phone and 25 on a computer. Fewer when following close to. */
function quota() {
  if (view.zoom < SUBURBS_FROM) return {place: small() ? 12 : 25, road: 0};
  if (view.zoom < STREETS_FROM) return small() ? {place: 7, road: 5} : {place: 15, road: 10};
  if (drive && !drive.loose) return {place: 2, road: small() ? 5 : 9};
  return small() ? {place: 3, road: 9} : {place: 6, road: 19};
}

const ruler = document.createElement('canvas').getContext('2d'); // so that its font is seldom changed, which is slow
let ruled = '';
function measured(each) {
  const {size, weight} = NAME[each.style];
  const pixels = size[small() ? 0 : 1];
  if (each.pixels !== pixels) {
    each.pixels = pixels;
    each.font = `${weight} ${pixels}px Overpass, system-ui, sans-serif`;
    if (ruled !== each.font) ruler.font = ruled = each.font;
    each.width = ruler.measureText(each.text).width;
    each.height = pixels * 1.15;
  }
  return each;
}

/** The angle a street's name is written at. One on the screen turns over only once it is well past upright, so that it does not flutter. */
function readable(each) {
  const angle = each.spot.angle + view.turn;
  const over = Math.cos(angle + (each.over ? Math.PI : 0));
  if (over < (names.shown.has(each) ? -0.2 : 0)) each.over = !each.over;
  return angle + (each.over ? Math.PI : 0);
}

/** Where a label may go on the screen now. With a route, only the main towns and names near its ends may stay, until it is followed. */
function spotsOf(each) {
  const near = (x, y) => !route || drive || ends.some(end => end && Math.hypot(across(end.x, end.y) - x, down(end.x, end.y) - y) < (small() ? 110 : 190));
  const {width: w, height: h, style} = measured(each);
  if (each.spot) {
    const [x, y] = [across(...each.place), down(...each.place)];
    const room = each.spot.room * METRE * view.zoom;
    return [{x, y, angle: readable(each), width: w, height: h, fits: w < room && near(x, y), roomy: w + 16 < room}];
  }
  if (style === 'sea') {
    const place = small() ? each.place.slice(0, 2) : each.place.slice(2);
    return [{x: across(...place), y: down(...place), angle: small() ? -Math.PI / 2 : 0, width: w, height: h, fits: !route, roomy: true}];
  }
  const [x, y] = [across(...each.place), down(...each.place)];
  const aside = w / 2 + pinSize() + 17, above = h / 2 + pinSize() + 17;
  // Only a name right at an end may stand beside it: moved from anywhere else it would mislead.
  const atEnd = ends.some(end => end && Math.hypot(across(end.x, end.y) - x, down(end.x, end.y) - y) < 30);
  const spots = [[0, 0], ...(atEnd ? [[aside, 0], [-aside, 0], [0, above], [0, -above]] : [])];
  // Among the streets, Adelaide's name gives way to theirs, unless there is a route.
  const until = each.text === 'Adelaide' && !route ? STREETS_FROM : Infinity;
  return spots.map(([dx, dy]) => ({x: x + dx, y: y + dy, angle: 0, width: w, height: h,
    fits: (style === 'town' || near(x, y)) && view.zoom <= until * 1.1, roomy: view.zoom <= until}));
}

function writeNames(now) {
  const panels = drive ? '#drive, #view, #speeds, #zoom, footer' : '#panel, #zoom, footer';
  const boxes = [...document.querySelectorAll(panels)].filter(each => each.offsetWidth).map(each => {
    const {left, top, right, bottom} = each.getBoundingClientRect();
    return [left, top, right, bottom];
  });
  for (const [each, size] of [...ends.map(end => [end, pinSize() + 5]), [drive, 20]]) {
    if (!each) continue;
    const [x, y] = onScreen(each);
    boxes.push([x - size, y - size, x + size, y + size]);
  }
  const line = [];
  for (let i = 0; route && i < route.points.length; i += 2) {
    const x = across(route.points[i], route.points[i + 1]), y = down(route.points[i], route.points[i + 1]);
    const last = line.at(-1);
    if (!last || i + 2 === route.points.length || Math.abs(x - last[0]) + Math.abs(y - last[1]) > 1) line.push([x, y]);
  }
  const most = quota();
  // Names on the screen are checked in every frame. New ones, among tens of thousands, are looked for ten times a second.
  const settled = now - zoomed > 150;
  const search = settled && now - searched > 100;
  if (search) searched = now;
  const apart = kind => Math.sqrt(width * height / most[kind]);
  const seen = search && meets(inView(200));
  const near = search ? labels.filter(l => l.from <= view.zoom && seen(l)) : [];
  const more = names.update(near, {
    now, zoom: view.zoom, width, height, quota: most, spots: spotsOf, settled: search,
    gap: tier => (tier >= 4 ? 0.5 * apart(tier === 4 ? 'place' : 'road') : 0),
    hit: (some, margin) => some.some(([l, t, r, b]) => boxes.some(box =>
      l - margin < box[2] && r + margin > box[0] && t - margin < box[3] && b + margin > box[1])) || crosses(line, some, margin + 5),
  }, calm.matches ? Infinity : Math.min(34, now - before));
  before = now;
  pen.textAlign = 'center';
  pen.textBaseline = 'middle';
  pen.lineWidth = 5;
  for (const {label: each, x, y, angle, solid} of names.shown.values()) {
    pen.save();
    pen.globalAlpha = solid;
    pen.translate(x, y);
    pen.rotate(angle);
    pen.font = each.font;
    pen.strokeStyle = each.style === 'sea' ? ink.sea : ink.land;
    pen.fillStyle = ink[NAME[each.style].ink];
    pen.strokeText(each.text, 0, 0);
    pen.fillText(each.text, 0, 0);
    pen.restore();
  }
  if (more || settled && !search) redraw();
}

function redraw() {
  if (!waiting) {
    waiting = true;
    requestAnimationFrame(draw);
  }
}

async function load(file) {
  const reply = await fetch(file);
  if (!reply.ok) throw new Error(`${file}: ${reply.status}`);
  return new Uint8Array(await reply.arrayBuffer());
}
const loadJson = async file => JSON.parse(new TextDecoder().decode(await load(file)));

/** Gets a file of street names the first time it is wanted, and again later if that fails. Its names go on the map. */
const wanted = new Map();
function streetsIn(file, toLabels) {
  if (!wanted.has(file)) {
    const streets = load(file).then(readStreets);
    streets.then(each => addLabels(toLabels(each))).catch(error => { // the map is still useful without it
      console.error(error);
      setTimeout(() => wanted.delete(file), 10000);
    });
    wanted.set(file, streets);
  }
  return wanted.get(file);
}
const mainStreets = () => streetsIn('road-names.bin', mainRoadLabels);
const otherStreets = () => streetsIn('street-names.bin', streets => streetLabels(streets, 8, STREETS_FROM));

/** Every street, for finding places and naming roads. Whether they are here. */
async function streetsKnown() {
  try {
    const [main, other] = await Promise.all([mainStreets(), otherStreets(), ready]);
    if (!places.grid) places.addStreets([...main, ...other]);
    return true;
  } catch {
    return false;
  }
}

/** What follows any change of zoom: new names wait for it to stop. */
function rezoomed() {
  zoomed = performance.now();
  setTimeout(redraw, 170);
}

/** Gets the names of roads as someone zooms in to where they show, or follows the drive. The opening view does not. */
function namesFor() {
  if (view.zoom > SUBURBS_FROM * 0.7) mainStreets().catch(() => {});
  if (view.zoom > STREETS_FROM * 0.7) otherStreets().catch(() => {});
}

// ---- The camera ----

let stopFlying = () => {};
let stopZooming = () => {};
function stopCamera() {
  stopFlying();
  stopZooming();
}

function fly(to) {
  stopCamera();
  const from = {...view};
  const turn = Math.atan2(Math.sin(to.turn - from.turn), Math.cos(to.turn - from.turn));
  stopFlying = animate(900, part => {
    const eased = part < 0.5 ? 4 * part ** 3 : 1 - (2 - 2 * part) ** 3 / 2;
    Object.assign(view, between(from, to, eased), {turn: from.turn + turn * eased, low: from.low + (to.low - from.low) * eased});
    rezoomed();
    redraw();
  });
}

/** The part of the screen the panel leaves free. */
function clear() {
  if (drive) return {left: 0, right: width, bottom: $('drive').offsetTop - 56};
  const panel = $('panel');
  return upright.matches ? {left: 0, right: width, bottom: Math.max(height * 0.3, height - panel.offsetHeight + folded)}
    : {left: panel.offsetLeft + panel.offsetWidth, right: width, bottom: height};
}

/** The view, north up, in which a box fills the free part of the screen, less `edge` pixels all round. */
function fitted({west, south, east, north}, edge = small() ? 40 : 80) {
  const {left, right, bottom} = clear();
  const zoom = Math.min(CLOSEST, Math.max(20, right - left - 2 * edge) / Math.max(1, (east - west) * EAST),
    Math.max(20, bottom - 2 * edge) / Math.max(1, north - south));
  return {zoom, turn: 0, low: 0.5, x: (west + east) / 2 - (left + right - width) / 2 / (zoom * EAST),
    y: (south + north) / 2 + (bottom - height) / 2 / zoom};
}

/** Whether any of the route is off the screen or under the panel. */
function hidden() {
  const {left, bottom} = clear();
  const [w, n, e, s] = [across(route.west, route.north), down(route.west, route.north), across(route.east, route.south), down(route.east, route.south)];
  return w < 0 || e > width || n < 0 || s > height || ends.some(end => {
    const [x, y] = onScreen(end);
    return y > bottom || x < left && y < $('panel').offsetTop + $('panel').offsetHeight;
  });
}

function resize() {
  const first = !width;
  const whole = !first && route && !drive && !hidden();
  width = innerWidth;
  height = innerHeight;
  canvas.width = width * devicePixelRatio;
  canvas.height = height * devicePixelRatio;
  farthest = Math.min(width / (WIDE * EAST), height / HIGH) * 0.8;
  fold();
  if (first) Object.assign(view, fitted({west: 0, south: 0, east: WIDE, north: HIGH}, 4));
  else if (whole && hidden()) Object.assign(view, fitted(route)); // it still shows all of what it did
  view.zoom = Math.max(farthest, view.zoom);
  rezoomed();
  redraw();
}

/** Keeps the middle of what the panel leaves free on the map. */
function keepIn() {
  const {left, right, bottom} = clear();
  const [x, y] = placeAt((left + right) / 2, bottom / 2);
  view.x += Math.max(0, Math.min(WIDE, x)) - x;
  view.y += Math.max(0, Math.min(HIGH, y)) - y;
}

function move(dx, dy) {
  view.x -= (cos * dx + sin * dy) / (view.zoom * EAST);
  view.y += (cos * dy - sin * dx) / view.zoom;
  keepIn();
  redraw();
}

/** Zooms, keeping the place under (px, py) where it is. When following, that is the car. */
function zoom(by, px, py) {
  if (drive) stirred = performance.now();
  if (drive && !drive.loose) {
    drive.zoomBy(by, view, farthest, CLOSEST);
    redraw();
    return;
  }
  const [x, y] = placeAt(px, py);
  view.zoom = Math.max(farthest, Math.min(CLOSEST, view.zoom * by));
  const [nx, ny] = placeAt(px, py);
  view.x += x - nx;
  view.y += y - ny;
  keepIn();
  rezoomed();
  namesFor();
  redraw();
}

/** Zooms over a moment. Pressed again before it is done, what is left is added to the next. */
let toZoom = 1;
function glide(by, px = width / 2, py = height / 2) {
  if (drive && !drive.loose) return zoom(by);
  stopCamera();
  toZoom *= by;
  const all = toZoom;
  let done = 0;
  const [x, y] = [px, py];
  stopZooming = animate(220, part => {
    const eased = 1 - (1 - part) ** 3;
    zoom(all ** (eased - done), x, y);
    done = eased;
    toZoom = all ** (1 - eased);
  });
  return undefined;
}

// ---- Choosing the ends ----

/** Says how things are. `aloud` is only for screen readers, when the screen shows it already. */
function tell(message, aloud = false) {
  $('say').textContent = message;
  $('say').classList.toggle('unseen', aloud);
}

function clearRoute() {
  asked++;
  route = null;
  $('answer').hidden = $('retry').hidden = true;
  $('panel').classList.remove('found');
  fold();
}

function showEnds() {
  fields.forEach((field, i) => {
    field.value = ends[i]?.label ?? '';
    field.placeholder = field.value || HINT;
  });
}

/** Moves on from a change of the ends: asks for a route if there are two. `refit` is whether the view should go to it. */
function changed(refit) {
  clearRoute();
  $('trips').hidden = true;
  showEnds();
  if (ends[0] && ends[1]) find(refit);
  else tell(ends[0] ? 'Now choose where to go.' : 'Now choose where to start.');
  redraw();
}

/** An end at a place someone pointed at. It is named by its road once the street names are here. */
function pointed(x, y) {
  const end = {x, y, tapped: true, label: places?.describe(x, y) ?? 'Chosen on the map'};
  streetsKnown().then(known => {
    if (!known || !ends.includes(end)) return;
    end.label = places.describe(end.x, end.y);
    if (!$('panel').contains(document.activeElement) || document.activeElement.tagName !== 'INPUT') showEnds();
  });
  return end;
}

/** Picks the place at a spot on the screen: for the field being filled in, or as a new start if there are two ends. */
function pick(px, py, field = -1) {
  const place = placeAt(px, py);
  if (!inBox(...toDegrees(...place))) {
    tell(OUTSIDE);
    return;
  }
  if (field < 0 && ends[0] && ends[1]) ends = [null, null];
  ends[field >= 0 ? field : ends[0] ? 1 : 0] = pointed(...place);
  changed(false);
}

/** The service's answer, trying again while there is none. Null if the visitor has moved on. */
async function ask(algorithm, path, question, [from, to]) {
  const begun = performance.now();
  for (;;) {
    let reply, body;
    try {
      reply = await fetch(`${SERVICE}/route`, {method: 'POST', headers: {'Content-Type': 'text/plain'},
        body: `from=${from}&to=${to}&algorithm=${algorithm}&path=${path}`,
        signal: AbortSignal.timeout(Math.max(1, PATIENCE - (performance.now() - begun)))});
      body = await reply.json();
    } catch { // no answer, or not one of ours
      if (question !== asked) return null;
      if (performance.now() - begun > PATIENCE - 1000) throw new Error(SILENT);
      await new Promise(resolve => setTimeout(resolve, 1000));
      if (question !== asked) return null;
      continue;
    }
    if (question !== asked) return null;
    if (!reply.ok) throw Object.assign(new Error(refusal(body.error?.code)), {code: body.error?.code});
    return body;
  }
}

async function find(refit) {
  const question = ++asked;
  const between = ends.map(degrees);
  tell('Finding the fastest way…');
  const slow = setTimeout(() => question === asked && tell(STARTING), 1000);
  let smart;
  try {
    smart = await ask('astar', true, question, between);
  } catch (error) {
    tell(error.message);
    $('retry').hidden = !mayPass(error.code);
    return;
  } finally {
    clearTimeout(slow);
  }
  if (!smart) return;
  if (smart.path.length < 2 || !smart.meters) {
    tell(SAME);
    return;
  }
  const shown = show(smart, null, refit);
  streetsKnown().then(known => {
    if (route === shown) showRoads(known ? places.along([...shown.points], shown.reach) : []);
  });
  let basic = null;
  try {
    basic = await ask('dijkstra', false, question, between);
  } catch { // the route stands without the comparison
  }
  if (question === asked) compare(smart, basic);
}

/** Shows a reply from the service. */
function show(smart, roads, refit) {
  const points = Float64Array.from(smart.path.flatMap(place => toSteps(...place)));
  route = {...boxed(points), meters: smart.meters, reach: reaches(points, smart.meters), roads: [], shown: 0};
  ends.forEach((end, i) => { [end.x, end.y] = i ? points.slice(-2) : points; });
  $('time').replaceChildren(...duration(smart.seconds).split(' ').flatMap((word, i) => {
    const unit = document.createElement('small');
    unit.textContent = word;
    return [i ? ' ' : '', i % 2 ? unit : word];
  }));
  $('distance').textContent = distance(smart.meters);
  $('saved').hidden = !roads;
  $('smart').textContent = smart.nodesExamined.toLocaleString('en-AU');
  $('basic').textContent = $('verdict').textContent = '';
  $('smartBar').style.transform = $('basicBar').style.transform = '';
  $('answer').hidden = false;
  $('panel').classList.add('found');
  tell(`${duration(smart.seconds)}, ${distance(smart.meters)}.`, true);
  showRoads(roads);
  fold(true);
  if (refit || hidden()) fly(fitted(route));
  const mine = route;
  animate(900, part => {
    mine.shown = mine.meters * part;
    redraw();
  });
  return route;
}

/** Lists the main roads, and draws them all as a ribbon. Null while they are being worked out. */
function showRoads(roads) {
  const {meters} = route;
  route.roads = roads ?? [];
  const pieces = route.roads.length ? route.roads : [{name: null, from: 0, to: meters}];
  $('ribbon').replaceChildren(...pieces.map(({name, from, to}) => {
    const piece = document.createElement('i');
    piece.style.flexGrow = to - from;
    piece.className = !name ? 'unnamed' : (to - from) / meters < 0.12 ? 'minor' : '';
    return piece;
  }));
  const {rows, rest} = mainRoads(route.roads, meters, 5);
  const row = (name, count, kind = '') => {
    const item = document.createElement('li'), long = document.createElement('span');
    long.textContent = tenths(count);
    item.className = kind;
    item.append(name, long);
    return item;
  };
  $('roads').replaceChildren(...rows.map(({name, tenths: count}) => row(name, count)),
    ...(rest ? [row(rows.length ? 'Other roads, or not sure' : roads ? 'Roads we could not name' : 'Working out the roads…', rest, 'rest')] : []));
}

/** Shows the two counts side by side. */
function compare(smart, basic) {
  const most = Math.max(smart.nodesExamined, basic?.nodesExamined ?? 0) || 1;
  $('basic').textContent = basic ? basic.nodesExamined.toLocaleString('en-AU') : 'no reply';
  $('smartBar').style.transform = `scaleX(${smart.nodesExamined / most})`;
  $('basicBar').style.transform = `scaleX(${(basic?.nodesExamined ?? 0) / most})`;
  $('verdict').textContent = verdict(smart, basic);
  tell(`${$('say').textContent} ${$('verdict').textContent}`, true);
}

// ---- The search fields ----

const fields = [$('from'), $('to')];
const HINT = fields[0].placeholder;
let active = 0;   // the field in use
let edited = false; // whether anything has been typed in it
let options = []; // what it offers
let chosen = 0;   // the one Enter would take

function suggest() {
  edited = true;
  const {found, more} = places?.find(fields[active].value) ?? {found: [], more: false};
  options = found;
  chosen = 0;
  $('list').replaceChildren(...options.map(({name, about}, i) => {
    const item = document.createElement('li'), strong = document.createElement('b'), rest = document.createElement('span');
    item.id = `option${i}`;
    item.role = 'option';
    strong.textContent = name;
    rest.textContent = about;
    item.append(strong, rest);
    item.addEventListener('click', () => choose(i));
    return item;
  }));
  mark();
  const typed = fields[active].value.trim();
  $('answer').hidden = !!typed || !route;
  $('retry').hidden = true;
  if (!typed) tell('');
  else if (options.length) tell(more ? MORE : '');
  else tell(places?.grid ? NO_MATCH : 'Loading the street names…');
}

function mark() {
  $('list').hidden = !options.length;
  [...$('list').children].forEach((item, i) => item.setAttribute('aria-selected', String(i === chosen)));
  fields.forEach((field, i) => {
    const open = i === active && options.length > 0;
    field.setAttribute('aria-expanded', String(open));
    if (open) field.setAttribute('aria-activedescendant', `option${chosen}`);
    else field.removeAttribute('aria-activedescendant');
  });
}

/** Puts the fields back as they were. */
function closeSearch() {
  options = [];
  mark();
  showEnds();
  $('panel').classList.remove('typing');
  $('answer').hidden = !route;
  if (edited && !$('say').classList.contains('unseen')) tell(route || !$('trips').hidden ? '' : ends[0] ? 'Now choose where to go.' : 'Now choose where to start.');
  edited = false;
  fold();
}

function choose(i) {
  const {x, y, label} = options[i];
  const field = active;
  options = [];
  ends[field] = {x, y, label};
  mark();
  if (ends[1 - field]) canvas.focus({preventScroll: true});
  else fields[1 - field].focus();
  changed(true);
}

$('list').addEventListener('mousedown', event => event.preventDefault()); // the field keeps the focus, in Safari too
fields.forEach((field, i) => {
  field.addEventListener('focus', async () => {
    closeSearch(); // of the other field
    active = i;
    aim(false);
    $('panel').classList.add('typing');
    field.value = ''; // the old name shows as the hint. Selecting it instead does not last in Safari on a phone
    const known = await streetsKnown();
    if (document.activeElement !== field || !field.value.trim() || field.value === ends[i]?.label) return;
    if (known) suggest();
    else tell('The street names could not be loaded. Suburbs still work; try again in a moment.');
  });
  field.addEventListener('input', suggest);
  field.addEventListener('keydown', event => {
    const by = {ArrowDown: 1, ArrowUp: -1}[event.key];
    if (by && options.length) {
      event.preventDefault();
      chosen = (chosen + by + options.length) % options.length;
      mark();
    } else if (event.key === 'Enter' && options.length) {
      choose(chosen);
    } else if (event.key === 'Escape') {
      canvas.focus({preventScroll: true});
    }
  });
});
document.querySelector('.ends').addEventListener('focusout', ({relatedTarget}) => {
  if (!fields.includes(relatedTarget)) closeSearch();
});
$('swap').addEventListener('click', () => {
  ends.reverse();
  if (ends[0] || ends[1]) changed(false);
});
$('retry').addEventListener('click', () => {
  $('retry').hidden = true;
  canvas.focus({preventScroll: true});
  find(true);
});

function offerTrips() {
  tell('Search, or tap the map. Or try one of these:');
  $('trips').replaceChildren(...TRIPS.map(trip => {
    const button = document.createElement('button'), to = document.createElement('span');
    button.type = 'button';
    to.textContent = ' to ';
    button.append(trip[0], to, trip[1]);
    button.addEventListener('click', () => {
      ends = trip.map(name => {
        const {x, y, label} = places.rows.find(row => row.name === name);
        return {x, y, label};
      });
      canvas.focus({preventScroll: true}); // the button pressed goes
      changed(true);
    });
    return button;
  }));
  $('trips').hidden = false;
  fold();
}

// ---- The sheet on a phone: folded, it shows the answer but not the details ----

let folded = 0;     // how many pixels it is moved down
let wide = false;   // whether it was opened
/** Puts the sheet where it should be. `again` folds it for a new answer. */
function fold(again = false) {
  if (again) wide = false;
  const panel = $('panel');
  const fits = upright.matches && !$('answer').hidden;
  if (fits && !wide) panel.scrollTop = 0;
  folded = fits && !wide ? Math.max(0, panel.offsetHeight - $('more').offsetTop) : 0;
  panel.style.setProperty('--down', `${folded}px`);
  panel.classList.toggle('folded', folded > 0);
  $('grip').setAttribute('aria-expanded', String(!folded));
}
{
  const [panel, grip] = [$('panel'), $('grip')];
  let start = null; // where the drag began, and how far down the sheet was
  let moved = false, speed = 0, last;
  grip.addEventListener('pointerdown', event => {
    grip.setPointerCapture(event.pointerId);
    start = [event.clientY, panel.getBoundingClientRect().bottom - height]; // wherever it is, even on its way
    last = [event.clientY, event.timeStamp];
    moved = false;
    speed = 0;
  });
  grip.addEventListener('pointermove', event => {
    if (!start) return;
    const by = event.clientY - start[0];
    if (Math.abs(by) > 5) moved = true;
    if (!moved) return;
    speed = (event.clientY - last[0]) / Math.max(1, event.timeStamp - last[1]);
    last = [event.clientY, event.timeStamp];
    panel.classList.add('held');
    panel.style.setProperty('--down', `${Math.max(0, start[1] + by)}px`);
  });
  for (const over of ['pointerup', 'pointercancel']) {
    grip.addEventListener(over, () => {
      if (!start) return;
      const at = panel.getBoundingClientRect().bottom - height;
      start = null;
      panel.classList.remove('held');
      if (!moved) return;
      setTimeout(() => { moved = false; }); // after the click that a mouse sends
      wide = at + speed * 180 < (panel.offsetHeight - $('more').offsetTop) / 2; // it goes where the flick was heading
      fold();
    });
  }
  grip.addEventListener('click', () => {
    if (!moved) {
      wide = folded > 0;
      fold();
    }
  });
  panel.addEventListener('transitionend', redraw); // names may come back where it was
  new ResizeObserver(() => { if (!start) fold(); }).observe($('more'));
}
const seen = () => document.documentElement.style.setProperty('--seen', `${visualViewport.height}px`);
visualViewport.addEventListener('resize', seen);
seen();

// ---- Following the drive ----

const closeUp = () => (small() ? 0.75 : 0.95);

function startDrive() {
  if (!route) return;
  route.shown = route.meters;
  stopCamera();
  drive = new Drive(route.points, route.meters);
  drive.join(view, closeUp());
  drive.last = 0;
  aim(false);
  document.body.classList.add('driving');
  setSpeed(1);
  setOn(true);
  setLoose(false);
  $('pause').focus({preventScroll: true});
}

function stopDrive() {
  drive = null;
  showSpeeds(false);
  document.body.classList.remove('driving');
  $('follow').focus({preventScroll: true});
  fly(fitted(route));
}

/** The next moment of the drive: moves the car, and the map with it unless that is loose. */
function driveOn(now) {
  const ms = drive.last ? Math.min(250, now - drive.last) : 16; // a tab that was hidden does not jump ahead
  drive.last = now;
  drive.advance(ms);
  if (!drive.loose) {
    const was = view.zoom;
    follow(view, drive, ms, calm.matches, (clear().bottom - 30) / height);
    if (Math.abs(view.zoom / was - 1) > 0.002) {
      rezoomed();
      namesFor();
    }
  }
  const road = route.roads.find(({to}) => drive.at < to)?.name;
  write('road', drive.arrived ? "You've arrived" : road ?? 'Road name not certain');
  write('left', drive.arrived ? ends[1].label : `${tenths(Math.round(drive.left / 100))} to go`);
  $('bar').firstElementChild.style.transform = `scaleX(${drive.at / drive.total})`;
  if (drive.arrived && drive.on) setOn(false);
}
const write = (id, text) => { if ($(id).textContent !== text) $(id).textContent = text; }; // only a change is read aloud

function stir() {
  stirred = performance.now();
  redraw();
}

function setOn(on) {
  drive.on = on;
  $('pauseIcon').toggleAttribute('hidden', !on);
  $('playIcon').toggleAttribute('hidden', on);
  $('pause').setAttribute('aria-label', on ? 'Pause' : 'Play');
  stir();
}

function setLoose(loose) {
  drive.loose = loose;
  $('view').textContent = loose ? 'Back to the car' : 'See the whole route';
  stir();
}

function setSpeed(speed) {
  drive.speed = speed;
  $('speed').textContent = `${speed}x`;
  $('speed').setAttribute('aria-label', `Playback speed, ${speed}x`);
  for (const button of speedButtons) button.setAttribute('aria-pressed', String(Number(button.value) === speed));
}

function showSpeeds(open) {
  $('speeds').hidden = !open;
  $('speed').setAttribute('aria-expanded', String(open));
  if (open) $('speeds').querySelector('[aria-pressed=true]').focus({preventScroll: true});
  redraw();
}

const speedButtons = SPEEDS.map(speed => {
  const button = document.createElement('button');
  button.type = 'button';
  button.value = speed;
  button.textContent = `${speed}x`;
  button.addEventListener('click', () => {
    setSpeed(speed);
    showSpeeds(false);
    $('speed').focus({preventScroll: true});
  });
  return button;
});
$('speeds').append(...speedButtons);
$('speeds').addEventListener('keydown', event => {
  const by = {ArrowDown: 1, ArrowRight: 1, ArrowUp: -1, ArrowLeft: -1}[event.key];
  if (!by) return;
  event.preventDefault();
  speedButtons[(speedButtons.indexOf(document.activeElement) + by + speedButtons.length) % speedButtons.length].focus();
});
$('speeds').addEventListener('focusout', ({relatedTarget}) => {
  if (relatedTarget && !relatedTarget.closest('#speeds, #speed')) showSpeeds(false);
});
$('speed').addEventListener('click', () => showSpeeds($('speeds').hidden));
addEventListener('pointerdown', ({target}) => {
  if (!$('speeds').hidden && !target.closest('#speeds, #speed')) showSpeeds(false);
}, true);
$('follow').addEventListener('click', startDrive);
$('stop').addEventListener('click', stopDrive);
$('pause').addEventListener('click', () => {
  if (drive.arrived) drive.restart();
  setOn(!drive.on);
});
$('view').addEventListener('click', () => {
  stopCamera();
  if (drive.loose) {
    drive.join(view, closeUp());
    setLoose(false);
  } else {
    setLoose(true);
    fly(fitted(route));
  }
});
addEventListener('keydown', event => {
  if (event.key !== 'Escape' || !drive) return;
  if ($('speeds').hidden) {
    stopDrive();
  } else {
    showSpeeds(false);
    $('speed').focus({preventScroll: true});
  }
});

// ---- Mouse, pen and fingers: one drags the map or an end, two pinch, and one that barely moves picks a place ----

const fingers = new Map();
let strayed = 0;
let pinched = false;
let filling = -1; // the field being filled in when the map was pressed

/** Puts back an end that was being dragged. */
function letGo() {
  if (held?.moved) Object.assign(held.end, held.was);
  held = null;
  redraw();
}

canvas.addEventListener('pointerdown', event => {
  stopCamera();
  if (fingers.size === 0) {
    strayed = 0;
    pinched = false;
    filling = fields.indexOf(document.activeElement);
    const end = drive ? null : ends.findLast(each => each && Math.hypot(across(each.x, each.y) - event.clientX, down(each.x, each.y) - event.clientY) < REACH);
    held = end ? {end, was: {x: end.x, y: end.y}, moved: false} : null;
  }
  fingers.set(event.pointerId, [event.clientX, event.clientY]);
  canvas.setPointerCapture(event.pointerId);
});
canvas.addEventListener('pointermove', event => {
  const was = fingers.get(event.pointerId);
  if (!was) return;
  const now = [event.clientX, event.clientY];
  const dx = now[0] - was[0], dy = now[1] - was[1];
  strayed += Math.hypot(dx, dy);
  fingers.set(event.pointerId, now);
  const following = drive && !drive.loose;
  if (fingers.size > 1) {
    if (held) letGo();
    strayed = Infinity;
    pinched = true;
    const [other] = [...fingers].filter(([id]) => id !== event.pointerId).map(([, at]) => at);
    if (!following) move(dx / 2, dy / 2);
    zoom(Math.hypot(now[0] - other[0], now[1] - other[1]) / Math.max(1, Math.hypot(was[0] - other[0], was[1] - other[1])),
      (now[0] + other[0]) / 2, (now[1] + other[1]) / 2);
  } else if (strayed <= 6) {
    // it may yet be a tap
  } else if (held) {
    held.moved = true;
    [held.end.x, held.end.y] = placeAt(...now);
    redraw();
  } else if (!following || !pinched) { // the finger left over from a pinch does not let go of the car
    if (following) setLoose(true); // it drives on
    move(dx, dy);
  }
});
for (const over of ['pointerup', 'pointercancel']) {
  canvas.addEventListener(over, event => {
    if (!fingers.delete(event.pointerId) || fingers.size) return;
    if (over === 'pointercancel') {
      letGo();
    } else if (held?.moved) {
      const {end} = held;
      const place = [end.x, end.y];
      letGo();
      if (inBox(...toDegrees(...place))) {
        ends[ends.indexOf(end)] = pointed(...place);
        changed(false);
      } else {
        tell(OUTSIDE);
      }
    } else if (strayed <= 6 && !held && !drive) {
      pick(event.clientX, event.clientY, filling);
    }
    held = null;
  });
}
canvas.addEventListener('wheel', event => {
  event.preventDefault();
  aim(false);
  stopCamera();
  zoom(Math.exp(-event.deltaY * (event.deltaMode ? 0.05 : event.ctrlKey ? 0.01 : 0.0025)), event.clientX, event.clientY);
}, {passive: false});
/** Shows or hides the cross where Enter would pick. The mouse, a finger or the search hides it. */
const aim = on => document.body.classList.toggle('aiming', on);
addEventListener('pointerdown', () => aim(false), true);
canvas.addEventListener('keydown', event => {
  if (event.ctrlKey || event.metaKey || event.altKey) return;
  const step = (dx, dy) => () => {
    if (drive && !drive.loose) setLoose(true);
    aim(!drive); // Enter picks nothing during a drive
    move(dx, dy);
  };
  const act = {ArrowLeft: step(80, 0), ArrowRight: step(-80, 0), ArrowUp: step(0, 80), ArrowDown: step(0, -80),
    '+': () => glide(1.5), '=': () => glide(1.5), '-': () => glide(1 / 1.5),
    Enter: () => drive || pick(width / 2, height / 2)}[event.key];
  if (act) {
    event.preventDefault();
    act();
  }
});
const glideInMiddle = by => {
  const {left, right, bottom} = clear();
  glide(by, (left + right) / 2, bottom / 2);
};
$('in').addEventListener('click', () => glideInMiddle(1.8));
$('out').addEventListener('click', () => glideInMiddle(1 / 1.8));

// ---- Starting ----

const paint = () => {
  ink = night.matches ? NIGHT : DAY;
  redraw();
};
night.addEventListener('change', paint);
const ready = loadJson('names.json').then(async data => {
  places = new Places(data);
  await document.fonts.load('600 16px Overpass').catch(console.error); // a name is measured in its own font
  addLabels(placeLabels(data));
});
ready.catch(console.error);
paint();
resize();
addEventListener('resize', resize);

const shapesFile = load('water-parks.bin').then(bytes => {
  shapes = readRoads(bytes);
  redraw();
});
shapesFile.catch(console.error);

let mapLoads = true;
async function loadRoads() {
  for (const file of ['roads-main.bin', 'roads-small.bin']) { // the map shows after the first
    classes = classes.concat(readRoads(await load(file)));
    redraw();
  }
}
loadRoads().catch(error => {
  console.error(error);
  mapLoads = false;
  tell(NO_MAP);
});

try { // a route to look at, saved from real replies, so that nothing is asked of the service until someone chooses a place
  const {from, to, smart, basic, roads} = await loadJson('example.json');
  if (!ends[0] && !ends[1] && !asked && !fields.includes(document.activeElement)) {
    ends = [{label: from}, {label: to}];
    showEnds();
    show(smart, roads, true);
    compare(smart, basic);
  }
} catch (error) {
  console.error(error);
  await ready.catch(() => {});
  if (mapLoads && places && !ends[0] && !ends[1]) offerTrips();
}
