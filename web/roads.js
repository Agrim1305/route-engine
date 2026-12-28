// The map page's own arithmetic: reading the road files and turning places into pixels.

/** The box the roads were downloaded for: prepare_data.BBOX. */
export const BOX = {south: -35.35, west: 138.43, north: -34.5, east: 139.1};
export const STEPS = 1e5; // steps in a degree, about a metre each
const FORMAT = 1;
const CELL = 6; // pixels

/** A place as steps east and north of the box's south-west corner, and back. */
export const toSteps = (lat, lon) => [(lon - BOX.west) * STEPS, (lat - BOX.south) * STEPS];
export const toDegrees = (x, y) => [y / STEPS + BOX.south, x / STEPS + BOX.west];
export const inBox = (lat, lon) => lat >= BOX.south && lat <= BOX.north && lon >= BOX.west && lon <= BOX.east;

/** Reads a road file (scripts/prepare_map.py says how it is laid out) into its classes of lines. */
export function readRoads(bytes) {
  let at = 0;
  const number = () => {
    let value = 0;
    let scale = 1;
    let byte;
    do {
      if (at >= bytes.length) throw new Error('the road file is cut short');
      byte = bytes[at++];
      value += (byte & 127) * scale;
      scale *= 128;
    } while (byte > 127);
    return value % 2 ? -(value + 1) / 2 : value / 2;
  };
  if (number() !== FORMAT) throw new Error('not a road file this page can read');
  const classes = [];
  let x = 0;
  let y = 0;
  for (let c = number(); c > 0; c--) {
    const lines = [];
    for (let l = number(); l > 0; l--) {
      const points = new Int32Array(2 * number());
      for (let i = 0; i < points.length; i += 2) {
        points[i] = x += number();
        points[i + 1] = y += number();
      }
      lines.push(sketched(points));
    }
    classes.push(lines);
  }
  if (at !== bytes.length) throw new Error('the road file is too long');
  return classes;
}

/**
 * A line with the box it lies in and how far the pen strays at each point, from -0.5 to 0.5 each way.
 * That depends only on the place, so a road keeps its shape as the map moves.
 */
export function sketched(points) {
  const stray = new Float32Array(points.length);
  let west = Infinity, south = Infinity, east = -Infinity, north = -Infinity;
  for (let i = 0; i < points.length; i += 2) {
    const x = points[i], y = points[i + 1];
    west = Math.min(west, x);
    east = Math.max(east, x);
    south = Math.min(south, y);
    north = Math.max(north, y);
    stray[i] = random(x, y);
    stray[i + 1] = random(y, x);
  }
  return {points, stray, west, south, east, north};
}

function random(a, b) {
  const t = Math.sin(a * 12.9898 + b * 78.233) * 43758.5453;
  return t - Math.floor(t) - 0.5;
}

/**
 * Decides which names to draw, and where. Each label has a width and height, an angle and the spots its
 * middle may go, best first. Earlier labels win; one with no free spot is left out. `taken(box)` says
 * whether something else, such as the route, is in a box of [left, top, right, bottom].
 */
export function layOut(labels, taken = () => false) {
  const boxes = [];
  const placed = [];
  for (const label of labels) {
    const cos = Math.abs(Math.cos(label.angle || 0));
    const sin = Math.abs(Math.sin(label.angle || 0));
    const w = (label.width * cos + label.height * sin) / 2;
    const h = (label.width * sin + label.height * cos) / 2;
    for (const [x, y] of label.spots) {
      const box = [x - w, y - h, x + w, y + h];
      if (boxes.some(b => b[0] < box[2] && b[2] > box[0] && b[1] < box[3] && b[3] > box[1]) || taken(box)) continue;
      boxes.push(box);
      placed.push({...label, x, y});
      break;
    }
  }
  return placed;
}

/** A test for whether a line, given as [x, y] points, comes into a box. It may be up to CELL too careful. */
export function lineFinder(points) {
  const cells = new Set();
  const cell = (x, y) => `${Math.floor(x / CELL)},${Math.floor(y / CELL)}`;
  points.forEach(([x, y], i) => {
    const [px, py] = points[i - 1] ?? [x, y];
    const steps = Math.ceil(Math.hypot(x - px, y - py) / (CELL / 2)) || 1;
    for (let s = 1; s <= steps; s++) cells.add(cell(px + (x - px) * s / steps, py + (y - py) * s / steps));
  });
  return ([left, top, right, bottom]) => {
    for (let x = Math.floor(left / CELL); x <= Math.floor(right / CELL); x++) {
      for (let y = Math.floor(top / CELL); y <= Math.floor(bottom / CELL); y++) {
        if (cells.has(`${x},${y}`)) return true;
      }
    }
    return false;
  };
}
