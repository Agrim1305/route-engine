// Following the drive: where the car is, and how the map stays with it.
const EAST = Math.cos(34.93 * Math.PI / 180);
export const SPEEDS = [4, 2, 1, 0.5, 0.25, 0.1];
export const METRES_A_SECOND = 300; // at 1x. Not a driving speed: the service gives one time for the whole route
const AHEAD = 70;    // metres: the car points at the road this far ahead, so that it does not twitch
const JOINING = 1700; // ms for the map to reach the car
const [TURN_FROM, TURN_UNTIL] = [0.28, 0.2]; // the zooms at which the map starts to turn, and stops

const ease = t => (t < 0.5 ? 8 * t ** 4 : 1 - (-2 * t + 2) ** 4 / 2);
const towards = (from, to) => Math.atan2(Math.sin(to - from), Math.cos(to - from)); // the short way round

/** How far along a line of [x, y, x, y...] in steps each point is, scaled so that it ends at `meters`. */
export function reaches(points, meters) {
  const reach = [0];
  for (let i = 2; i < points.length; i += 2) {
    reach.push(reach.at(-1) + Math.hypot((points[i] - points[i - 2]) * EAST, points[i + 1] - points[i - 1]));
  }
  const scale = meters / (reach.at(-1) || 1);
  return reach.map(each => each * scale);
}

export class Drive {
  speed = 1;
  on = true;
  loose = false; // whether the map is free to move while the car drives on

  constructor(points, meters) {
    this.points = points;
    this.reach = reaches(points, meters);
    this.total = meters;
    this.restart();
  }

  restart() {
    this.at = 0; // metres
    this.i = 1;
    this.#place();
    this.heading = this.wanted;
  }

  get left() { return this.total - this.at; }
  get arrived() { return this.at >= this.total; }

  advance(ms) {
    if (this.on) this.at = Math.min(this.total, this.at + METRES_A_SECOND * this.speed * ms / 1000);
    this.#place();
    this.heading += towards(this.heading, this.wanted) * (1 - Math.exp(-ms / 170));
  }

  #place() {
    const {points, reach} = this;
    while (this.i < reach.length - 1 && reach[this.i] < this.at) this.i++;
    const i = this.i;
    const part = (this.at - reach[i - 1]) / (reach[i] - reach[i - 1] || 1);
    this.x = points[2 * i - 2] + (points[2 * i] - points[2 * i - 2]) * part;
    this.y = points[2 * i - 1] + (points[2 * i + 1] - points[2 * i - 1]) * part;
    let j = i;
    while (j < reach.length - 1 && reach[j] < this.at + AHEAD) j++;
    // The angle on a map with north up, clockwise from east. At the very end it stays as it was.
    if (reach[j] - this.at > 4) this.wanted = Math.atan2(this.y - points[2 * j + 1], (points[2 * j] - this.x) * EAST);
    this.wanted ??= 0;
  }

  /** The map starts moving to the car from where it is, to end at `zoom`. */
  join(view, zoom) {
    this.loose = false;
    this.from = {...view};
    this.joined = 0; // from 0 to 1
    this.zoom = zoom;
  }

  /** Zooms about the car, which drives on. */
  zoomBy(by, view, least, most) {
    if (this.joined < 1) {
      this.joined = 1;
      this.offset = [view.x - this.x, view.y - this.y];
      this.zoom = view.zoom;
    }
    this.zoom = Math.max(least, Math.min(most, this.zoom * by));
  }
}

/** Moves the view on by `ms` to stay with the car, with the road ahead pointing up when close. The car is no more than `lowest` of the way down the screen. */
export function follow(view, drive, ms, calm, lowest = 1) {
  let pull = 1;
  if (drive.joined < 1) {
    drive.joined = calm ? 1 : Math.min(1, drive.joined + ms / JOINING);
    pull = ease(drive.joined);
    Object.assign(view, between(drive.from, {x: drive.x, y: drive.y, zoom: drive.zoom}, pull));
    drive.offset = [0, 0];
  } else {
    const part = calm ? 1 : 1 - Math.exp(-ms / 110);
    view.zoom *= (drive.zoom / view.zoom) ** part;
    drive.offset = drive.offset.map(each => each * (1 - part));
    view.x = drive.x + drive.offset[0];
    view.y = drive.y + drive.offset[1];
  }
  drive.turning = !calm && drive.zoom > (drive.turning ? TURN_UNTIL : TURN_FROM);
  const part = calm ? 1 : (1 - Math.exp(-ms / 420)) * pull;
  view.turn += towards(view.turn, drive.turning ? -Math.PI / 2 - drive.heading : 0) * part;
  view.low += (Math.min(drive.turning ? 0.64 : 0.5, lowest) - view.low) * part;
}

/** The place and zoom `part` of the way between two views. Far moves pass over the ground at an even pace on the screen. */
export function between(a, b, part) {
  const zoom = a.zoom * (b.zoom / a.zoom) ** part;
  const moved = Math.abs(b.zoom / a.zoom - 1) < 0.01 ? part : (1 / a.zoom - 1 / zoom) / (1 / a.zoom - 1 / b.zoom);
  return {zoom, x: a.x + (b.x - a.x) * moved, y: a.y + (b.y - a.y) * moved};
}
