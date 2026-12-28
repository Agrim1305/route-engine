#!/usr/bin/env python3
"""Make the map page's roads, water, parks and names from OpenStreetMap data.

Standard library only. The roads drawn are the ones prepare_data.py routes on, by the same rules.
Map data (c) OpenStreetMap contributors, ODbL 1.0; so are the files this writes.

A file is a run of whole numbers, each 7 bits a byte with the lowest first, and made positive by
zigzag (0, -1, 1, -2 ... become 0, 1, 2, 3 ...). First FORMAT and the number of road classes. Then
for each class its number of lines, and for each line its number of points and each point's step
east and north from the point before it, across the whole file. A step is 1e-5 of a degree, about a
metre, and the first is from the south-west corner of prepare_data.BBOX.

Water and parks are kept the same way, in the classes sea, lakes, River Torrens and parks. All but the
river are closed shapes, whose holes run the other way round.

A file of street names begins with NAMES_FORMAT and the number of names. Each has the class of its road, 0 for
the biggest (and 3 more if the spots are for the suburb view), its length in bytes and its letters, then its number of spots(). A spot is its steps east and
north from the last one, half its slope in degrees and an eighth of its room in metres.
"""
import argparse
import collections
import gzip
import hashlib
import json
import math
import pathlib
import sys

sys.path.insert(0, str(pathlib.Path(__file__).parent))
import prepare_data  # noqa: E402

FORMAT = 1
NAMES_FORMAT = 2
MAIN = (("motorway", "trunk"), ("primary",), ("secondary",), ("tertiary",))  # drawn as they come into view
SMALL = (("unclassified", "residential"),)
TOLERANCE = 1.5  # steps: a point this close to the line without it is dropped
SCRAP = 100  # steps: a piece of a class's roads shorter than this in all is left to the next class down

# The names on the whole map, and the ones that join them a little closer. OpenStreetMap has no population for
# most suburbs, so these are chosen by hand. Every other place waits until the streets show.
TOWNS = ("Adelaide", "Gawler", "Mount Barker", "Glenelg", "Salisbury", "Willunga", "Strathalbyn", "Morphett Vale")
MAIN_SUBURBS = ("Port Adelaide", "Elizabeth", "Marion", "Stirling", "Tea Tree Gully", "Norwood", "Hahndorf",
                "Aldinga Beach", "McLaren Vale", "Birdwood", "Virginia", "Lobethal", "Brighton", "Unley",
                "Henley Beach", "Prospect", "Blackwood", "Mawson Lakes", "Golden Grove", "Port Noarlunga",
                "Hallett Cove", "Campbelltown", "Burnside", "West Lakes", "Semaphore", "Mitcham", "Woodside",
                "Macclesfield", "Meadows", "Williamstown", "Mount Pleasant", "Clarendon", "Nairne", "Echunga",
                "Angle Vale", "Two Wells", "Lyndoch", "Kersbrook", "Gumeracha")
LANDMARKS = {("way", 1336429555): "Victoria Square", ("way", 268922032): "Adelaide Oval",
             ("way", 225562373): "Rundle Mall", ("way", 27932512): "Central Market",
             ("way", 14306406): "Botanic Garden", ("way", 50550960): "Adelaide Zoo",
             ("relation", 19650944): "Railway Station", ("way", 182327961): "Royal Adelaide Hospital",
             ("node", 8954317322): "University of Adelaide"}

AROUND = (-36.2, 137.3, -33.8, 140.0)  # south, west, north, east: how far the sea is drawn, for wide screens
PARK_LANDS_GOLF = 4186159  # a golf course, but part of the Park Lands round the city; others are not drawn
LEAST = 10  # hectares: smaller lakes and parks are left out
SHAPE_TOLERANCE = 5  # steps, for water and parks
FAR_TOLERANCE = 150  # steps, for the coast beyond the roads
# How a street is named: where it strays from a straight line by no more than so many metres, at places so many
# metres apart, with room for each letter. From further off a bend shows less and a letter covers more.
STREET_VIEW = (2.5, 400, 5.5)
SUBURB_VIEW = (15, 1500, 27)
EAST = math.cos(math.radians(34.93))  # a step east is this much shorter than a step north, as in map.js


def step(node):
    south, west, _, _ = prepare_data.BBOX
    return round((node["lon"] - west) * 1e5), round((node["lat"] - south) * 1e5)


def read_roads(raw_files):
    """Each drivable way's points, by the class of its highway tag."""
    nodes, ways = {}, {}
    for path in raw_files:
        for element in json.loads(path.read_bytes())["elements"]:
            (nodes if element["type"] == "node" else ways)[element["id"]] = element
    roads = collections.defaultdict(list)
    for _, way in sorted(ways.items()):
        tags = way.get("tags", {})
        if (tags.get("highway") in prepare_data.DEFAULT_KMH and not prepare_data.closed_to_cars(tags)
                and any(prepare_data.directions(tags))):
            roads[tags["highway"].removesuffix("_link")].append([step(nodes[n]) for n in way["nodes"]])
    return roads


def join(ways):
    """Joins ways end to end wherever exactly two of them meet."""
    ends = collections.defaultdict(list)
    for i, way in enumerate(ways):
        ends[way[0]].append(i)
        ends[way[-1]].append(i)
    used, lines = set(), []
    for i, way in enumerate(ways):
        if i in used:
            continue
        used.add(i)
        line = list(way)
        for _ in range(2):  # on from the last point, then turned round, on from the first
            while len(ends[line[-1]]) == 2:
                following = [j for j in ends[line[-1]] if j not in used]
                if not following:
                    break
                used.add(following[0])
                other = ways[following[0]]
                line += other[1:] if other[0] == line[-1] else other[-2::-1]
            line.reverse()
        lines.append(line)
    return lines


def scraps(ways):
    """The ways that are not joined to at least SCRAP steps of road: specks on the wide map."""
    parent = {}

    def root(point):
        while parent.setdefault(point, point) != point:
            parent[point] = parent[parent[point]]
            point = parent[point]
        return point

    for way in ways:
        for point in way[1:]:
            parent[root(point)] = root(way[0])
    length = collections.Counter()
    for way in ways:
        length[root(way[0])] += sum(math.dist(a, b) for a, b in zip(way, way[1:]))
    return [way for way in ways if length[root(way[0])] < SCRAP]


def distance(p, a, b):
    """From p to the nearest part of the straight line between a and b."""
    dx, dy = b[0] - a[0], b[1] - a[1]
    length = dx * dx + dy * dy
    along = max(0, min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / length)) if length else 0
    return math.hypot(p[0] - a[0] - along * dx, p[1] - a[1] - along * dy)


def simplify(line, tolerance=TOLERANCE):
    """Drops points within `tolerance` of the line that is left (Douglas and Peucker's method)."""
    keep, todo = {0, len(line) - 1}, [(0, len(line) - 1)]
    while todo:
        first, last = todo.pop()
        far, at = max(((distance(line[i], line[first], line[last]), i) for i in range(first + 1, last)),
                      default=(0, 0))
        if far > tolerance:
            keep.add(at)
            todo += [(first, at), (at, last)]
    return [line[i] for i in sorted(keep)]


def number(value):
    value = value * 2 if value >= 0 else -value * 2 - 1
    out = bytearray()
    while value > 127:
        out.append(value & 127 | 128)
        value >>= 7
    out.append(value)
    return out


def encode(classes):
    out = number(FORMAT) + number(len(classes))
    x = y = 0
    for lines in classes:
        out += number(len(lines))
        for line in lines:
            out += number(len(line))
            for px, py in line:
                out += number(px - x) + number(py - y)
                x, y = px, py
    return bytes(out)


def download_more(raw_dir, name, query):
    path = raw_dir / f"{name}_{hashlib.sha256(query.encode()).hexdigest()[:12]}.json"
    if not path.exists():
        print(f"downloading {name}", file=sys.stderr)
        path.write_bytes(prepare_data.fetch(query, prepare_data.ENDPOINT, 30, False)[0])
    return path


def download_names(raw_dir):
    """Towns, suburbs and LANDMARKS, as of the roads' own snapshot."""
    ids = "".join(f"{kind}({number});" for kind, number in LANDMARKS)
    return download_more(raw_dir, "names", (
        f'[out:json][timeout:120][date:"{prepare_data.SNAPSHOT}"];('
        f'node["place"~"^(city|town|village|suburb)$"]["name"]({",".join(map(str, prepare_data.BBOX))});{ids});'
        "out tags center;"))


def download_shapes(raw_dir):
    """The coast, lakes, the River Torrens and parks, as of the roads' own snapshot."""
    box, around = (",".join(map(str, b)) for b in (prepare_data.BBOX, AROUND))
    return download_more(raw_dir, "shapes", (
        f'[out:json][timeout:180][date:"{prepare_data.SNAPSHOT}"];(way["natural"="coastline"]({around});'
        f'wr["natural"="water"]({box});wr["landuse"="reservoir"]({box});way["waterway"="river"]["name"~"Torrens"]({box});'
        f'wr["leisure"~"^(park|nature_reserve|garden)$"]({box});rel({PARK_LANDS_GOLF}););out body geom;'))


def turn(ring):
    """Twice the area inside, in square steps: positive if the ring runs anticlockwise."""
    return sum(a[0] * b[1] - b[0] * a[1] for a, b in zip(ring, ring[1:]))


def rings(element):
    """An element's closed shapes: outer ones anticlockwise, holes clockwise."""
    parts = {1: [], -1: []}
    for member in element.get("members", [element]):
        if member["type"] == "way" and member.get("geometry"):
            parts[-1 if member.get("role") == "inner" else 1].append([step(p) for p in member["geometry"]])
    return [ring if turn(ring) * way > 0 else ring[::-1]
            for way, ways in parts.items() for ring in join(ways) if ring[0] == ring[-1] and len(ring) > 3]


def cut(line, west, south, east, north):
    """The parts of a line inside a box, ending on its edge."""
    parts, part = [], []
    for a, b in zip(line, line[1:]):
        first, last = 0, 1  # how far along from a to b the inside begins and ends
        for start, change, low, high in ((a[0], b[0] - a[0], west, east), (a[1], b[1] - a[1], south, north)):
            if change:
                enter, leave = sorted(((low - start) / change, (high - start) / change))
                first, last = max(first, enter), min(last, leave)
            elif not low <= start <= high:
                first, last = 1, 0
        if first >= last:
            continue
        ends = [(round(a[0] + (b[0] - a[0]) * t), round(a[1] + (b[1] - a[1]) * t)) for t in (first, last)]
        if first > 0 or not part:
            if part:
                parts.append(part)
            part = [ends[0]]
        part.append(ends[1])
        if last < 1:
            parts.append(part)
            part = []
    return parts + [part] if part else parts


def follow(ways):
    """Joins ways end to end without turning any round."""
    onward = {way[0]: way for way in ways}
    ended = {way[-1] for way in ways}
    lines = []
    for way in sorted(ways, key=lambda way: way[0] in ended):  # those nothing leads to, then what is left: islands
        line = []
        while way and onward.pop(way[0], None):
            line += way[1:] if line else way
            way = onward.get(line[-1])
        if line:
            lines.append(line)
    return lines


def sea(coast):
    """The sea inside AROUND. OpenStreetMap draws a coast with the water on its right, so where one leaves the
    box the sea's edge goes on clockwise round the box to where the next comes in."""
    south, west, north, east = AROUND
    (west, south), (east, north) = step({"lat": south, "lon": west}), step({"lat": north, "lon": east})
    w, h = east - west, north - south

    def round_box(p):  # how far clockwise from the south-west corner
        if p[0] == west:
            return p[1] - south
        if p[1] == north:
            return h + p[0] - west
        if p[0] == east:
            return h + w + north - p[1]
        return 2 * h + w + east - p[0]

    lines = [part for line in follow(coast) for part in cut(line, west, south, east, north)]
    shapes = [line for line in lines if line[0] == line[-1]]  # islands
    todo = [line for line in lines if line[0] != line[-1]]
    corners = [(h, (west, north)), (h + w, (east, north)), (2 * h + w, (east, south)), (2 * h + 2 * w, (west, south))]
    around = 2 * (w + h)
    for line in todo:
        for end in (line[0], line[-1]):
            if end[0] not in (west, east) and end[1] not in (south, north):
                raise SystemExit(f"the coast has a gap at {end}")
    while todo:
        shape = list(todo.pop())
        while True:
            at = round_box(shape[-1])
            following = min([*todo, shape], key=lambda line: (round_box(line[0]) - at) % around)
            gap = (round_box(following[0]) - at) % around
            shape += [corner for along, corner in sorted(((place - at) % around, corner) for place, corner in corners)
                      if along < gap]
            if following is shape:
                break
            todo.remove(following)
            shape += following
        shapes.append(shape + shape[:1])
    return shapes


def far_simpler(line):
    """Simplifies the coast, more so beyond the roads, where it only shows from far away."""
    south, west, north, east = prepare_data.BBOX
    (left, bottom), (right, top) = step({"lat": south, "lon": west}), step({"lat": north, "lon": east})
    parts, was = [], None
    for p in line:
        near = left - 2000 < p[0] < right and bottom - 2000 < p[1] < top + 2000
        if near != was:
            parts.append((near, parts[-1][1][-1:] if parts else []))
            was = near
        parts[-1][1].append(p)
    out = []
    for near, part in parts:
        out += simplify(part, SHAPE_TOLERANCE if near else FAR_TOLERANCE)[1 if out else 0:]
    return out


def read_shapes(path):
    """What water-parks.bin holds: the sea, lakes, the River Torrens and parks."""
    coast, lakes, river, parks = [], [], [], []
    hectare = 2 * 1e4 / (1.11 ** 2 * EAST)  # as turn() measures it
    for element in sorted(json.loads(path.read_bytes())["elements"], key=lambda e: (e["type"], e["id"])):
        tags = element["tags"]
        if tags.get("natural") == "coastline":
            coast.append([step(p) for p in element["geometry"]])
        elif "waterway" in tags:
            river.append([step(p) for p in element["geometry"]])
        else:
            wet = tags.get("natural") == "water" or tags.get("landuse") == "reservoir"
            if tags.get("intermittent") == "yes" if wet else tags.get("access") in ("no", "private"):
                continue  # often dry, or not open to anyone
            shapes = rings(element)
            if sum(map(turn, shapes)) >= LEAST * hectare:
                (lakes if wet else parks).extend(ring for ring in shapes if abs(turn(ring)) > hectare / 2)
    return [[far_simpler(shape) for shape in sea(coast)], *(
        [short for line in lines if len(short := simplify(line, tolerance)) > least]
        for lines, tolerance, least in ((lakes, SHAPE_TOLERANCE, 3), (join(river), TOLERANCE, 1), (parks, SHAPE_TOLERANCE, 3)))]


def read_places(names_file):
    """What names.json holds: each place's name, latitude and longitude, the most important first."""
    places, landmarks = {}, {}
    for element in sorted(json.loads(names_file.read_bytes())["elements"], key=lambda e: e["id"]):
        at = element.get("center", element)
        at = [round(at["lat"], 5), round(at["lon"], 5)]
        label = LANDMARKS.get((element["type"], element["id"]))
        if label:
            landmarks[label] = at
        else:
            places.setdefault(element["tags"]["name"], at)
    missing = [name for name in [*TOWNS, *MAIN_SUBURBS, *LANDMARKS.values()] if name not in places and name not in landmarks]
    if missing:
        raise SystemExit(f"not in the map data: {', '.join(missing)}")
    return {"towns": [[name, *places.pop(name)] for name in TOWNS],
            "mainSuburbs": [[name, *places.pop(name)] for name in MAIN_SUBURBS],
            "suburbs": [[name, *at] for name, at in places.items()],
            "landmarks": [[name, *landmarks[name]] for name in LANDMARKS.values()]}


def spots(name, lines, stray, apart, letter):
    """Where a street's name can be written along it: x and y in steps, the slope in degrees and the metres of
    straight street it is in the middle of. The roomiest come first."""
    found = []
    for line in lines:
        line = [(x * EAST * 1.11, y * 1.11) for x, y in line]  # metres
        first = 0
        while first < len(line) - 1:
            last = first + 1
            while last + 1 < len(line) and all(distance(p, line[first], line[last + 1]) <= stray
                                               for p in line[first + 1:last + 1]):
                last += 1
            (ax, ay), (bx, by) = line[first], line[last]
            length = math.dist(line[first], line[last])
            count = max(1, int(length // apart))
            for i in range(count):
                part = (i + 0.5) / count
                room = 2 * min(part, 1 - part) * length
                if room >= letter * len(name):
                    slope = math.degrees(math.atan2(by - ay, bx - ax))
                    slope = (slope + 90) % 180 - 90  # so that it is never upside down
                    found.append((-round(room), round((ax + (bx - ax) * part) / EAST / 1.11),
                                  round((ay + (by - ay) * part) / 1.11), round(slope)))
            first = last
    kept = []
    for room, x, y, slope in sorted(found):  # the two sides of a divided road need only one
        if all(math.hypot((x - k[0]) * EAST, y - k[1]) * 1.11 >= apart * 0.6 for k in kept):
            kept.append((x, y, slope, -room))
    return kept


def read_streets(raw_files):
    """What road-names.bin and street-names.bin hold: rows of class, name and its spots()."""
    nodes, ways = {}, {}
    for path in raw_files:
        for element in json.loads(path.read_bytes())["elements"]:
            (nodes if element["type"] == "node" else ways)[element["id"]] = element
    files = []
    for groups in (MAIN[:3], MAIN[3:] + SMALL):
        rows = []
        for rank, group in enumerate(groups):
            named = collections.defaultdict(list)
            for _, way in sorted(ways.items()):
                tags = way.get("tags", {})
                if (tags.get("highway") in group and "name" in tags and not prepare_data.closed_to_cars(tags)
                        and any(prepare_data.directions(tags))):
                    named[tags["name"]].append([step(nodes[n]) for n in way["nodes"]])
            for name, lines in named.items():
                lines = [simplify(line) for line in join(lines)]
                for more, how in ((0, STREET_VIEW), (3, SUBURB_VIEW)) if groups == MAIN[:3] else ((0, STREET_VIEW),):
                    at = spots(name, lines, *how)
                    if at:
                        rows.append((rank + more, name, at))
        # Neighbours next to each other make for short steps, as with the roads.
        files.append(sorted(rows, key=lambda row: (row[0], row[2][0][1] // 400, row[2][0])))
    return files


def encode_streets(rows):
    out = number(NAMES_FORMAT) + number(len(rows))
    x = y = 0
    for rank, name, at in rows:
        letters = name.encode()
        out += number(rank) + number(len(letters)) + letters + number(len(at))
        for px, py, slope, room in at:
            out += number(px - x) + number(py - y) + number(round(slope / 2)) + number(room // 8)
            x, y = px, py
    return bytes(out)


def write(path, body):
    path.write_bytes(body)
    print(f"{path}: {len(body)} bytes, {len(gzip.compress(body, mtime=0))} compressed")


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--from-raw", type=pathlib.Path, nargs="+", help="use these files, no download")
    parser.add_argument("--names-from-raw", type=pathlib.Path, help="with --from-raw: also make the names, from this file")
    parser.add_argument("--shapes-from-raw", type=pathlib.Path, help="with --from-raw: also make the water and parks, from this file")
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("web"), help="folder to write to")
    args = parser.parse_args()
    raw_files = args.from_raw
    if not raw_files:
        raw_dir = pathlib.Path("data/raw")
        raw_dir.mkdir(parents=True, exist_ok=True)
        raw_files = prepare_data.download(prepare_data.BBOX, prepare_data.SNAPSHOT, raw_dir, prepare_data.ENDPOINT, 30)
        args.names_from_raw = download_names(raw_dir)
        args.shapes_from_raw = download_shapes(raw_dir)
    roads = read_roads(raw_files)
    left = []  # scraps of the classes above
    for name, groups in (("roads-main.bin", MAIN), ("roads-small.bin", SMALL)):
        classes = []
        for group in groups:
            ways = left + [way for kind in group for way in roads[kind]]
            left = scraps(ways) if groups is MAIN else []
            lines = [simplify(line) for line in join([way for way in ways if way not in left])]
            # Neighbours next to each other make for short steps: rows of about 400 m, west to east.
            classes.append(sorted(lines, key=lambda line: (line[0][1] // 400, line[0])))
        body = encode(classes)
        (args.out / name).write_bytes(body)
        print(f"{args.out / name}: {sum(map(len, classes))} lines, "
              f"{sum(len(line) for lines in classes for line in lines)} points, {len(body)} bytes, "
              f"{len(gzip.compress(body, mtime=0))} compressed")
    if args.shapes_from_raw:
        write(args.out / "water-parks.bin", encode(read_shapes(args.shapes_from_raw)))
    if args.names_from_raw:
        rows = ",\n".join(f'"{kind}": [\n' + ",\n".join(map(json.dumps, places)) + "]"
                         for kind, places in read_places(args.names_from_raw).items())
        write(args.out / "names.json", ("{" + rows + "}\n").encode())
        for name, streets in zip(("road-names.bin", "street-names.bin"), read_streets(raw_files)):
            write(args.out / name, encode_streets(streets))


if __name__ == "__main__":
    main()
