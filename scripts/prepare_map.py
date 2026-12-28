#!/usr/bin/env python3
"""Make the map page's two road files from the downloaded OpenStreetMap data.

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


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--from-raw", type=pathlib.Path, nargs="+", help="use these files, no download")
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("web"), help="folder to write to")
    args = parser.parse_args()
    raw_files = args.from_raw
    if not raw_files:
        raw_dir = pathlib.Path("data/raw")
        raw_dir.mkdir(parents=True, exist_ok=True)
        raw_files = prepare_data.download(prepare_data.BBOX, prepare_data.SNAPSHOT, raw_dir, prepare_data.ENDPOINT, 30)
    roads = read_roads(raw_files)
    for name, groups in (("roads-main.bin", MAIN), ("roads-small.bin", SMALL)):
        classes = []
        for group in groups:
            lines = [simplify(line) for line in join([way for kind in group for way in roads[kind]])]
            # Neighbours next to each other make for short steps: rows of about 400 m, west to east.
            classes.append(sorted(lines, key=lambda line: (line[0][1] // 400, line[0])))
        body = encode(classes)
        (args.out / name).write_bytes(body)
        print(f"{args.out / name}: {sum(map(len, classes))} lines, "
              f"{sum(len(line) for lines in classes for line in lines)} points, {len(body)} bytes, "
              f"{len(gzip.compress(body, mtime=0))} compressed")


if __name__ == "__main__":
    main()
