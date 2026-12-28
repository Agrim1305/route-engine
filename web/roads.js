// The map page's own arithmetic: reading the road files and turning places into pixels.

/** The box the roads were downloaded for: prepare_data.BBOX. */
export const BOX = {south: -35.35, west: 138.43, north: -34.5, east: 139.1};
export const STEPS = 1e5; // steps in a degree, about a metre each
const FORMAT = 1;
const NAMES_FORMAT = 2;

/** A place as steps east and north of the box's south-west corner, and back. */
export const toSteps = (lat, lon) => [(lon - BOX.west) * STEPS, (lat - BOX.south) * STEPS];
export const toDegrees = (x, y) => [y / STEPS + BOX.south, x / STEPS + BOX.west];
export const inBox = (lat, lon) => lat >= BOX.south && lat <= BOX.north && lon >= BOX.west && lon <= BOX.east;

/** Reads the numbers scripts/prepare_map.py writes, one after another. */
function reader(bytes) {
  let at = 0;
  const number = () => {
    let value = 0;
    let scale = 1;
    let byte;
    do {
      if (at >= bytes.length) throw new Error('the map file is cut short');
      byte = bytes[at++];
      value += (byte & 127) * scale;
      scale *= 128;
    } while (byte > 127);
    return value % 2 ? -(value + 1) / 2 : value / 2;
  };
  const letters = length => {
    if (at + length > bytes.length) throw new Error('the map file is cut short');
    return new TextDecoder().decode(bytes.subarray(at, at += length));
  };
  const end = () => {
    if (at !== bytes.length) throw new Error('the map file is too long');
  };
  return {number, letters, end};
}

/** Reads a file of roads, or of water and parks, into its classes of lines. */
export function readRoads(bytes) {
  const {number, end} = reader(bytes);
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
      lines.push(boxed(points));
    }
    classes.push(lines);
  }
  end();
  return classes;
}

/** Reads a file of street names: each with the class of its road and the spots it can be written at, roomiest first. */
export function readStreets(bytes) {
  const {number, letters, end} = reader(bytes);
  if (number() !== NAMES_FORMAT) throw new Error('not a file of names this page can read');
  const streets = [];
  let x = 0;
  let y = 0;
  for (let n = number(); n > 0; n--) {
    const rank = number();
    const text = letters(number());
    const spots = [];
    for (let s = number(); s > 0; s--) {
      spots.push({x: x += number(), y: y += number(), angle: -number() * 2 * Math.PI / 180, room: number() * 8});
    }
    streets.push({text, rank, spots});
  }
  end();
  return streets;
}

/** A line with the box it lies in. */
export function boxed(points) {
  let west = Infinity, south = Infinity, east = -Infinity, north = -Infinity;
  for (let i = 0; i < points.length; i += 2) {
    west = Math.min(west, points[i]);
    east = Math.max(east, points[i]);
    south = Math.min(south, points[i + 1]);
    north = Math.max(north, points[i + 1]);
  }
  return {points, west, south, east, north};
}
