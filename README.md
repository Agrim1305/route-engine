# route-engine

Finds the fastest driving route on Greater Adelaide's roads, with a CLI (`pfx`) that builds the road
graph, routes, checks a change before release, and answers route requests over HTTP. Status: routing,
release checks and the HTTP service work. The service has not been load tested yet. See
[DECISIONS.md](DECISIONS.md), [MEASUREMENTS.md](MEASUREMENTS.md) and [FAILURES.md](FAILURES.md).

## Build the graph

```bash
python3 -I scripts/prepare_data.py
```

```bash
./pfx build-graph
```

Needs Java 21 or newer, Maven and Python 3.

## Route

```bash
./pfx route --file golden/spot-check.json
```

The file lists `{name, from: [lat, lng], to: [lat, lng]}` pairs.

## Run the service

```bash
./pfx serve
```

It listens on 127.0.0.1 port 8080, this computer only, until Ctrl-C. `--host`, `--port`, `--threads` (searches
at once, 4) and `--queue` (requests that may wait, 16) change that; past both limits it answers 503. It will
not start on a missing, old or damaged graph. Coordinates are latitude first.

```bash
curl 'http://127.0.0.1:8080/route?from=-34.92852,138.60070&to=-34.93943,138.53453'
```

```json
{"algorithm":"astar","millis":440870,"seconds":440.87,"meters":6767.577575506357,"fromSnapped":[-34.9285241,138.600704],"fromSnappedMeters":0.5837996848283754,"toSnapped":[-34.9394309,138.5345296],"toSnappedMeters":0.10651075389640709}
```

`millis` and `seconds` are the driving time. Add `&algorithm=dijkstra` to change the search, or `&path=true` for
the points along the way. `/health` says it is up and `/metrics` has counts for Prometheus. There is no login,
HTTPS or limit per client, so do not put it on the internet as it is. The design is in
[DECISIONS.md](DECISIONS.md), entries 23 to 31.

## Check a change

```bash
./pfx verify
```

Compares A* with Dijkstra on 1,000 seeded random pairs of road points and 100 pairs along one edge,
compares some of those with a separate, simpler Dijkstra, and checks 20 golden routes in
`golden/adelaide.json` against their recorded times: to the millisecond on the graph file they were
recorded on, within 1% on any other. Exit status 0 passed, 1 a check failed, 2 it could not run (or had
nothing to check); `--json` lists each failure with its seed, pair and both answers. The golden times
came from this engine, so they detect change and do not show that a time is right.

## Known limits

- About half the road segments have no usable speed limit in the map and use a default speed for
  their road class: 361,576 <!-- claim: results/graph-build-v2.json /dataPrep/directedSegmentsDefaultSpeed --> of 723,772 <!-- claim: results/graph-build-v2.json /dataPrep/directedSegments --> directed segments.
- No turn restrictions, traffic lights, turn delays or traffic.
- Times are on the low side: the model ignores traffic lights, turns and acceleration, and drives
  every road at its limit or class default. On three routes compared by hand with Google Maps
  (2:00 am weekday departure, checked 17 December 2026), ours were 8% to 34% under the low end of
  Google's estimate. Three routes are too few to say how large the error is in general
  ([MEASUREMENTS.md](MEASUREMENTS.md), step 2).
- Car park, driveway and forecourt roads (`highway=service`) are left out. A coordinate among them
  snaps to the nearest road outside, which can add driving; the airport spot-check route does.
- Only roads that touch the covered box are in the graph. One that crosses its edge is kept whole; roads
  entirely outside are missing, so a route near the edge may miss a better way round.
- A coordinate snaps to the nearest mapped point on a road, not the nearest position along it. On a
  long straight stretch the route can start some way off, and a coordinate on the road itself is
  refused if no mapped point is within 1 km.
- Single machine. Local measurements are on JDK 25; CI builds and tests on Java 21.

## How this was built

Developed with AI assistance (Claude Code). I set the goals, made predictions
before the main measurements, ran the final search-time benchmarks and reviewed
the pull requests. Tests, planted bugs and a separate reference router check the
results.

## Licence

The code is under the [MIT licence](LICENSE). The map data and anything built from it are not: see below.

## Map data

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under
the [Open Database Licence (ODbL) 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Graphs built
from it, including the test extract in `src/test/resources/fixture/`, are derived databases under the
same licence.
