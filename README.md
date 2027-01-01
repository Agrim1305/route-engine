# route-engine

A driving-route engine for Greater Adelaide, with checks designed to catch wrong routes before a change is released.

![A light map of Greater Adelaide with a red route from Victoria Square to Mount Barker, and a panel with 23 min, 32.5 km, the junctions each search checked and the main roads](docs/map.png)

Give it two places and it finds the fastest drive between them, from this map page, from the command line (`pfx`) or over
HTTP. A fast search is checked against simpler ones, bugs are planted by hand to test the checks, and most measured figures
are tied to saved results (not the Google Maps comparison or one-off checks).

**The map covers Gawler to Willunga, and out to Mount Barker.** The load test ran on all of it.

- **Load test:** 1,800 <!-- claim: results/load/climb.json /astar/middle/top --> requests a second on one MacBook Air with under 1% failing. 99 in 100 of the
  successful replies came within 10.0 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p99 --> ms, a figure known as the p99, in the middle of three runs ([range](MEASUREMENTS.md#step-5-the-load-test)).
- **Answers checked:** all 3,299,895 <!-- claim: results/load-report.json /replies/checked --> successful replies matched the answers from `pfx route`. They repeat
  1,000 pairs of places, and the expected answers use the same search code, so this catches faults under load and not faults
  in the search. For those, `pfx verify` checks A*'s routes against Dijkstra's, and some of them against a separate, simpler
  Dijkstra.
- **Limits:** the client shared the laptop, requests were evenly spaced and there was no real network ([details](#load-test)).

```mermaid
flowchart TB
    osm[OpenStreetMap roads] -->|prepare_data.py| edges[Road list]
    edges -->|pfx build-graph| file[(Graph file)]
    file --> search[Search: A* or Dijkstra]
    search --> http[HTTP service: pfx serve]
    http --> page[Map page]
    osm -->|prepare_map.py| page
    verify[pfx verify] -.->|checks the answers| search
    load[Load test] -.->|times and checks replies| http
```

## Try it in two minutes

This uses a small sample in the repo, the CBD and North Adelaide only, so there is no map to download. For all of
Greater Adelaide, see [Build the graph](#build-the-graph). You need Java 21 or newer and Maven, on macOS or Linux; the first
command also downloads the Java libraries.

```bash
git clone https://github.com/Agrim1305/route-engine.git
cd route-engine
./pfx build-graph --edges src/test/resources/fixture/cbd.edges.tsv --out target/cbd.graph
```

```text
built target/cbd.graph: 2226 nodes, 4826 edges, 228532 bytes
```

Check the fast search against the simpler ones:

```bash
./pfx verify --graph target/cbd.graph --golden src/test/resources/fixture/golden.json
```

```text
verify PASSED: 1000 random pairs and 100 along one edge, 0 differ; 150 checked by a separate Dijkstra, 0 differ; 6 golden routes, 0 off (to the ms: recorded on this graph file); A* examined 53% fewer nodes (median pair)
```

Start the service:

```bash
./pfx serve --graph target/cbd.graph
```

```text
{"time":"2026-12-28T03:09:27.913165Z","level":"info","event":"start","host":"127.0.0.1","port":8080,"threads":4,"queue":16,"graph":"target/cbd.graph","graphSha256":"b42b0936c91c358c518c324bfa8f4635930070b563c92159c5079d8f4ad596d1","public":null,"nodes":2226,"edges":4826}
```

In a second terminal, ask for the drive from Victoria Square to North Adelaide:

```bash
curl 'http://127.0.0.1:8080/route?from=-34.9285,138.6007&to=-34.906,138.594'
```

```json
{"algorithm":"astar","millis":220137,"seconds":220.137,"meters":2961.209332218171,"nodesExamined":616,"fromSnapped":[-34.9285241,138.600704],"fromSnappedMeters":2.704498691507697,"toSnapped":[-34.9061749,138.5943764],"toSnappedMeters":39.450717311021194}
```

That is 220 seconds of driving, 3.0 km. Ctrl-C stops the service.

## Three decisions worth reading

- **[A straight line through the Earth](DECISIONS.md#17-as-estimate-is-the-chord)** guides the search. It never overestimates,
  so the route stays the fastest, and it needs no trigonometry while searching.
- **[Proving the checks work](DECISIONS.md#13-proving-the-checks-work):** `pfx planted-bugs` breaks a copy of the code on purpose, and the
  tests must fail.
- **[Timing from when a request was due](DECISIONS.md#32-the-client),** not when it was sent, so a slow server cannot hide its own delays.

Everything else is in [DECISIONS.md](DECISIONS.md), [MEASUREMENTS.md](MEASUREMENTS.md) and [FAILURES.md](FAILURES.md).

## Build the graph

This downloads the roads of all Greater Adelaide and builds the full graph.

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
{"algorithm":"astar","millis":440870,"seconds":440.87,"meters":6767.577575506357,"nodesExamined":2876,"fromSnapped":[-34.9285241,138.600704],"fromSnappedMeters":0.5837996848283754,"toSnapped":[-34.9394309,138.5345296],"toSnappedMeters":0.10651075389640709}
```

`millis` and `seconds` are the driving time. Add `&algorithm=dijkstra` to change the search, or `&path=true` for
the points along the way. `nodesExamined` is how many junctions the search looked at. `/health` says it is up and `/metrics` has
counts for Prometheus. Started like this there is no login, HTTPS or limit per client, so do not put it on the internet as it is.
`--public` adds limits, but still no HTTPS ([below](#open-the-map)). The design is in
[DECISIONS.md](DECISIONS.md), entries 23 to 31.

## Open the map

The map runs on your own computer; it is not online. What is ready for that, and the steps left, are in [docs/GO-LIVE.md](docs/GO-LIVE.md). It needs the full graph from [Build the graph](#build-the-graph). Start the service for the page:

```bash
./pfx serve --public http://localhost:8000
```

In a second terminal, serve the page:

```bash
python3 -m http.server 8000 --bind 127.0.0.1 --directory web
```

Then open <http://localhost:8000>. It shows a saved example. For a live route, search for a suburb, street or landmark, click the map, or drag
an end; "Follow the drive" plays it. Drag, scroll or pinch to move and zoom, or use the arrow keys, + and -, and Enter to pick the middle.

`--public` answers only the page at that address. Coordinates travel in the body of a POST, so they are not in any address that gets logged;
`/metrics` is closed; and there are limits: 10 requests at once and then 1 a second for each visitor, 16 and then 5 a second for everyone
together, and 1,500 a day. The page makes two for each route. The design is in [DECISIONS.md](DECISIONS.md), entries 39 to 63.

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

The map page has its own tests, which need Node 22 or newer, Chrome, and the program built by any `./pfx` command:

```bash
node --test --test-timeout=90000 "src/test/web/*.test.mjs"
```

The scripts for putting it online have tests too, which need Docker. They use a stand-in for Google:

```bash
node --test --test-timeout=90000 src/test/go-live/scripts.test.mjs
```

## Load test

On one MacBook Air (M4) and the full Greater Adelaide graph, `/route` with A* answered 1,800 <!-- claim: results/load/climb.json /astar/middle/top --> requests a second with under 1% failing, and Dijkstra
1,200<!-- claim: results/load/climb.json /dijkstra/middle/top -->. Three runs each, in steps of 200 a second:

| At the top rate | A\* | Dijkstra |
|---|---|---|
| p50, middle run | 2.9 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p50 --> ms | 3.2 <!-- claim: results/load/climb.json /dijkstra/middle/latencyMillis/p50 --> ms |
| p95, middle run | 7.4 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p95 --> ms | 5.8 <!-- claim: results/load/climb.json /dijkstra/middle/latencyMillis/p95 --> ms |
| p99, middle run | 10.0 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p99 --> ms | 6.8 <!-- claim: results/load/climb.json /dijkstra/middle/latencyMillis/p99 --> ms |

The two columns are at different rates, so they do not compare the algorithms. At the same 1,200 a second, p99 was
5.3 <!-- claim: results/load-report.json /passedByAllRuns/1200/astar/p99/middle --> ms with A* and 6.8 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p99/middle --> ms with Dijkstra; at 1,000 and below, Dijkstra's was slightly lower.

All 3,299,895 <!-- claim: results/load-report.json /replies/checked --> replies checked matched `pfx route`. They repeat 1,000 pairs of places, and the
expected answers use the same search code. **Limits:** the client ran on the same laptop, requests were
evenly spaced and there was no real network, so this is not what a server would do under real traffic. A*'s p99 ranged from
8.1 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/lowest --> to 11.2 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/highest --> ms in these runs and was about 6 <!-- claim: results/load-report.json /topRateWithQueue16/p99/middle --> ms in shorter ones at the same rate; heat may be the reason, but that
was not shown. One of Dijkstra's three runs was ended by the client. Details are in
[MEASUREMENTS.md](MEASUREMENTS.md), step 5.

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
before the main measurements, ran the final search-time benchmarks, ran the load
test and predicted its results, and reviewed the pull requests. Tests, planted bugs and a separate reference router check the
results.

## Licence

The code is under the [MIT licence](LICENSE). The map data and anything built from it are not: see below.

## Map data

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under
the [Open Database Licence (ODbL) 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Graphs built
from it, including the test extract in `src/test/resources/fixture/` and the map page's roads, water, parks and names in `web/`, are
derived databases under the same licence. The page's font is [Overpass](https://github.com/RedHatOfficial/Overpass), under the
[SIL Open Font License](web/overpass-licence.txt), and its icons are [Phosphor](https://phosphoricons.com)'s, under the [MIT licence](web/phosphor-licence.txt).
