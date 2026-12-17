#!/usr/bin/env python3
"""Download Greater Adelaide's drivable roads from OpenStreetMap and write a directed edge list.

Standard library only. This script applies the OpenStreetMap tag rules; Java builds the graph from
its output (see DECISIONS.md). Map data (c) OpenStreetMap contributors, ODbL 1.0.
"""
import argparse
import collections
import datetime
import hashlib
import json
import pathlib
import re
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

BBOX = (-35.35, 138.43, -34.50, 139.10)  # south, west, north, east
SNAPSHOT = "2026-12-17T00:00:00Z"  # OSM data as of this instant, so a re-download matches
ENDPOINT = "https://overpass-api.de/api/interpreter"
USER_AGENT = "route-engine-data-prep"
MAX_SPLIT_DEPTH = 3
ATTEMPTS = 5
TRANSIENT_STATUS = {429, 502, 503, 504}
GATEWAY_TIMEOUT = {502, 504}  # a busy server may still accept a smaller area

# Drivable classes and the speed (km/h) assumed when a road has no usable maxspeed tag.
DEFAULT_KMH = {
    "motorway": 100, "motorway_link": 60,
    "trunk": 80, "trunk_link": 50,
    "primary": 60, "primary_link": 50,
    "secondary": 60, "secondary_link": 50,
    "tertiary": 60, "tertiary_link": 50,
    "unclassified": 50,
    "residential": 50,
}
NO_CAR_ACCESS = {"no", "private", "agricultural", "forestry", "emergency", "delivery"}
MAX_PLAUSIBLE_KMH = 110  # South Australia's highest posted limit; anything above is a tag error


def parse_maxspeed(raw):
    """km/h as an int, the lowest of a ';' list, or None if any part is not understood."""
    values = []
    for part in raw.split(";"):
        part = part.strip()
        if part in ("AU:urban", "AU:rural"):
            values.append(50 if part == "AU:urban" else 100)
            continue
        match = re.fullmatch(r"(\d+)\s*(km/h|kmh|kph|mph)?", part)
        if not match:
            return None
        kmh = int(int(match[1]) * (1.609344 if match[2] == "mph" else 1))
        if not 5 <= kmh <= MAX_PLAUSIBLE_KMH:
            return None
        values.append(kmh)
    return min(values)


def directions(tags):
    """(forward, backward): which ways along the node list cars may drive."""
    oneway = tags.get("oneway")
    if oneway in ("yes", "true", "1"):
        return True, False
    if oneway in ("-1", "reverse"):
        return False, True
    if oneway in ("no", "false", "0"):
        return True, True
    if oneway in ("reversible", "alternating"):
        return False, False  # direction depends on the time of day, which we do not model
    if tags.get("junction") in ("roundabout", "circular") or tags.get("highway") == "motorway":
        return True, False
    return True, True


def closed_to_cars(tags):
    """The most specific access tag wins, as in OpenStreetMap's access hierarchy."""
    for key in ("motorcar", "motor_vehicle", "vehicle", "access"):
        if key in tags:
            return tags[key] in NO_CAR_ACCESS
    return False


def fetch(query, endpoint, retry_seconds, splittable):
    """One Overpass response as (bytes, parsed). Raises TimeoutError if the area is too big."""
    request = urllib.request.Request(
        endpoint, data=urllib.parse.urlencode({"data": query}).encode(),
        headers={"User-Agent": USER_AGENT})
    for attempt in range(1, ATTEMPTS + 1):
        try:
            with urllib.request.urlopen(request, timeout=300) as response:
                body = response.read()
            break
        except urllib.error.HTTPError as error:
            if error.code not in TRANSIENT_STATUS:
                raise
            print(f"  server busy (HTTP {error.code}), attempt {attempt}", file=sys.stderr)
            if splittable and error.code in GATEWAY_TIMEOUT and attempt >= 3:
                raise TimeoutError(f"HTTP {error.code} three times") from error
        except urllib.error.URLError as error:
            print(f"  network error ({error.reason}), attempt {attempt}", file=sys.stderr)
        if attempt < ATTEMPTS:
            time.sleep(retry_seconds * 2 ** (attempt - 1))
    else:
        raise SystemExit(f"Overpass failed {ATTEMPTS} times; try again later")
    parsed = json.loads(body)
    if "runtime error" in parsed.get("remark", ""):  # Overpass reports query timeouts with HTTP 200
        raise TimeoutError(parsed["remark"])
    return body, parsed


def download(bbox, date, raw_dir, endpoint, retry_seconds, depth=0):
    """Raw tile files covering bbox, splitting an area into quarters if it times out."""
    south, west, north, east = bbox
    classes = "|".join(DEFAULT_KMH)
    query = (f'[out:json][timeout:180][date:"{date}"];'
             f'way["highway"~"^({classes})$"]({south},{west},{north},{east});'
             "out body;>;out skel qt;")
    path = raw_dir / f"tile_{hashlib.sha256(query.encode()).hexdigest()[:12]}.json"
    meta_path = path.with_suffix(".meta.json")
    if path.exists() and meta_path.exists():
        return [path]
    print(f"downloading {bbox}", file=sys.stderr)
    try:
        body, parsed = fetch(query, endpoint, retry_seconds, depth < MAX_SPLIT_DEPTH)
    except TimeoutError as error:
        if depth >= MAX_SPLIT_DEPTH:
            raise SystemExit(f"tile {bbox} still times out: {error}") from error
        print(f"  splitting into quarters: {error}", file=sys.stderr)
        mid_lat = round((south + north) / 2, 5)
        mid_lon = round((west + east) / 2, 5)
        quarters = [(south, west, mid_lat, mid_lon), (south, mid_lon, mid_lat, east),
                    (mid_lat, west, north, mid_lon), (mid_lat, mid_lon, north, east)]
        return [p for q in quarters
                for p in download(q, date, raw_dir, endpoint, retry_seconds, depth + 1)]
    base = parsed["osm3s"]["timestamp_osm_base"]
    if base < date:
        raise SystemExit(f"server data ({base}) is older than the snapshot date ({date})")
    path.write_bytes(body)
    now = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    meta_path.write_text(json.dumps(
        {"bbox": bbox, "query": query, "downloadedAt": now, "serverTimestampOsmBase": base}))
    return [path]


def convert(raw_files, crop, out):
    """Apply the tag rules to the raw tiles and write the edge list. Returns the report."""
    nodes, ways = {}, {}
    for path in raw_files:
        for element in json.loads(path.read_bytes())["elements"]:
            if element["type"] == "node":
                nodes[element["id"]] = (round(element["lat"] * 1e7), round(element["lon"] * 1e7))
            elif element["type"] == "way":
                ways[element["id"]] = (element["nodes"], element.get("tags", {}))

    def inside(node):
        if crop is None:
            return True
        lat, lon = nodes[node][0] / 1e7, nodes[node][1] / 1e7
        return crop[0] <= lat <= crop[2] and crop[1] <= lon <= crop[3]

    index, edges = {}, []
    counts = collections.Counter()
    unparsed = collections.Counter()
    for way_id in sorted(ways):
        refs, tags = ways[way_id]
        if tags.get("highway") not in DEFAULT_KMH:
            continue
        if closed_to_cars(tags):
            counts["waysDroppedNoCarAccess"] += 1
            continue
        forward, backward = directions(tags)
        if not forward and not backward:
            counts["waysDroppedReversible"] += 1
            continue
        speeds, bad = {}, set()
        for name, allowed in (("forward", forward), ("backward", backward)):
            if not allowed:
                continue
            raw = tags.get(f"maxspeed:{name}", tags.get("maxspeed"))
            kmh = None if raw is None else parse_maxspeed(raw)
            if raw is not None and kmh is None:
                bad.add(raw)
            speeds[name] = (DEFAULT_KMH[tags["highway"]], True) if kmh is None else (kmh, False)
        unparsed.update(bad)
        used = False
        for a, b in zip(refs, refs[1:]):
            if a == b or not (inside(a) and inside(b)):
                continue
            ia, ib = index.setdefault(a, len(index)), index.setdefault(b, len(index))
            for name, (kmh, defaulted) in speeds.items():
                edges.append((ia, ib, kmh) if name == "forward" else (ib, ia, kmh))
                counts["directedSegmentsDefaultSpeed"] += defaulted
            used = True
        counts["waysUsed"] += used

    out.parent.mkdir(parents=True, exist_ok=True)
    with out.open("w") as file:
        file.write(f"route-engine-edges 1\nnodes {len(index)}\n")
        file.writelines(f"{nodes[n][0]} {nodes[n][1]}\n" for n in index)  # dicts keep insertion order
        file.write(f"edges {len(edges)}\n")
        file.writelines(f"{a} {b} {kmh}\n" for a, b, kmh in edges)
    return {
        "nodes": len(index),
        "directedSegments": len(edges),
        "waysUsed": counts["waysUsed"],
        "waysDroppedNoCarAccess": counts["waysDroppedNoCarAccess"],
        "waysDroppedReversible": counts["waysDroppedReversible"],
        "directedSegmentsDefaultSpeed": counts["directedSegmentsDefaultSpeed"],
        "unparsedMaxspeed": dict(sorted(unparsed.items())),
        "edgeListSha256": hashlib.sha256(out.read_bytes()).hexdigest(),
    }


def describe(path):
    meta_path = path.with_suffix(".meta.json")
    meta = json.loads(meta_path.read_text()) if meta_path.exists() else {}
    meta.pop("query", None)
    data = path.read_bytes()
    return {"file": path.name, "bytes": len(data), "sha256": hashlib.sha256(data).hexdigest(), **meta}


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--date", default=SNAPSHOT, help="OSM snapshot instant")
    parser.add_argument("--raw-dir", type=pathlib.Path, default=pathlib.Path("data/raw"))
    parser.add_argument("--from-raw", type=pathlib.Path, nargs="+", help="use these files, no download")
    parser.add_argument("--crop", help="south,west,north,east: keep only segments inside this box")
    parser.add_argument("--out", type=pathlib.Path, default=pathlib.Path("data/adelaide.edges.tsv"))
    parser.add_argument("--endpoint", default=ENDPOINT, help="Overpass interpreter URL")
    parser.add_argument("--retry-seconds", type=float, default=30, help="base wait between retries")
    args = parser.parse_args()

    raw_files = args.from_raw
    if not raw_files:
        args.raw_dir.mkdir(parents=True, exist_ok=True)
        raw_files = download(BBOX, args.date, args.raw_dir, args.endpoint, args.retry_seconds)
    crop = tuple(float(v) for v in args.crop.split(",")) if args.crop else None
    report = {
        "bbox": BBOX,
        "crop": crop,
        "snapshotDate": None if args.from_raw else args.date,
        "tiles": [describe(path) for path in raw_files],
        **convert(raw_files, crop, args.out),
    }
    pathlib.Path(f"{args.out}.report.json").write_text(json.dumps(report, indent=2) + "\n")
    print(f"{args.out}: {report['nodes']} nodes, {report['directedSegments']} directed segments")


if __name__ == "__main__":
    main()
