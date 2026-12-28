#!/usr/bin/env python3
"""Make the map page's two road files and its names from OpenStreetMap data.

Standard library only. The roads drawn are the ones prepare_data.py routes on, by the same rules.
Map data (c) OpenStreetMap contributors, ODbL 1.0; so are the files this writes.

A file is a run of whole numbers, each 7 bits a byte with the lowest first, and made positive by
zigzag (0, -1, 1, -2 ... become 0, 1, 2, 3 ...). First FORMAT and the number of road classes. Then
for each class its number of lines, and for each line its number of points and each point's step
east and north from the point before it, across the whole file. A step is 1e-5 of a degree, about a
metre, and the first is from the south-west corner of prepare_data.BBOX.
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
MAIN = (("motorway", "trunk"), ("primary",), ("secondary",), ("tertiary",))  # drawn as they come into view
SMALL = (("unclassified", "residential"),)
TOLERANCE = 1.5  # steps: a point this close to the line without it is dropped
SCRAP = 100  # steps: a piece of a class's roads shorter than this in all is left to the next class down

# The names on the wide view, and the zoom (pixels to a step) each appears at. Every other name waits
# until the streets show.
WIDE = {"Adelaide": 0, "Gawler": 0, "Mount Barker": 0, "Willunga": 0, "Glenelg": 0, "Salisbury": 0,
        "Stirling": .0085, "Morphett Vale": .0085, "Birdwood": .0085, "Strathalbyn": .0085,
        "Port Adelaide": .012, "Aldinga Beach": .012, "Elizabeth": .012, "Tea Tree Gully": .012,
        "Hahndorf": .012, "Marion": .012}
CITY = (-34.941, 138.580, -34.900, 138.6145)  # where streets are named: south, west, north, east
STREETS = ("King William Street", "North Terrace", "South Terrace", "West Terrace", "Hindley Street",
           "Rundle Street", "Grote Street", "Wakefield Street", "Gouger Street", "Pulteney Street", "Hutt Street",
           "O'Connell Street", "Melbourne Street")
LANDMARKS = {("way", 1336429555): "Victoria Square", ("way", 268922032): "Adelaide Oval",
             ("way", 225562373): "Rundle Mall", ("way", 27932512): "Central Market",
             ("way", 14306406): "Botanic Garden", ("way", 50550960): "Adelaide Zoo",
             ("relation", 19650944): "Railway Station", ("way", 182327961): "Royal Adelaide Hospital",
             ("node", 8954317322): "University of Adelaide"}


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


def simplify(line):
    """Drops points within TOLERANCE of the line that is left (Douglas and Peucker's method)."""
    keep, todo = {0, len(line) - 1}, [(0, len(line) - 1)]
    while todo:
        first, last = todo.pop()
        far, at = max(((distance(line[i], line[first], line[last]), i) for i in range(first + 1, last)),
                      default=(0, 0))
        if far > TOLERANCE:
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


def download_names(raw_dir):
    """Towns, suburbs and LANDMARKS, as of the roads' own snapshot."""
    ids = "".join(f"{kind}({number});" for kind, number in LANDMARKS)
    query = (f'[out:json][timeout:120][date:"{prepare_data.SNAPSHOT}"];('
             f'node["place"~"^(city|town|village|suburb)$"]["name"]({",".join(map(str, prepare_data.BBOX))});{ids});'
             "out tags center;")
    path = raw_dir / f"names_{hashlib.sha256(query.encode()).hexdigest()[:12]}.json"
    if not path.exists():
        print("downloading names", file=sys.stderr)
        path.write_bytes(prepare_data.fetch(query, prepare_data.ENDPOINT, 30, False)[0])
    return path


def read_names(names_file, raw_files):
    """What names.json holds. Positions are latitude, longitude; a street's are its two ends."""
    places, landmarks = {}, {}
    for element in sorted(json.loads(names_file.read_bytes())["elements"], key=lambda e: e["id"]):
        at = element.get("center", element)
        at = [round(at["lat"], 5), round(at["lon"], 5)]
        label = LANDMARKS.get((element["type"], element["id"]))
        if label:
            landmarks[label] = at
        else:
            places.setdefault(element["tags"]["name"], at)
    missing = [name for name in [*WIDE, *LANDMARKS.values()] if name not in places and name not in landmarks]
    if missing:
        raise SystemExit(f"not in the map data: {', '.join(missing)}")

    points = collections.defaultdict(list)
    elements = [e for path in raw_files for e in json.loads(path.read_bytes())["elements"]]
    nodes = {e["id"]: (round(e["lat"], 5), round(e["lon"], 5)) for e in elements if e["type"] == "node"}
    south, west, north, east = CITY
    for way in elements:
        name = way.get("tags", {}).get("name")
        if way["type"] == "way" and name in STREETS:
            points[name] += [nodes[n] for n in way["nodes"]
                             if south <= nodes[n][0] <= north and west <= nodes[n][1] <= east]
    streets = []
    for name in STREETS:
        if not points[name]:
            raise SystemExit(f"not in the map data: {name}")
        spread = [max(p[i] for p in points[name]) - min(p[i] for p in points[name]) for i in (0, 1)]
        along = 0 if spread[0] > spread[1] else 1
        streets.append([name, *min(points[name], key=lambda p: (p[along], p)), *max(points[name], key=lambda p: (p[along], p))])
    return {"towns": [[name, *places.pop(name), zoom] for name, zoom in WIDE.items()],
            "suburbs": [[name, *at] for name, at in places.items()],
            "streets": streets, "landmarks": [[name, *landmarks[name]] for name in LANDMARKS.values()]}


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--from-raw", type=pathlib.Path, nargs="+", help="use these files, no download")
    parser.add_argument("--names-from-raw", type=pathlib.Path, help="with --from-raw: also make the names, from this file")
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("web"), help="folder to write to")
    args = parser.parse_args()
    raw_files = args.from_raw
    if not raw_files:
        raw_dir = pathlib.Path("data/raw")
        raw_dir.mkdir(parents=True, exist_ok=True)
        raw_files = prepare_data.download(prepare_data.BBOX, prepare_data.SNAPSHOT, raw_dir, prepare_data.ENDPOINT, 30)
        args.names_from_raw = download_names(raw_dir)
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
    if args.names_from_raw:
        names = read_names(args.names_from_raw, raw_files)
        rows = ",\n".join(f'"{kind}": [\n' + ",\n".join(map(json.dumps, rows)) + "]" for kind, rows in names.items())
        (args.out / "names.json").write_text("{" + rows + "}\n")
        print(f"{args.out / 'names.json'}: {sum(map(len, names.values()))} names")


if __name__ == "__main__":
    main()
