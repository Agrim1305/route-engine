import {readRoads, readStreets, boxed, toSteps, toDegrees, inBox, BOX, STEPS} from './roads.js';
import {Names, crosses} from './names.js';
import {refusal, duration, distance, work, OUTSIDE, STARTING, SILENT} from './messages.js';

const SERVICE = document.querySelector('meta[name="route-service"]').content;
const EAST = Math.cos(34.93 * Math.PI / 180); // a step east is this much shorter than a step north
const METRE = STEPS / 111200; // steps
const CLOSEST = 1.2; // pixels to a step

const LAND = '#0a0f1c';
const SEA = '#0e1c33';
const LAKE = '#1a3a61';
const PARK = '#0e2222';
const CYAN = '#22d3ee';

// From the largest roads to the smallest. `from` is the zoom, in pixels to a step, a class appears at, `width` is
// its pixels at CITY and `grow` how fast it widens with the zoom.
const CITY = 0.06;
const PENS = [
  {ink: '#86a9f2', width: 3.6, grow: 0.36, from: 0},     // motorway, trunk
  {ink: '#7297e4', width: 3.0, grow: 0.4, from: 0},     // primary
  {ink: '#4a69ab', width: 2.0, grow: 0.52, from: 0},     // secondary
  {ink: '#34497a', width: 1.4, grow: 0.62, from: 0.012}, // tertiary
  {ink: '#24345a', width: 0.8, grow: 0.7, from: 0.035},  // everything else
];

// The zooms that names appear at. Places are named first, then main roads, then streets.
const MAIN_SUBURBS_FROM = 0.0135;
const SUBURBS_FROM = 0.045;
const LANDMARKS_FROM = 0.12;
const STREETS_FROM = 0.25;
const NAME = { // sizes are for a phone and a computer
  town: {size: [14, 17], weight: 600, ink: '#f4f7ff'},
  sea: {size: [13, 15], weight: 500, ink: '#86a3d8'},
  mainSuburb: {size: [13, 15], weight: 600, ink: '#dde6fb'},
  landmark: {size: [13, 14], weight: 600, ink: '#8fdcc4'},
  suburb: {size: [13, 14], weight: 500, ink: '#b9c6e4'},
  road: {size: [13, 14], weight: 500, ink: '#d3def7'},
};
const SEA_NAME = {phone: [-34.93, 138.455], computer: [-34.93, 138.27]};
const EXAMPLE = [[-34.92852, 138.6007], [-35.06661, 138.85882]]; // Victoria Square to Mount Barker
const PATIENCE = 30000; // ms to wait for the service, which may have to start first

const $ = id => document.getElementById(id);
const canvas = $('map');
const pen = canvas.getContext('2d');
const calm = matchMedia('(prefers-reduced-motion: reduce)');
const view = {x: 0, y: 0, zoom: 0}; // the place in the middle, in steps, and the pixels to a step
let width, height, farthest;
let classes = [];
let picked = [];    // the start and then the end, in steps
let route = null;   // the line found, in steps
let drawn = 0;      // how much of it the pen has drawn, from 0 to 1
let labels = [];    // every name there is so far, the most important first
let shapes = null;  // the sea, lakes, the River Torrens and parks
let zoomed = 0;     // when the zoom last changed
let before = 0;     // when the last frame was drawn
let searched = 0;   // when new names were last looked for
const names = new Names();
let asked = 0;      // counts questions, so that a late answer to an old one is dropped
let waiting = false;

const across = x => (x - view.x) * view.zoom * EAST + width / 2;
const down = y => height / 2 - (y - view.y) * view.zoom;
const placeAt = (px, py) => [(px - width / 2) / (view.zoom * EAST) + view.x, (height / 2 - py) / view.zoom + view.y];

/** Adds a line to the current path. Points nearer than the eye can tell are passed over. */
function trace({points}, end = points.length) {
  let px, py;
  for (let i = 0; i < end; i += 2) {
    const x = across(points[i]), y = down(points[i + 1]);
    if (i === 0) {
      pen.moveTo(x, y);
    } else if (i + 2 < end && Math.abs(x - px) + Math.abs(y - py) < 0.7) {
      continue;
    } else {
      pen.lineTo(x, y);
    }
    px = x;
    py = y;
  }
}

function draw(now) {
  waiting = false;
  pen.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
  pen.fillStyle = LAND;
  pen.fillRect(0, 0, width, height);
  pen.lineCap = pen.lineJoin = 'round';
  const [west, south] = placeAt(-15, height + 15);
  const [east, north] = placeAt(width + 15, -15);
  const seen = lines => lines.filter(l => l.east > west && l.west < east && l.north > south && l.south < north);
  const stroke = (lines, ink, thick) => {
    pen.strokeStyle = ink;
    pen.lineWidth = thick;
    pen.beginPath();
    for (const line of seen(lines)) trace(line);
    pen.stroke();
  };
  if (shapes) {
    const [sea, lakes, river, parks] = shapes;
    for (const [each, ink] of [[parks, PARK], [sea, SEA], [lakes, LAKE]]) {
      pen.fillStyle = ink;
      pen.beginPath();
      for (const shape of seen(each)) trace(shape);
      pen.fill();
    }
    stroke(river, LAKE, Math.max(1.5, 20 * METRE * view.zoom));
  }
  for (let c = classes.length - 1; c >= 0; c--) {
    const {ink, width: thick, grow, from} = PENS[c];
    if (view.zoom < from) continue;
    pen.globalAlpha = from ? Math.min(1, 0.3 + (view.zoom / from - 1) * 1.4) : 1; // it comes in gently
    stroke(classes[c], ink, thick * (view.zoom / CITY) ** grow);
  }
  pen.globalAlpha = 1;
  if (route) {
    const end = Math.max(2, 2 * Math.round(drawn * route.points.length / 2));
    for (const [ink, thick] of [['#22d3ee1c', 22], ['#22d3ee30', 15], [CYAN, 6.5], ['#e2fbff', 2]]) {
      pen.strokeStyle = ink;
      pen.lineWidth = small() ? thick * 0.85 : thick;
      pen.beginPath();
      trace(route, end);
      pen.stroke();
    }
  }
  picked.forEach(([x, y], i) => ring(across(x), down(y), i));
  writeNames(now);
}

const small = () => Math.min(width, height) < 600; // a phone, whichever way up
const ringSize = () => (small() ? 6.5 : 8);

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

/** The most names of each kind at once, 12 in all on a phone and 25 on a computer. */
function quota() {
  if (view.zoom < SUBURBS_FROM) return {place: small() ? 12 : 25, road: 0};
  if (view.zoom < STREETS_FROM) return small() ? {place: 7, road: 5} : {place: 15, road: 10};
  return small() ? {place: 3, road: 9} : {place: 6, road: 19};
}

const ruler = document.createElement('canvas').getContext('2d'); // so that its font is seldom changed, which is slow
let ruled = '';
function measured(each) {
  const {size, weight} = NAME[each.style];
  const pixels = size[small() ? 0 : 1];
  if (each.pixels !== pixels) {
    each.pixels = pixels;
    each.font = `${weight} ${pixels}px Inter, system-ui, sans-serif`;
    if (ruled !== each.font) ruler.font = ruled = each.font;
    each.width = ruler.measureText(each.text).width;
    each.height = pixels * 1.15;
  }
  return each;
}

/** Where a label may go on the screen now. With a route, only the main towns and names near its ends may stay. */
function spotsOf(each) {
  const near = (x, y) => !route || picked.some(([ex, ey]) => Math.hypot(across(ex) - x, down(ey) - y) < (small() ? 110 : 190));
  const screen = ([x, y]) => [across(x), down(y)];
  if (each.spot) {
    const [x, y] = screen(each.place);
    const {width: w, height: h} = measured(each);
    const room = each.spot.room * METRE * view.zoom;
    return [{x, y, angle: each.spot.angle, width: w, height: h, fits: w < room && near(x, y), roomy: w + 16 < room}];
  }
  const {width: w, height: h, style} = measured(each);
  if (style === 'sea') {
    const [x, y] = screen(small() ? each.place.slice(0, 2) : each.place.slice(2));
    return [{x, y, angle: small() ? -Math.PI / 2 : 0, width: w, height: h, fits: !route, roomy: true}];
  }
  const [x, y] = screen(each.place);
  const aside = w / 2 + ringSize() + 17, above = h / 2 + ringSize() + 17;
  // Only a name right at an end may stand beside it: moved from anywhere else it would mislead.
  const atEnd = picked.some(([ex, ey]) => Math.hypot(across(ex) - x, down(ey) - y) < 30);
  const spots = [[0, 0], ...(atEnd ? [[aside, 0], [-aside, 0], [0, above], [0, -above]] : [])];
  // Among the streets, Adelaide's name gives way to theirs, unless there is a route.
  const until = each.text === 'Adelaide' && !route ? STREETS_FROM : Infinity;
  return spots.map(([dx, dy]) => ({x: x + dx, y: y + dy, angle: 0, width: w, height: h,
    fits: (style === 'town' || near(x, y)) && view.zoom <= until * 1.1, roomy: view.zoom <= until}));
}

function writeNames(now) {
  const boxes = [...document.querySelectorAll('.card, .buttons button, footer')].map(each => {
    const {left, top, right, bottom} = each.getBoundingClientRect();
    return [left, top, right, bottom];
  });
  for (const [x, y] of picked) {
    const r = ringSize() + 3;
    boxes.push([across(x) - r, down(y) - r, across(x) + r, down(y) + r]);
  }
  const line = [];
  for (let i = 0; route && i < route.points.length; i += 2) {
    const x = across(route.points[i]), y = down(route.points[i + 1]);
    const last = line.at(-1);
    if (!last || i + 2 === route.points.length || Math.abs(x - last[0]) + Math.abs(y - last[1]) > 1) line.push([x, y]);
  }
  const most = quota();
  // Names on the screen are checked in every frame. New ones, among tens of thousands, are looked for ten times a second.
  const settled = now - zoomed > 150;
  const search = settled && now - searched > 100;
  if (search) searched = now;
  const apart = kind => Math.sqrt(width * height / most[kind]);
  const [west, south] = placeAt(-200, height + 200);
  const [east, north] = placeAt(width + 200, -200);
  const near = search ? labels.filter(l => l.from <= view.zoom && l.east > west && l.west < east && l.north > south && l.south < north) : [];
  const more = names.update(near, {
    now, zoom: view.zoom, width, height, quota: most, spots: spotsOf, settled: search,
    gap: tier => (tier >= 4 ? 0.5 * apart(tier === 4 ? 'place' : 'road') : 0),
    hit: (some, margin) => some.some(([l, t, r, b]) => boxes.some(box =>
      l - margin < box[2] && r + margin > box[0] && t - margin < box[3] && b + margin > box[1])) || crosses(line, some, margin + 5),
  }, calm.matches ? Infinity : Math.min(34, now - before));
  before = now;
  pen.textAlign = 'center';
  pen.textBaseline = 'middle';
  pen.strokeStyle = LAND;
  pen.lineWidth = 5;
  for (const {label: each, x, y, angle, solid} of names.shown.values()) {
    pen.save();
    pen.globalAlpha = solid;
    pen.translate(x, y);
    pen.rotate(angle);
    pen.font = each.font;
    pen.fillStyle = NAME[each.style].ink;
    pen.strokeText(each.text, 0, 0);
    pen.fillText(each.text, 0, 0);
    pen.restore();
  }
  if (more || settled && !search) redraw();
}

function ring(x, y, i) {
  pen.beginPath();
  pen.arc(x, y, ringSize(), 0, 7);
  pen.fillStyle = LAND;
  pen.fill();
  pen.strokeStyle = CYAN;
  pen.lineWidth = ringSize() / 2.2;
  pen.stroke();
  if (i === 1) { // the end has a dot in it
    pen.beginPath();
    pen.arc(x, y, ringSize() * 0.38, 0, 7);
    pen.fillStyle = CYAN;
    pen.fill();
  }
}

function redraw() {
  if (!waiting) {
    waiting = true;
    requestAnimationFrame(draw);
  }
}

/** Gets a file the first time the zoom calls for it, and tries again later if that fails. */
const fetched = new Set();
async function need(file, use) {
  if (fetched.has(file)) return;
  fetched.add(file);
  try {
    use(await load(file));
  } catch (error) { // the map is still useful without it
    console.error(error);
    setTimeout(() => fetched.delete(file), 10000);
  }
}

async function load(file) {
  const reply = await fetch(file);
  if (!reply.ok) throw new Error(`${file}: ${reply.status}`);
  return new Uint8Array(await reply.arrayBuffer());
}

/** What follows any change of zoom: new names wait for it to stop. */
function rezoomed() {
  zoomed = performance.now();
  setTimeout(redraw, 170);
  if (view.zoom > SUBURBS_FROM * 0.7) need('road-names.bin', bytes => addLabels(mainRoadLabels(readStreets(bytes))));
  if (view.zoom > STREETS_FROM * 0.7) need('street-names.bin', bytes => addLabels(streetLabels(readStreets(bytes), 8, STREETS_FROM)));
}

function resize() {
  const first = !width;
  width = innerWidth;
  height = innerHeight;
  canvas.width = width * devicePixelRatio;
  canvas.height = height * devicePixelRatio;
  const [w, h] = toSteps(BOX.north, BOX.east);
  farthest = Math.min(width / (w * EAST), height / h) * 0.97;
  if (first) fit({west: 0, south: 0, east: w, north: h}, {left: 0, right: width, bottom: clear().bottom});
  move(0, 0);
}

/** The part of the screen the card leaves free: above it on a phone, otherwise to its right. */
function clear() {
  const card = document.querySelector('.card').getBoundingClientRect();
  return card.width > width / 2 ? {left: 0, right: width, bottom: card.top} : {left: card.right, right: width, bottom: height};
}

/** Moves and zooms so that a box fills the given part of the screen, less `edge` pixels all round. */
function fit({west, south, east, north}, {left, right, bottom}, edge = 0) {
  view.zoom = Math.min(CLOSEST, (right - left - 2 * edge) / ((east - west) * EAST), (bottom - 2 * edge) / (north - south));
  view.x = (west + east) / 2 - (left + right - width) / 2 / (view.zoom * EAST);
  view.y = (south + north) / 2 + (bottom - height) / 2 / view.zoom;
  rezoomed();
  redraw();
}

/** Brings the route into view if any of it is off the screen, or an end is under the card. */
function showRoute() {
  const free = clear();
  const hidden = ([x, y]) => across(x) < free.left && down(y) > document.querySelector('.card').offsetTop
    || down(y) > free.bottom;
  if (across(route.west) < 0 || across(route.east) > width || down(route.north) < 0 || down(route.south) > height
      || picked.some(hidden)) {
    fit(route, free, 40);
  }
}

function move(dx, dy) {
  const [w, h] = toSteps(BOX.north, BOX.east);
  view.x = Math.max(0, Math.min(w, view.x - dx / (view.zoom * EAST)));
  view.y = Math.max(0, Math.min(h, view.y + dy / view.zoom));
  redraw();
}

/** Zooms, keeping the place under (px, py) where it is. */
function zoom(by, px = width / 2, py = height / 2) {
  const [x, y] = placeAt(px, py);
  view.zoom = Math.max(farthest, Math.min(CLOSEST, view.zoom * by));
  const [nx, ny] = placeAt(px, py);
  view.x += x - nx;
  view.y += y - ny;
  rezoomed();
  move(0, 0);
}

function pick(px, py) {
  if (picked.length === 2) startAgain();
  const place = placeAt(px, py);
  if (!inBox(...toDegrees(...place))) {
    tell(OUTSIDE);
    return;
  }
  picked.push(place);
  $('again').hidden = false;
  $('example').hidden = true;
  tell('Now pick where to go.');
  redraw();
  if (picked.length === 2) find();
}

function startAgain() {
  asked++;
  picked = [];
  route = null;
  $('again').hidden = true;
  $('example').hidden = false;
  tell('Pick a start on the map.');
  redraw();
}

function tell(message) {
  $('found').hidden = true;
  $('say').hidden = false;
  $('say').textContent = message;
}

/** The service's answer, trying again while there is none. Null if the visitor has moved on. */
async function ask(algorithm, path, question) {
  const [from, to] = picked.map(place => toDegrees(...place).map(degrees => degrees.toFixed(6)).join());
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
    if (!reply.ok) throw new Error(refusal(body.error?.code));
    return body;
  }
}

async function find() {
  const question = ++asked;
  tell('Finding the fastest way…');
  const slow = setTimeout(() => question === asked && tell(STARTING), 1000);
  let smart;
  try {
    smart = await ask('astar', true, question);
  } catch (error) {
    tell(error.message);
    return;
  } finally {
    clearTimeout(slow);
  }
  if (!smart) return;
  route = boxed(Float64Array.from(smart.path.flatMap(([lat, lon]) => toSteps(lat, lon))));
  picked = [smart.path[0], smart.path.at(-1)].map(place => toSteps(...place));
  $('time').textContent = duration(smart.seconds);
  $('distance').textContent = distance(smart.meters);
  $('work').textContent = work(smart);
  $('say').hidden = true;
  $('found').hidden = false;
  showRoute();
  reveal();
  try {
    const basic = await ask('dijkstra', false, question);
    if (basic) $('work').textContent = work(smart, basic);
  } catch { // the route stands without the comparison
  }
}

function example() {
  startAgain();
  picked = EXAMPLE.map(place => toSteps(...place));
  $('example').hidden = true;
  $('again').hidden = false;
  $('again').focus(); // the button pressed has gone
  find();
}

/** Draws the route from start to end. */
function reveal() {
  const line = route;
  const begun = performance.now();
  const step = now => {
    if (route !== line) return;
    drawn = calm.matches ? 1 : Math.min(1, (now - begun) / 900);
    redraw();
    if (drawn < 1) requestAnimationFrame(step);
  };
  drawn = 0;
  step(begun);
}

// Mouse, pen and fingers: one drags, two pinch, and one that barely moves picks a place.
const fingers = new Map();
let strayed = 0;
canvas.addEventListener('pointerdown', event => {
  if (fingers.size === 0) strayed = 0;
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
  if (fingers.size === 1) {
    if (strayed > 6) move(dx, dy);
  } else {
    strayed = Infinity;
    const [other] = [...fingers].filter(([id]) => id !== event.pointerId).map(([, at]) => at);
    move(dx / 2, dy / 2);
    zoom(Math.hypot(now[0] - other[0], now[1] - other[1]) / Math.max(1, Math.hypot(was[0] - other[0], was[1] - other[1])),
      (now[0] + other[0]) / 2, (now[1] + other[1]) / 2);
  }
});
for (const over of ['pointerup', 'pointercancel']) {
  canvas.addEventListener(over, event => {
    if (fingers.delete(event.pointerId) && over === 'pointerup' && fingers.size === 0 && strayed <= 6) {
      pick(event.clientX, event.clientY);
    }
  });
}
canvas.addEventListener('wheel', event => {
  event.preventDefault();
  zoom(Math.exp(-event.deltaY * (event.deltaMode ? 0.05 : 0.0025)), event.clientX, event.clientY);
}, {passive: false});
canvas.addEventListener('keydown', event => {
  if (event.ctrlKey || event.metaKey || event.altKey) return;
  const act = {ArrowLeft: () => move(80, 0), ArrowRight: () => move(-80, 0), ArrowUp: () => move(0, 80),
    ArrowDown: () => move(0, -80), '+': () => zoom(1.5), '=': () => zoom(1.5), '-': () => zoom(1 / 1.5),
    Enter: () => pick(width / 2, height / 2)}[event.key];
  if (act) {
    event.preventDefault();
    act();
  }
});
$('in').addEventListener('click', () => zoom(1.6));
$('out').addEventListener('click', () => zoom(1 / 1.6));
$('example').addEventListener('click', example);
$('again').addEventListener('click', () => {
  startAgain();
  canvas.focus();
});
addEventListener('resize', resize);
resize();

document.fonts.load('600 16px Inter').catch(console.error).then(() => load('names.json')) // a name is measured in its own font
  .then(bytes => addLabels(placeLabels(JSON.parse(new TextDecoder().decode(bytes))))).catch(console.error);

load('water-parks.bin').then(bytes => {
  shapes = readRoads(bytes);
  redraw();
}).catch(console.error);

try {
  for (const file of ['roads-main.bin', 'roads-small.bin']) { // the map shows after the first
    classes = classes.concat(readRoads(await load(file)));
    redraw();
  }
} catch (error) {
  console.error(error);
  tell('The map could not be loaded. Check your connection and reload the page.');
}
