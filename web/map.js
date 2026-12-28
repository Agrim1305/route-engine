import {readRoads, sketched, toSteps, toDegrees, inBox, layOut, lineFinder, BOX} from './roads.js';
import {refusal, duration, distance, work, OUTSIDE, STARTING, SILENT} from './messages.js';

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

const HAND = '"Hand", cursive';
const STREETS_FROM = 0.15; // the zoom that streets and landmarks are named at
const SUBURBS_FROM = 0.04;
const COAST = [-34.98, 138.5]; // the sea's name is written west of here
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
let route = null;   // the line found
let drawn = 0;      // how much of it the pen has drawn, from 0 to 1
let names = null;   // names.json, once it and the handwriting have loaded
let written = {};   // where the names go, and what that was worked out for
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
  if (route) {
    const end = Math.max(2, 2 * Math.round(drawn * route.points.length / 2));
    for (const [ink, thick, wobble] of small() ? [['#fff', 6.5, 1], [RED, 3.2, 1], [RED, 1.6, 2.4]]
      : [['#fff', 10, 1], [RED, 5, 1.4], [RED, 2.5, 3.5]]) {
      pen.strokeStyle = ink;
      pen.lineWidth = thick;
      pen.beginPath();
      trace(route, wobble, end);
      pen.stroke();
    }
  }
  writeNames();
  picked.forEach(([x, y], i) => ring(across(x), down(y), i));
}

const small = () => width < 600;
const ringSize = () => (small() ? 5.5 : 8);

/**
 * The names for this zoom, in pixels from the map's south-west corner, clear of each other, the route
 * and its ends. They do not depend on where the view is, so they stay put as the map is dragged.
 */
function layNames() {
  const key = [view.zoom, small(), route && asked, picked].join();
  if (written.key === key) return written.labels;
  const pixels = (lat, lon) => {
    const [x, y] = toSteps(lat, lon);
    return [x * view.zoom * EAST, -y * view.zoom];
  };
  const label = (text, size, ink, spots, angle = 0) => {
    pen.font = `${size}px ${HAND}`;
    return {text, size, ink, spots, angle, width: pen.measureText(text).width + 8, height: size + 4};
  };
  const place = ([text, lat, lon], size, ink, near = 6) => { // over the place, or failing that beside it
    const [x, y] = pixels(lat, lon);
    const made = label(text, size, ink, []);
    const aside = made.width / 2 + 10;
    made.spots = [[x, y - 14], [x, y + 16], [x + aside, y], [x - aside, y], [x, y - 32], [x, y + 34]].slice(0, near);
    return made;
  };
  const street = ([text, ...ends]) => { // along it, at whichever part is free: the middle last, as squares are there
    let [[ax, ay], [bx, by]] = [pixels(ends[0], ends[1]), pixels(ends[2], ends[3])];
    if (bx < ax) [ax, ay, bx, by] = [bx, by, ax, ay];
    const made = label(text, small() ? 13 : 15, '#111', [], Math.atan2(by - ay, bx - ax));
    const half = made.width / 2 / Math.hypot(bx - ax, by - ay); // it must not run on past the street's end
    made.spots = [0.3, 0.7, 0.25, 0.75, 0.2, 0.8, 0.5].filter(part => part >= half && 1 - part >= half)
      .map(part => [ax + (bx - ax) * part, ay + (by - ay) * part]);
    return made;
  };
  const streets = view.zoom >= STREETS_FROM;
  const labels = names.towns.filter(([name, , , from]) => view.zoom >= from && !(streets && name === 'Adelaide')).map(town => place(town, small() ? 15 : 18, '#111'));
  if (streets) { // a landmark's name goes on the landmark or nowhere: a block away it would mislead
    const [square, ...others] = names.landmarks.map(landmark => place(landmark, small() ? 13 : 16, '#111', 2));
    labels.unshift(square, ...names.streets.map(street), ...others);
  }
  if (view.zoom >= SUBURBS_FROM) labels.push(...names.suburbs.map(suburb => place(suburb, small() ? 13 : 15, '#333')));

  const line = [];
  for (let i = 0; route && i < route.points.length; i += 2) {
    line.push([route.points[i] * view.zoom * EAST, -route.points[i + 1] * view.zoom]);
  }
  const onRoute = lineFinder(line);
  const ends = picked.map(([x, y]) => [x * view.zoom * EAST, -y * view.zoom]);
  const edge = ringSize() + 3;
  written = {key, labels: layOut(labels, ([left, top, right, bottom]) => onRoute([left - 3, top - 3, right + 3, bottom + 3])
    || ends.some(([x, y]) => x + edge > left && x - edge < right && y + edge > top && y - edge < bottom))};
  return written.labels;
}

function write({text, size, ink, angle}, x, y) {
  pen.save();
  pen.translate(x, y);
  pen.rotate(angle);
  pen.font = `${size}px ${HAND}`;
  pen.textAlign = 'center';
  pen.textBaseline = 'middle';
  pen.strokeStyle = '#fff';
  pen.lineWidth = 5;
  pen.strokeText(text, 0, 0);
  pen.strokeStyle = pen.fillStyle = ink;
  pen.lineWidth = 0.5; // a slightly heavier pen
  pen.strokeText(text, 0, 0);
  pen.fillText(text, 0, 0);
  pen.restore();
}

function writeNames() {
  if (!names) return;
  const [left, bottom] = [across(0), down(0)];
  for (const label of layNames()) {
    const [x, y] = [label.x + left, label.y + bottom];
    if (x > -200 && x < width + 200 && y > -200 && y < height + 200) write(label, x, y);
  }
  const [x, y] = toSteps(...COAST);
  const sea = {text: 'Gulf St Vincent', size: small() ? 17 : 30, ink: '#767676', angle: small() ? -Math.PI / 2 : 0};
  write(sea, across(x) - (small() ? 22 : 190), down(y)); // up the coast on a phone, which shows little sea
}

function ring(x, y, i) {
  pen.beginPath();
  pen.arc(x, y, ringSize(), 0, 7);
  pen.fillStyle = '#fff';
  pen.fill();
  pen.strokeStyle = RED;
  pen.lineWidth = ringSize() / 2;
  pen.stroke();
  if (i === 1) { // the end has a dot in it
    pen.beginPath();
    pen.arc(x, y, ringSize() * 0.4, 0, 7);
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
  route = sketched(Float64Array.from(smart.path.flatMap(([lat, lon]) => toSteps(lat, lon))));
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
$('example').addEventListener('click', example);
$('again').addEventListener('click', () => {
  startAgain();
  canvas.focus();
});
addEventListener('resize', resize);
resize();

Promise.all([fetch('names.json').then(reply => reply.json()), document.fonts.load('16px Hand').catch(console.error)])
  .then(([loaded]) => {
    names = loaded;
    redraw();
  }).catch(console.error); // the map is still useful without its names

try {
  for (const file of ['roads-main.bin', 'roads-small.bin']) { // the map shows after the first
    const reply = await fetch(file);
    if (!reply.ok) throw new Error(`${file}: ${reply.status}`);
    classes = classes.concat(readRoads(new Uint8Array(await reply.arrayBuffer())));
    redraw();
  }
} catch (error) {
  console.error(error);
  tell('The map could not be loaded. Check your connection and reload the page.');
}
