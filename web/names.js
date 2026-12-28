// Which names to show, and where. Names stay calm because one that is showing keeps its place on the map until
// it no longer fits, and a new one needs more room to come in than it needs to stay.

const ENTER = 12; // pixels a new name must have clear around it
const STAY = 5;   // and one already there
const EDGE = 8;   // pixels from the side of the screen a new name must be
const FADE = 180; // ms
const REST = 1000; // ms before a name that went may come back, here or further along its street

/** The boxes [left, top, right, bottom] a name covers: one if it is level, a row of small ones if it slopes. */
export function boxes({x, y, angle = 0, width, height}) {
  const [cos, sin] = [Math.cos(angle), Math.sin(angle)];
  const parts = Math.abs(sin) < 0.01 ? 1 : Math.ceil(width / height);
  const w = (width / parts * Math.abs(cos) + height * Math.abs(sin)) / 2;
  const h = (width / parts * Math.abs(sin) + height * Math.abs(cos)) / 2;
  return Array.from({length: parts}, (_, i) => {
    const along = ((i + 0.5) / parts - 0.5) * width;
    const [cx, cy] = [x + along * cos, y + along * sin];
    return [cx - w, cy - h, cx + w, cy + h];
  });
}

export const touch = (some, others, margin = 0) => some.some(a => others.some(b =>
  a[0] - margin < b[2] && a[2] + margin > b[0] && a[1] - margin < b[3] && a[3] + margin > b[1]));

/** Whether a line, given as [x, y] points, comes into any of the boxes. */
export function crosses(line, some, margin) {
  const left = Math.min(...some.map(b => b[0])) - margin, right = Math.max(...some.map(b => b[2])) + margin;
  const top = Math.min(...some.map(b => b[1])) - margin, bottom = Math.max(...some.map(b => b[3])) + margin;
  for (let i = 1; i < line.length; i++) {
    const [ax, ay] = line[i - 1], [bx, by] = line[i];
    if (Math.max(ax, bx) < left || Math.min(ax, bx) > right || Math.max(ay, by) < top || Math.min(ay, by) > bottom) continue;
    if (some.some(b => enters(ax, ay, bx - ax, by - ay, b, margin))) return true;
  }
  return false;
}

function enters(ax, ay, dx, dy, [left, top, right, bottom], margin) {
  let first = 0, last = 1; // how far along the line the inside of the box begins and ends
  for (const [start, change, low, high] of [[ax, dx, left - margin, right + margin], [ay, dy, top - margin, bottom + margin]]) {
    if (change) {
      const a = (low - start) / change, b = (high - start) / change;
      first = Math.max(first, Math.min(a, b));
      last = Math.min(last, Math.max(a, b));
    } else if (start < low || start > high) {
      return false;
    }
  }
  return first <= last;
}

/**
 * The names on the screen. A label has a `kind`, a `tier` (0 matters most) and the zoom it shows `from` and
 * `until`. Labels are given most important first.
 */
export class Names {
  shown = new Map(); // each label on the screen, with where it is, how solid and whether it is going
  left = new Map();  // when each name last went

  /**
   * Moves on by `ms`. The view says how the screen is now:
   *   now, in ms; zoom, width and height; quota, the most names of each kind; gap, how far apart new names of a tier must be;
   *   spots(label), the places it may go as {x, y, angle, width, height} on the screen, or null for one that is not possible;
   *   hit(boxes, margin), whether the card, a button or the route is there; settled, whether new names may come in.
   * Returns whether there is more to do.
   */
  update(labels, view, ms) {
    const stay = [];
    const all = [...this.shown.values()].sort((a, b) => a.going - b.going || a.label.tier - b.label.tier || a.order - b.order);
    const solid = [];
    const count = {};
    for (const name of all) {
      const {label} = name;
      const spot = view.spots(label)[name.at];
      if (spot) Object.assign(name, spot, {boxes: boxes(spot)});
      if (!spot || view.hit(name.boxes, 0) || solid.some(other => touch(name.boxes, other.boxes))) {
        this.remove(label, view.now); // at once, so that it is never under anything
        continue;
      }
      solid.push(name);
      if (view.zoom < label.from * 0.9 || view.zoom > label.until * 1.1 || (count[label.kind] ?? 0) >= view.quota[label.kind]
          || !spot.fits || !inside(name.boxes, view, 0) || view.hit(name.boxes, STAY)
          || stay.some(other => touch(name.boxes, other.boxes, STAY))) {
        name.going = true;
      }
      if (!name.going) {
        stay.push(name);
        count[label.kind] = (count[label.kind] ?? 0) + 1;
      }
    }
    for (const [text, when] of this.left) if (view.now - when >= REST) this.left.delete(text);
    let waiting = this.left.size > 0;
    for (const label of view.settled ? labels : []) {
      const {kind, tier} = label;
      const most = view.quota[kind] ?? 0;
      if (view.zoom < label.from || view.zoom > label.until || !most || this.shown.has(label) || this.left.has(label.text)) continue;
      const full = (count[kind] ?? 0) >= most;
      const last = full && stay.findLast(other => other.label.kind === kind && other.label.tier > tier);
      if (full && !last || kind === 'road' && solid.some(other => other.label.text === label.text)) continue;
      const spots = view.spots(label);
      for (const [at, spot] of spots.entries()) {
        if (!spot?.fits || !spot.roomy || spot.x < 0 || spot.y < 0 || spot.x > view.width || spot.y > view.height) continue;
        const mine = boxes(spot);
        if (!inside(mine, view, EDGE)) continue;
        const beaten = stay.filter(other => touch(mine, other.boxes, ENTER)
          || other.label.kind === kind && Math.hypot(other.x - spot.x, other.y - spot.y) < view.gap(tier));
        if (beaten.some(other => other.label.tier <= tier) || view.hit(mine, ENTER)) continue;
        if (last && !beaten.some(other => other.label.kind === kind)) beaten.push(last);
        for (const other of beaten) {
          other.going = true;
          stay.splice(stay.indexOf(other), 1);
          count[other.label.kind]--;
        }
        const name = {label, at, ...spot, boxes: mine, solid: 0, going: false, order: this.next = (this.next ?? 0) + 1};
        stay.push(name);
        stay.sort((a, b) => a.label.tier - b.label.tier);
        count[kind] = (count[kind] ?? 0) + 1;
        // One that is still going keeps its place and is still counted until it has gone.
        if (solid.some(other => touch(mine, other.boxes, STAY)) || solid.filter(other => other.label.kind === kind).length >= most) {
          waiting = true;
        } else {
          this.shown.set(label, name);
          solid.push(name);
        }
        break;
      }
    }
    for (const [label, name] of this.shown) {
      name.solid = Math.max(0, Math.min(1, name.solid + (name.going ? -ms : ms) / FADE));
      if (name.going && !name.solid) this.remove(label, view.now);
      waiting ||= name.going || name.solid < 1;
    }
    return waiting;
  }

  remove(label, now) {
    this.shown.delete(label);
    this.left.set(label.text, now);
  }
}

const inside = (some, {width, height}, margin) => some.every(b => b[0] >= margin && b[1] >= margin
  && b[2] <= width - margin && b[3] <= height - margin);
