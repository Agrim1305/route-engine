import {readRoads, sketched, toSteps, toDegrees, inBox, BOX} from './roads.js';

const SERVICE = document.querySelector('meta[name="route-service"]').content;
const EAST = Math.cos(34.93 * Math.PI / 180); // a step east is this much shorter than a step north
const CLOSEST = 1.2; // pixels to a step
const RED = '#e4002b';

// From the largest roads to the smallest. `from` is the zoom, in pixels to a step, a class appears at.
const PENS = [
  {ink: '#111', width: 2.4, from: 0},     // motorway, trunk
  {ink: '#111', width: 1.8, from: 0},     // primary
  {ink: '#222', width: 1.3, from: 0},     // secondary
  {ink: '#555', width: 0.9, from: 0.015}, // tertiary
  {ink: '#777', width: 0.6, from: 0.04},  // everything else
];

// Positions are OpenStreetMap's. The third number is the zoom a name appears at.
const PLACES = [
  ['Adelaide', -34.9282, 138.5999, 0], ['Gawler', -34.5973, 138.7449, 0], ['Mount Barker', -35.0641, 138.8586, 0],
  ['Willunga', -35.2712, 138.5554, 0], ['Glenelg', -34.9804, 138.5143, 0], ['Salisbury', -34.7641, 138.6419, 0],
  ['Port Adelaide', -34.8343, 138.5124, 0.012], ['Stirling', -35.0047, 138.7164, 0.0085],
  ['Morphett Vale', -35.1208, 138.524, 0.0085], ['Birdwood', -34.8188, 138.9639, 0.0085],
  ['Strathalbyn', -35.2576, 138.8957, 0.0085], ['Aldinga Beach', -35.2793, 138.4604, 0.012],
  ['Elizabeth', -34.7203, 138.6693, 0.012], ['Tea Tree Gully', -34.8218, 138.7293, 0.012],
  ['Hahndorf', -35.0288, 138.8097, 0.012], ['Marion', -35.0064, 138.5535, 0.012],
];

const $ = id => document.getElementById(id);
const canvas = $('map');
const pen = canvas.getContext('2d');
const calm = matchMedia('(prefers-reduced-motion: reduce)');
const view = {x: 0, y: 0, zoom: 0}; // the place in the middle, in steps, and the pixels to a step
let width, height, farthest;
let classes = [];
let picked = [];    // the start and then the end, in steps
let route = null;   // the line found
let drawn = 0;      // how much of it the pen has drawn, from 0 to 1
let asked = 0;      // counts questions, so that a late answer to an old one is dropped
let waiting = false;

const across = x => (x - view.x) * view.zoom * EAST + width / 2;
const down = y => height / 2 - (y - view.y) * view.zoom;
const placeAt = (px, py) => [(px - width / 2) / (view.zoom * EAST) + view.x, (height / 2 - py) / view.zoom + view.y];

/** Adds a line to the current path, straying from it by up to half of `stray` pixels. */
function trace({points, stray}, wobble, end = points.length) {
  let px, py, from = 0;
  for (let i = 0; i < end; i += 2) {
    const x = across(points[i]), y = down(points[i + 1]);
    if (i === 0) {
      pen.moveTo(x + stray[0] * wobble, y + stray[1] * wobble);
    } else if (i + 2 < end && Math.abs(x - px) + Math.abs(y - py) < 3) {
      continue; // too short to see
    } else {
      pen.quadraticCurveTo((px + x) / 2 + stray[from + 1] * wobble, (py + y) / 2 + stray[i] * wobble,
        x + stray[i] * wobble, y + stray[i + 1] * wobble);
    }
    px = x;
    py = y;
    from = i;
  }
}

function draw() {
  waiting = false;
  pen.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
  pen.fillStyle = '#fff';
  pen.fillRect(0, 0, width, height);
  pen.lineCap = pen.lineJoin = 'round';
  const [west, south] = placeAt(-5, height + 5);
  const [east, north] = placeAt(width + 5, -5);
  const grow = Math.min(2.6, Math.max(0.55, (view.zoom / 0.02) ** 0.45));
  for (let c = classes.length - 1; c >= 0; c--) {
    const {ink, width: thick, from} = PENS[c];
    if (view.zoom < from) continue;
    const seen = classes[c].filter(l => l.east > west && l.west < east && l.north > south && l.south < north);
    pen.strokeStyle = ink;
    pen.lineWidth = thick * grow;
    for (const wobble of c < 3 ? [1.4, 3] : [1.6]) { // big roads are gone over twice
      pen.beginPath();
      for (const line of seen) trace(line, wobble * Math.min(1, grow));
      pen.stroke();
      pen.lineWidth = thick * grow * 0.6;
    }
  }
  names('strokeText'); // the white edge goes under the route, which must never have a gap in it
  if (route) {
    const end = Math.max(2, 2 * Math.round(drawn * route.points.length / 2));
    for (const [ink, thick, wobble] of [['#fff', 10, 1], [RED, 5, 1.4], [RED, 2.5, 3.5]]) {
      pen.strokeStyle = ink;
      pen.lineWidth = thick;
      pen.beginPath();
      trace(route, wobble, end);
      pen.stroke();
    }
  }
  names('fillText');
  picked.forEach(([x, y], i) => ring(across(x), down(y), i));
}

function names(write) {
  pen.font = `700 ${width < 600 ? 14 : 17}px "Bradley Hand", "Segoe Print", "Comic Neue", cursive`;
  pen.textAlign = 'center';
  pen.lineWidth = 5;
  pen.strokeStyle = '#fff';
  pen.fillStyle = '#111';
  for (const [name, lat, lon, from] of PLACES) {
    if (view.zoom < from || view.zoom > 0.12) continue;
    const [x, y] = toSteps(lat, lon);
    pen[write](name, across(x), down(y) - 8);
  }
}

function ring(x, y, i) {
  pen.beginPath();
  pen.arc(x, y, 8, 0, 7);
  pen.fillStyle = '#fff';
  pen.fill();
  pen.strokeStyle = RED;
  pen.lineWidth = 4;
  pen.stroke();
  if (i === 1) { // the end has a dot in it
    pen.beginPath();
    pen.arc(x, y, 3, 0, 7);
    pen.fillStyle = RED;
    pen.fill();
  }
}

function redraw() {
  if (!waiting) {
    waiting = true;
    requestAnimationFrame(draw);
  }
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
  move(0, 0);
}

function pick(px, py) {
  if (picked.length === 2) startAgain();
  const place = placeAt(px, py);
  if (!inBox(...toDegrees(...place))) {
    $('say').textContent = 'That is outside the map. Pick a point in Greater Adelaide.';
    return;
  }
  picked.push(place);
  $('again').hidden = false;
  $('say').textContent = 'Now pick where to go.';
  redraw();
  if (picked.length === 2) find();
}

function startAgain() {
  asked++;
  picked = [];
  route = null;
  $('found').hidden = $('again').hidden = true;
  $('say').hidden = false;
  $('say').textContent = 'Pick a start on the map.';
  redraw();
}

async function ask(algorithm, path) {
  const [from, to] = picked.map(place => toDegrees(...place).map(degrees => degrees.toFixed(6)).join());
  const reply = await fetch(`${SERVICE}/route`, {method: 'POST', headers: {'Content-Type': 'text/plain'},
    body: `from=${from}&to=${to}&algorithm=${algorithm}&path=${path}`});
  const body = await reply.json();
  if (!reply.ok) throw new Error(body.error.message);
  return body;
}

async function find() {
  const question = ++asked;
  $('say').textContent = 'Finding the fastest way…';
  try {
    const found = await ask('astar', true);
    if (question !== asked) return;
    route = sketched(Float64Array.from(found.path.flatMap(([lat, lon]) => toSteps(lat, lon))));
    picked = [found.path[0], found.path.at(-1)].map(place => toSteps(...place));
    $('time').textContent = duration(found.seconds);
    $('distance').textContent = `${(found.meters / 1000).toFixed(1)} km`;
    $('work').textContent = `A* looked at ${found.nodesExamined.toLocaleString('en-AU')} junctions.`;
    $('say').hidden = true;
    $('found').hidden = false;
    showRoute();
    reveal();
    const dijkstra = await ask('dijkstra', false);
    if (question !== asked) return;
    $('work').textContent = `A* looked at ${found.nodesExamined.toLocaleString('en-AU')} junctions, `
      + `Dijkstra ${dijkstra.nodesExamined.toLocaleString('en-AU')}.`;
  } catch (error) {
    if (question !== asked) return;
    $('say').hidden = false;
    $('say').textContent = error.message;
  }
}

function duration(seconds) {
  const minutes = Math.max(1, Math.round(seconds / 60));
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${minutes % 60} min`;
}

/** Draws the route from start to end, as a pen would. */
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
$('again').addEventListener('click', () => {
  startAgain();
  canvas.focus();
});
addEventListener('resize', resize);
resize();

try {
  for (const file of ['roads-main.bin', 'roads-small.bin']) { // the map shows after the first
    const reply = await fetch(file);
    if (!reply.ok) throw new Error(`${file}: ${reply.status}`);
    classes = classes.concat(readRoads(new Uint8Array(await reply.arrayBuffer())));
    redraw();
  }
} catch (error) {
  console.error(error);
  $('say').textContent = 'The map could not be loaded. Check your connection and reload the page.';
}
