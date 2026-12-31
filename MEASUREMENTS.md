# Measurements

For every measurement: the prediction (written down first), the result, and what was surprising.

Most results come from `pfx` commands in this repo and are saved as JSON under `results/`, together with
the command, machine, JDK, power source, load average, date and commit. These were made in other ways, and
their files hold only part of that:

- **Throwaway scripts, not kept in the repo:** `map-page-design.json`, the drawing and compression times in
  `map-page-build.json`, the drawing times in `map-dark.json`, the download and drawing figures in
  `map-redesign.json`, and `planted-bugs-map-redesign.json`.
- **Other scripts and tests in the repo:** `container.json`, `road-names.json` and `nodelay-check.json`.
- **Worked out from saved runs by scripts in the repo:** `isolated/summary.json`, `load-report.json` and the
  summary of each part in `load/`. The runs behind them have the full details.
- **Calculated, not measured:** `go-live-costs.json`, and the costs in `map-page-design.json`.
- **No saved file:** the Google Maps figures, typed in by hand, and one-off checks, which say so where they appear.

A figure followed by a `claim:`
comment (hidden when rendered) is checked against that JSON by `ClaimsTest` at the precision shown.
Predictions are not checked. MB means 1,000,000 bytes.

Commits were re-authored once, before the first push, to remove a personal email. Result files keep
the hash they ran on; [results/commit-map.tsv](results/commit-map.tsv) gives the matching commit,
which has the identical tree.

## Step 1: graph size and load

### Prediction

Agrim, 2026-12-17, blind: committed before any road data was requested (the first commit, `d9bc106`).

| Measure | Chains merged | Every shape point kept |
|---|---|---|
| Nodes after cleanup | ~90,000 | ~400,000 |
| Directed edges | ~250,000 | ~900,000 |
| Graph file size | ~8 MB | ~12 MB |
| Load time, excluding JVM start-up | ~0.3 s (one figure given) | |
| Heap used | ~60 MB (one figure given) | |

### Result

- **When and where:** 2026-12-17, commit `6815f75`. Apple M4 (4 performance + 6 efficiency cores),
  16 GiB, macOS 27.0.1. Temurin 25.0.4.1, default G1 collector, 4 GiB maximum heap.
- **Conditions:** on AC power. **Other apps were not closed**, including the Claude desktop app
  running the session.
- **Method:** load time and heap come from 10 fresh JVMs per graph, the graphs interleaved, the
  file already in the OS page cache. Nothing is random, so there is no seed. Load time runs from
  opening the file to a validated graph. Heap is the whole JVM's live heap after loading.

```bash
python3 -I scripts/prepare_data.py
./pfx build-graph --report results/graph-build.json
./pfx build-graph --no-merge --out data/adelaide-unmerged.graph --report results/graph-build-unmerged.json
printf 'route-engine-edges 1\nnodes 0\nedges 0\n' > data/empty.edges.tsv
./pfx build-graph --edges data/empty.edges.tsv --out data/empty.graph
./pfx graph-stats --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph --graph empty=data/empty.graph --runs 10 --out results/graph-stats.json
```

| Measure | Merged: predicted | Merged: measured | Unmerged: predicted | Unmerged: measured |
|---|---|---|---|---|
| Nodes | ~90,000 | 72,219 <!-- claim: results/graph-stats.json /graphs/merged/nodes --> | ~400,000 | 389,121 <!-- claim: results/graph-stats.json /graphs/unmerged/nodes --> |
| Directed edges | ~250,000 | 171,814 <!-- claim: results/graph-stats.json /graphs/merged/edges --> | ~900,000 | 722,210 <!-- claim: results/graph-stats.json /graphs/unmerged/edges --> |
| Graph file | ~8 MB | 7.3 MB <!-- claim: results/graph-stats.json /graphs/merged/fileBytes /1e6 --> | ~12 MB | 10.4 MB <!-- claim: results/graph-stats.json /graphs/unmerged/fileBytes /1e6 --> |
| Load time, median of 10 | ~0.3 s | 36.6 ms <!-- claim: results/graph-stats.json /graphs/merged/loadMillis/median --> | ~0.3 s | 49.8 ms <!-- claim: results/graph-stats.json /graphs/unmerged/loadMillis/median --> |
| Load time, fastest of 10 | | 35.9 ms <!-- claim: results/graph-stats.json /graphs/merged/loadMillis/min --> | | 48.4 ms <!-- claim: results/graph-stats.json /graphs/unmerged/loadMillis/min --> |
| Load time, slowest of 10 | | 84.0 ms <!-- claim: results/graph-stats.json /graphs/merged/loadMillis/max --> | | 57.7 ms <!-- claim: results/graph-stats.json /graphs/unmerged/loadMillis/max --> |
| Live heap after load, median | ~60 MB | 13.6 MB <!-- claim: results/graph-stats.json /graphs/merged/heapBytes/median /1e6 --> | ~60 MB | 16.9 MB <!-- claim: results/graph-stats.json /graphs/unmerged/heapBytes/median /1e6 --> |

### The data behind it

OpenStreetMap as of 2026-12-17T00:00:00Z, fetched as one tile of
57.1 MB <!-- claim: results/graph-build.json /dataPrep/tiles/0/bytes /1e6 --> (its SHA-256 is in
`results/graph-build.json`).

| | |
|---|---|
| Points before cleanup | 390,146 <!-- claim: results/graph-build.json /dataPrep/nodes --> |
| Directed road segments before cleanup | 723,772 <!-- claim: results/graph-build.json /dataPrep/directedSegments --> |
| Points dropped (not in the connected part) | 1,025 <!-- claim: results/graph-build.json /droppedNodes --> |
| Segments dropped | 1,562 <!-- claim: results/graph-build.json /droppedSegments --> |
| Roads dropped as closed to cars | 157 <!-- claim: results/graph-build.json /dataPrep/waysDroppedNoCarAccess --> |
| Shape points kept as geometry in the merged graph | 550,396 <!-- claim: results/graph-stats.json /graphs/merged/shapePoints --> |
| Fastest speed in the graph | 110 km/h <!-- claim: results/graph-build.json /maxSpeedKmh --> |

### Surprises

1. **Load time and heap came in far under the prediction.** Likely reason (not profiled): loading is
   bulk copies of `int` arrays from a memory-mapped file, with no parsing and no object per node or
   edge. The heap figure does not yet include the snapping index or anything a search needs (step 2).
2. **Unmerged node count was close; edges and the merged graph came in lower than predicted.**
3. **Merging removes most nodes but shrinks the file much less**, because every shape point's
   coordinates are still needed to draw the route.
4. **The heap is bigger than the file, for two reasons.** First, the JVM itself holds
   2.2 MB <!-- claim: results/graph-stats.json /graphs/empty/heapBytes/median /1e6 --> with an empty
   graph loaded. The rest is how G1 stores large arrays: an array over half a region gets whole regions
   to itself, and the space left over is wasted. Tested by changing only the region size, to 32 MB, so
   that no array is that large: live heap drops to
   9.6 MB <!-- claim: results/graph-stats-g1-32m.json /graphs/merged/heapBytes/median /1e6 --> merged and
   12.7 MB <!-- claim: results/graph-stats-g1-32m.json /graphs/unmerged/heapBytes/median /1e6 --> unmerged,
   which is each file plus about what the empty graph uses. The command is the `graph-stats` one above
   with `JDK_JAVA_OPTIONS=-XX:G1HeapRegionSize=32m` set and its own `--out`.
5. **About half of all road segments have no usable `maxspeed`:**
   361,576 <!-- claim: results/graph-build.json /dataPrep/directedSegmentsDefaultSpeed --> of
   723,772 <!-- claim: results/graph-build.json /dataPrep/directedSegments -->. Travel times lean
   heavily on the class defaults in DECISIONS.md.
6. **The first two explanations of an odd heap reading were wrong** (FAILURES.md, entry 3). The
   SerialGC difference is still unexplained.

### Do the checks catch anything?

`./pfx planted-bugs` breaks a throwaway copy of the project on purpose, once per bug in
`planted-bugs.json`, and requires the named test to fail (and to pass without the bug). Caught:
4 <!-- claim: results/planted-bugs.json /caught --> of
4 <!-- claim: results/planted-bugs.json /planted -->: two chain-merging mistakes, a backwards
`oneway=-1`, and a wrong figure in this file. Run 2026-12-17 on commit `2fa0efb`.

### Not measured or not verified, at the end of step 1

- Query time, merged against unmerged (measured in step 2).
- That downloading again with the same date gives an identical file.
- That another machine builds a byte-identical graph.
- Running on a Java 21 JVM (CI has done so since the first push).
- Splitting into tiles against the real Overpass server (only against the test's local one).

The figures above are for graph file version 1. Step 2 changed the format; current sizes are below.

## Step 2: query time

### Prediction

Agrim, 2026-12-17, blind: committed before any router was written. Median time for a route between a
typical random pair of points.

| Algorithm | Chains merged | Every shape point kept |
|---|---|---|
| Dijkstra | ~10 ms | ~50 ms |
| A* | ~5 ms | ~25 ms |

Reasoning, in Agrim's words: "A* will save much less than on Pathfinder's walking graph, because the
estimate divides by the fastest speed (110 km/h) while most roads are 50 to 60 km/h, so it's a weak
guess."

### Result

- **When and where:** 2026-12-17, commit `90a935a`, same Mac and JDK as step 1.
- **Conditions:** on AC power. Other apps were not closed. The load average is in each JSON file and
  was higher than in step 1.
- **Method:** 1,000 <!-- claim: results/query-time.json /pairs --> random pairs of junctions (seed 1), the same places on both graphs,
  after 200 <!-- claim: results/query-time.json /warmupPairs --> untimed warm-up pairs, timed 3 <!-- claim: results/query-time.json /rounds --> times over in one JVM with the order rotated. A time
  covers one search and building its path, not snapping. Pairs where the two graphs gave different
  travel times: 0 <!-- claim: results/query-time.json /pairsWhereGraphsDisagree -->.
- The typical pair is 23.3 <!-- claim: results/query-time.json /typicalRoute/medianMinutes --> minutes and 26.5 km <!-- claim: results/query-time.json /typicalRoute/medianKilometers --> apart (medians).

```bash
./pfx build-graph --report results/graph-build-v2.json
./pfx build-graph --no-merge --out data/adelaide-unmerged.graph --report results/graph-build-unmerged-v2.json
./pfx graph-stats --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph --graph empty=data/empty.graph --runs 10 --out results/graph-stats-v2.json
./pfx query-bench --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph --pairs 1000 --warmup 200 --rounds 3 --seed 1 --out results/query-time.json
./pfx route --file golden/spot-check.json --out results/spot-check.json
```

| Median time | Merged: predicted | Merged: measured | Unmerged: predicted | Unmerged: measured |
|---|---|---|---|---|
| Dijkstra | ~10 ms | 2.8 ms <!-- claim: results/query-time.json /graphs/merged/dijkstra/medianMillis --> | ~50 ms | 12.5 ms <!-- claim: results/query-time.json /graphs/unmerged/dijkstra/medianMillis --> |
| A* | ~5 ms | 1.8 ms <!-- claim: results/query-time.json /graphs/merged/astar/medianMillis --> | ~25 ms | 8.4 ms <!-- claim: results/query-time.json /graphs/unmerged/astar/medianMillis --> |

### Merged against unmerged

| Measure | Chains merged | Every shape point kept |
|---|---|---|
| Nodes | 72,219 <!-- claim: results/graph-stats-v2.json /graphs/merged/nodes --> | 389,121 <!-- claim: results/graph-stats-v2.json /graphs/unmerged/nodes --> |
| Directed edges | 171,814 <!-- claim: results/graph-stats-v2.json /graphs/merged/edges --> | 722,210 <!-- claim: results/graph-stats-v2.json /graphs/unmerged/edges --> |
| Graph file | 9.5 MB <!-- claim: results/graph-stats-v2.json /graphs/merged/fileBytes /1e6 --> | 10.4 MB <!-- claim: results/graph-stats-v2.json /graphs/unmerged/fileBytes /1e6 --> |
| Load time, median of 10 | 46.8 ms <!-- claim: results/graph-stats-v2.json /graphs/merged/loadMillis/median --> | 48.5 ms <!-- claim: results/graph-stats-v2.json /graphs/unmerged/loadMillis/median --> |
| Live heap after load, median | 17.8 MB <!-- claim: results/graph-stats-v2.json /graphs/merged/heapBytes/median /1e6 --> | 17.0 MB <!-- claim: results/graph-stats-v2.json /graphs/unmerged/heapBytes/median /1e6 --> |
| Dijkstra, 95th percentile | 5.2 ms <!-- claim: results/query-time.json /graphs/merged/dijkstra/p95Millis --> | 24.7 ms <!-- claim: results/query-time.json /graphs/unmerged/dijkstra/p95Millis --> |
| A*, 95th percentile | 5.3 ms <!-- claim: results/query-time.json /graphs/merged/astar/p95Millis --> | 26.4 ms <!-- claim: results/query-time.json /graphs/unmerged/astar/p95Millis --> |
| Smallest margin of the A* estimate below an edge's cost | 1 ms <!-- claim: results/query-time.json /graphs/merged/estimate/smallestMarginMillis --> | 0 ms <!-- claim: results/query-time.json /graphs/unmerged/estimate/smallestMarginMillis --> |
| Edges at that margin | 22 <!-- claim: results/query-time.json /graphs/merged/estimate/edgesAtSmallestMargin --> | 2 <!-- claim: results/query-time.json /graphs/unmerged/estimate/edgesAtSmallestMargin --> |
| Edges checked | 171,814 <!-- claim: results/query-time.json /graphs/merged/estimate/edgesChecked --> | 722,210 <!-- claim: results/query-time.json /graphs/unmerged/estimate/edgesChecked --> |

The estimate never exceeded an edge's true cost.

Why routes can start mid-road: if they could only start at junctions, 5,112 <!-- claim: results/query-time.json /graphs/merged/junctionOnlySnapping/moreThan1kmFromAnyNode --> of the
316,902 <!-- claim: results/query-time.json /graphs/merged/junctionOnlySnapping/distinctShapePoints --> points that merging folds into edges would be refused (over the 1 km snapping limit from
any junction), and 70,332 <!-- claim: results/query-time.json /graphs/merged/junctionOnlySnapping/moreThan100mFromAnyNode --> would start more than 100 m away. No prediction was asked for.

The merge decision was made on an earlier run, before routes could start mid-road (commit
`db03cbc`). It showed the same gap in search time.

### Surprises

1. **All four medians came in several times under the prediction.**
2. **A* saved less than predicted.** It was predicted to take half of Dijkstra's time on a typical
   pair and takes more than half on both graphs.
3. **At the 95th percentile A* is slower than Dijkstra on both graphs.** Not explained yet. Left for
   profiling (step 6), so that the prediction for that step stays blind. (Step 3: the chord closed this
   gap at the 95th percentile. On A*'s own slowest pairs it is still not clearly faster.)
4. **Merging no longer loads faster or uses less memory.** Storing times along each merged edge made
   the merged file bigger; it now loads about as fast as the unmerged one and holds more heap. Why the
   load time rose was not tested. Faster searching is what merging still buys.
5. These times hint at how much less work A* does than Dijkstra, which is a step 3 prediction, so that
   one is no longer fully blind. Node counts have not been looked at.

### Spot check against Google Maps (by hand)

Our times assume every road is driven at its speed limit or class default, with no traffic, traffic
lights or turn delays. The Google columns are Agrim's, typed in by hand: departure set to 2:00 am on
a weekday, checked 17 December 2026. No command produces them, so no check covers them or the ratios.
**Google was given place names, not coordinates** ("Noarlunga Railway Station" for the second route),
so its trips start and end where it chose, not exactly where ours do.

| Route | From | To | Our time | Our distance | Google typically | Google distance | Google time ÷ ours | Link |
|---|---|---|---|---|---|---|---|---|
| Victoria Square to Adelaide Airport | -34.92852,138.60070 | -34.93943,138.53453 | 7.3 min <!-- claim: results/spot-check.json /routes/0/seconds /60 --> | 6.8 km <!-- claim: results/spot-check.json /routes/0/meters /1000 --> | 10 min | 5.7 km | 1.36 | [open](https://www.google.com/maps/dir/?api=1&origin=-34.92852,138.60070&destination=-34.93943,138.53453&travelmode=driving) |
| Elizabeth to Noarlunga Centre | -34.71683,138.66885 | -35.13885,138.49693 | 45.8 min <!-- claim: results/spot-check.json /routes/1/seconds /60 --> | 55.4 km <!-- claim: results/spot-check.json /routes/1/meters /1000 --> | 50 min to 1 hr, via M2 | 55.6 km | 1.09 to 1.31 | [open](https://www.google.com/maps/dir/?api=1&origin=-34.71683,138.66885&destination=-35.13885,138.49693&travelmode=driving) |
| Victoria Square to Mount Barker | -34.92852,138.60070 | -35.06661,138.85882 | 22.5 min <!-- claim: results/spot-check.json /routes/2/seconds /60 --> | 32.5 km <!-- claim: results/spot-check.json /routes/2/meters /1000 --> | 30 to 45 min, via M1 | 34.7 km | 1.33 to 2.00 | [open](https://www.google.com/maps/dir/?api=1&origin=-34.92852,138.60070&destination=-35.06661,138.85882&travelmode=driving) |

From and To are the snapped points our routes ran between. The airport destination is 236 m <!-- claim: results/spot-check.json /routes/0/toSnappedMeters -->
from the coordinate asked for in `golden/spot-check.json`, the nearest road in the graph. The links
send our coordinates to Google, so they show a slightly different trip from the figures above.

**Observation, in Agrim's words** (three routes, one departure setting, checked once: not a finding):
"we are about 8% faster than Google's best case on the mostly-motorway route and 27 to 33% faster on
the city routes, consistent with our model ignoring traffic lights, turns and acceleration."

Notes:

- The percentages use two definitions. As 1 − ours ÷ Google's low end they are 8% to Noarlunga, 25% to
  Mount Barker and 27% to the airport. The 33% is Google ÷ ours − 1 for Mount Barker.
- On our own paths the motorway-heavy route is Mount Barker (mostly South Eastern Freeway); ours to
  Noarlunga runs mostly on Main North Road and South Road. "Mostly motorway" may fit Google's route to
  Noarlunga, which went via M2, so the two probably did not drive the same roads.
- Google's Mount Barker route is 2.2 km longer than ours, so that may not be the same trip either.
- Google was probably routing to the airport terminal. Our time to the terminal (below) is 34% under
  its 10 minutes.

(The road names are from a one-off look at our paths whose output was not saved.)

**The airport route is longer than Google's: 6.8 km against 5.7 km.** Our endpoint is not the
terminal. The coordinate we asked for is a few hundred metres from the terminal building, and the
roads closest to it are car park, forecourt and airside roads tagged `highway=service`, which the
graph leaves out (DECISIONS.md, entry 4). It therefore snaps to a point on the other side, which
our route reaches by driving well past the turn into the airport and along the one-way Western Link
Road. Routed to the terminal building instead
(`pfx route --file golden/airport-terminal.json --out results/spot-check-airport.json`; the point is
the centre of OpenStreetMap's terminal outline, read from its live API on 17 December 2026, not from
the pinned snapshot), ours is
6.1 km <!-- claim: results/spot-check-airport.json /routes/0/meters /1000 --> and
6.6 min <!-- claim: results/spot-check-airport.json /routes/0/seconds /60 -->. The remaining 0.4 km
is not explained: we do not know where Google's route ended.

### Do the checks catch anything?

`./pfx planted-bugs --out results/planted-bugs-step2.json`, run on commit `4de0a11`. Caught:
9 <!-- claim: results/planted-bugs-step2.json /caught --> of
9 <!-- claim: results/planted-bugs-step2.json /planted -->. The five new ones: an A* estimate that
can exceed the true time, a mid-road start that ignores the part already driven, a search that stops
at the first way found to the goal, two-way roads joined only one way, and snapping that takes the
first point found.

## Step 3: correctness and search work

### Prediction

Agrim, 2026-12-17, committed before mismatches or nodes examined had been looked at. Not fully blind
on the second: the step 2 query times hint at it.

| Measure | Predicted |
|---|---|
| Pairs, of 1,000, where A* and Dijkstra give different travel times | 0 |
| Fewer nodes A* examines than Dijkstra | about 40% |

Reasoning, in Agrim's words: for the first, "the estimate is admissible and weights are whole ms, so
any mismatch is a bug"; for the second, "timings suggest the savings are small".

No prediction was given for why A* is slower on the slowest routes. Working hypothesis (not one of
Agrim's predictions), written before measuring: most of the extra cost is the estimate's arithmetic (a `StrictMath` haversine for every
node the search reaches), and on A*'s slowest routes it reaches nearly as many nodes as Dijkstra, so
it pays that cost and saves little.

### Result: A* against Dijkstra

`pfx verify --out results/verify.json`: seed 1, 1,000 <!-- claim: results/verify.json /pairs --> pairs of road
points (mid-road included), 20 <!-- claim: results/verify.json /golden/routes --> golden routes, commit and
machine as stamped in the file.

| Measure | Predicted | Result |
|---|---|---|
| Pairs where the travel times differ | 0 | 0 <!-- claim: results/verify.json /mismatches --> |
| Fewer nodes A* examines, median pair | about 40% | 47.8% <!-- claim: results/verify.json /work/medianFewerNodesPercent --> |
| Fewer nodes A* examines, all pairs added up | about 40% | 41.8% <!-- claim: results/verify.json /work/totalFewerNodesPercent --> |

Golden routes off by more than the tolerance: 0 <!-- claim: results/verify.json /golden/failed -->.
Nodes examined a second time by either search: 0 <!-- claim: results/verify.json /work/reopened -->.

The two "fewer nodes" figures answer different questions, and the prediction did not say which, so
both are shown. On the median pair A* skipped more than predicted. The total is lower because the biggest
searches skip a smaller share of their nodes (part 4 below).

### Why A* is slower on the slowest routes

Asked for by Agrim after step 2. Evidence first; production search code has not been changed.

**How.** `./pfx astar-study --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph
--out results/astar-study-N.json`, three separate runs at one commit. It studies the merged graph, on the
same 1,000 junction pairs as `query-bench`; each pair is timed 10 times per variant and the median
used. Variants are interleaved pair by pair. Conditions: plugged in, other apps open, iCloud Drive
syncing the folder; load average is stamped in each file.

| Variant | What it isolates |
|---|---|
| Dijkstra, A* | the two as shipped |
| Dijkstra computing | computes A*'s estimate and ignores it: the cost of the arithmetic |
| A* supplied | A* reading estimates computed before the clock starts: A* without the arithmetic |
| A* chord | candidate: straight line through the Earth from stored x, y, z. No trigonometry per node |

**1. The gap is real.** Milliseconds:

| | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| 95th percentile of all pairs, Dijkstra | 4.79 <!-- claim: results/astar-study-1.json /groups/all/p95Millis/dijkstra --> | 4.84 <!-- claim: results/astar-study-2.json /groups/all/p95Millis/dijkstra --> | 4.89 <!-- claim: results/astar-study-3.json /groups/all/p95Millis/dijkstra --> |
| 95th percentile of all pairs, A* | 5.21 <!-- claim: results/astar-study-1.json /groups/all/p95Millis/astar --> | 5.21 <!-- claim: results/astar-study-2.json /groups/all/p95Millis/astar --> | 5.30 <!-- claim: results/astar-study-3.json /groups/all/p95Millis/astar --> |
| A*'s slowest 50 pairs, median, Dijkstra | 4.77 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianMillis/dijkstra --> | 4.81 <!-- claim: results/astar-study-2.json /groups/astarSlowest/medianMillis/dijkstra --> | 4.84 <!-- claim: results/astar-study-3.json /groups/astarSlowest/medianMillis/dijkstra --> |
| A*'s slowest 50 pairs, median, A* | 5.64 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianMillis/astar --> | 5.69 <!-- claim: results/astar-study-2.json /groups/astarSlowest/medianMillis/astar --> | 5.77 <!-- claim: results/astar-study-3.json /groups/astarSlowest/medianMillis/astar --> |
| Dijkstra's slowest 50 pairs, median, Dijkstra | 4.87 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianMillis/dijkstra --> | 4.94 <!-- claim: results/astar-study-2.json /groups/dijkstraSlowest/medianMillis/dijkstra --> | 4.96 <!-- claim: results/astar-study-3.json /groups/dijkstraSlowest/medianMillis/dijkstra --> |
| Dijkstra's slowest 50 pairs, median, A* | 4.84 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianMillis/astar --> | 4.90 <!-- claim: results/astar-study-2.json /groups/dijkstraSlowest/medianMillis/astar --> | 4.97 <!-- claim: results/astar-study-3.json /groups/dijkstraSlowest/medianMillis/astar --> |
| Pairs of 1,000 where A* is slower | 217 <!-- claim: results/astar-study-1.json /groups/all/pairsWhereAstarSlower --> | 211 <!-- claim: results/astar-study-2.json /groups/all/pairsWhereAstarSlower --> | 219 <!-- claim: results/astar-study-3.json /groups/all/pairsWhereAstarSlower --> |

Step 2 compared the 95th percentiles of two separate lists of times. Pair by pair: on A*'s own slowest
5% it loses on 50 <!-- claim: results/astar-study-1.json /groups/astarSlowest/pairsWhereAstarSlower --> of 50; on Dijkstra's slowest 5% the two are level. It is also not only a
tail effect.

**2. The estimate never causes extra work.** Pairs where A* examined more nodes than Dijkstra: 0 <!-- claim: results/astar-study-1.json /pairsWhereAstarExaminedMore -->.
So "misleading" can only mean that it saves little.

**3. A* costs more per node.** Nanoseconds per node examined:

| | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Dijkstra | 70 <!-- claim: results/astar-study-1.json /groups/all/nanosPerNodeExamined/dijkstra --> | 70 <!-- claim: results/astar-study-2.json /groups/all/nanosPerNodeExamined/dijkstra --> | 71 <!-- claim: results/astar-study-3.json /groups/all/nanosPerNodeExamined/dijkstra --> |
| A* | 101 <!-- claim: results/astar-study-1.json /groups/all/nanosPerNodeExamined/astar --> | 101 <!-- claim: results/astar-study-2.json /groups/all/nanosPerNodeExamined/astar --> | 103 <!-- claim: results/astar-study-3.json /groups/all/nanosPerNodeExamined/astar --> |
| Dijkstra computing | 97 <!-- claim: results/astar-study-1.json /groups/all/nanosPerNodeExamined/dijkstraComputing --> | 97 <!-- claim: results/astar-study-2.json /groups/all/nanosPerNodeExamined/dijkstraComputing --> | 99 <!-- claim: results/astar-study-3.json /groups/all/nanosPerNodeExamined/dijkstraComputing --> |
| A* supplied | 76 <!-- claim: results/astar-study-1.json /groups/all/nanosPerNodeExamined/astarSupplied --> | 77 <!-- claim: results/astar-study-2.json /groups/all/nanosPerNodeExamined/astarSupplied --> | 79 <!-- claim: results/astar-study-3.json /groups/all/nanosPerNodeExamined/astarSupplied --> |
| A* chord | 85 <!-- claim: results/astar-study-1.json /groups/all/nanosPerNodeExamined/astarChord --> | 86 <!-- claim: results/astar-study-2.json /groups/all/nanosPerNodeExamined/astarChord --> | 88 <!-- claim: results/astar-study-3.json /groups/all/nanosPerNodeExamined/astarChord --> |

Removing the arithmetic from A* takes most of the difference away, and adding it to Dijkstra creates
it. The estimate is computed once per node reached, not once per push: A* reached 21,421 <!-- claim: results/astar-study-1.json /groups/all/meanNodesReached/astar --> nodes on an
average pair and examined 21,128 <!-- claim: results/astar-study-1.json /groups/all/meanNodesExamined/astar -->.

**4. On the slow routes it saves too few nodes to pay for that.** Run 1:

| | Typical pairs | A*'s slowest 50 | Dijkstra's slowest 50 |
|---|---|---|---|
| Nodes examined, Dijkstra (mean) | 37,446 <!-- claim: results/astar-study-1.json /groups/typical/meanNodesExamined/dijkstra --> | 67,783 <!-- claim: results/astar-study-1.json /groups/astarSlowest/meanNodesExamined/dijkstra --> | 70,312 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/meanNodesExamined/dijkstra --> |
| Nodes examined, A* (mean) | 19,247 <!-- claim: results/astar-study-1.json /groups/typical/meanNodesExamined/astar --> | 57,600 <!-- claim: results/astar-study-1.json /groups/astarSlowest/meanNodesExamined/astar --> | 49,720 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/meanNodesExamined/astar --> |
| Fewer nodes with A*, percent (median) | 49.2 <!-- claim: results/astar-study-1.json /groups/typical/medianFewerNodesPercent --> | 13.7 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianFewerNodesPercent --> | 30.0 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianFewerNodesPercent --> |
| Estimate at the start, as a share of the true time | 0.49 <!-- claim: results/astar-study-1.json /groups/typical/medianEstimateShareOfTrueTime --> | 0.54 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianEstimateShareOfTrueTime --> | 0.54 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianEstimateShareOfTrueTime --> |
| Route length over straight-line distance | 1.22 <!-- claim: results/astar-study-1.json /groups/typical/medianRouteLengthOverStraightLine --> | 1.27 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianRouteLengthOverStraightLine --> | 1.30 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianRouteLengthOverStraightLine --> |
| Average route speed over the graph's top speed | 0.61 <!-- claim: results/astar-study-1.json /groups/typical/medianSpeedShareOfTopSpeed --> | 0.69 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianSpeedShareOfTopSpeed --> | 0.70 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianSpeedShareOfTopSpeed --> |

Typical means the middle tenth by Dijkstra's time. The slow routes are searches over most of the graph
(72,219 <!-- claim: results/graph-build-v2.json /nodes --> nodes in all). The estimate is weak everywhere, about half the true time, because routes average
well under top speed and are longer than the straight line. At the start it is **no weaker** on the
slow routes than on typical ones, so what about these routes makes A* save less was not found.

A*'s slowest 50 are picked by A*'s own time, which favours pairs where it saved little. Dijkstra's
slowest 50 are picked without looking at A*: searches as big, where it skips about 30 <!-- claim: results/astar-study-1.json /groups/dijkstraSlowest/medianFewerNodesPercent --> percent.

**5. What a profile shows.** `JDK_JAVA_OPTIONS="-XX:+UnlockDiagnosticVMOptions -XX:+DebugNonSafepoints
-XX:CompileCommand=dontinline,routeengine/route/SearchRouter.estimate"` with `--rounds 1
--profile-seconds 10`, on A*'s slowest 50 pairs. Timings in these files are not used. Percent of samples:

| Samples in | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Dijkstra: estimate | 0.2 <!-- claim: results/astar-profile-1.json /profile/dijkstra/percentByArea/estimate --> | 0.3 <!-- claim: results/astar-profile-2.json /profile/dijkstra/percentByArea/estimate --> | 0.3 <!-- claim: results/astar-profile-3.json /profile/dijkstra/percentByArea/estimate --> |
| Dijkstra: priority queue | 60.3 <!-- claim: results/astar-profile-1.json /profile/dijkstra/percentByArea/queue --> | 59.9 <!-- claim: results/astar-profile-2.json /profile/dijkstra/percentByArea/queue --> | 59.6 <!-- claim: results/astar-profile-3.json /profile/dijkstra/percentByArea/queue --> |
| Dijkstra: search loop | 38.5 <!-- claim: results/astar-profile-1.json /profile/dijkstra/percentByArea/searchLoop --> | 38.7 <!-- claim: results/astar-profile-2.json /profile/dijkstra/percentByArea/searchLoop --> | 38.9 <!-- claim: results/astar-profile-3.json /profile/dijkstra/percentByArea/searchLoop --> |
| A*: estimate | 11.1 <!-- claim: results/astar-profile-1.json /profile/astar/percentByArea/estimate --> | 10.3 <!-- claim: results/astar-profile-2.json /profile/astar/percentByArea/estimate --> | 10.7 <!-- claim: results/astar-profile-3.json /profile/astar/percentByArea/estimate --> |
| A*: priority queue | 57.7 <!-- claim: results/astar-profile-1.json /profile/astar/percentByArea/queue --> | 58.4 <!-- claim: results/astar-profile-2.json /profile/astar/percentByArea/queue --> | 57.5 <!-- claim: results/astar-profile-3.json /profile/astar/percentByArea/queue --> |
| A*: search loop | 30.5 <!-- claim: results/astar-profile-1.json /profile/astar/percentByArea/searchLoop --> | 30.6 <!-- claim: results/astar-profile-2.json /profile/astar/percentByArea/searchLoop --> | 31.1 <!-- claim: results/astar-profile-3.json /profile/astar/percentByArea/searchLoop --> |
| A* chord: estimate | 3.1 <!-- claim: results/astar-profile-1.json /profile/astarChord/percentByArea/estimate --> | 4.2 <!-- claim: results/astar-profile-2.json /profile/astarChord/percentByArea/estimate --> | 4.4 <!-- claim: results/astar-profile-3.json /profile/astarChord/percentByArea/estimate --> |
| A* chord: priority queue | 59.3 <!-- claim: results/astar-profile-1.json /profile/astarChord/percentByArea/queue --> | 59.0 <!-- claim: results/astar-profile-2.json /profile/astarChord/percentByArea/queue --> | 57.7 <!-- claim: results/astar-profile-3.json /profile/astarChord/percentByArea/queue --> |
| A* chord: search loop | 36.5 <!-- claim: results/astar-profile-1.json /profile/astarChord/percentByArea/searchLoop --> | 35.7 <!-- claim: results/astar-profile-2.json /profile/astarChord/percentByArea/searchLoop --> | 37.1 <!-- claim: results/astar-profile-3.json /profile/astarChord/percentByArea/searchLoop --> |

Dijkstra's near-zero estimate share is the check that samples are booked correctly (see FAILURES.md 9).
The profile puts less of A* in the estimate than the controls in part 3 imply. The controls are the better evidence: each
changes one thing and times the result. A* supplied does exactly the same queue operations as A* and
runs its whole search in less time per node than the profile leaves to A*'s queue and loop, so some of
the estimate's cost is evidently booked there. The priority queue is the largest cost in every variant.

**6. Candidate fix, measured before it was applied.** Milliseconds:

| | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| All pairs, median: Dijkstra | 2.63 <!-- claim: results/astar-study-1.json /groups/all/medianMillis/dijkstra --> | 2.66 <!-- claim: results/astar-study-2.json /groups/all/medianMillis/dijkstra --> | 2.67 <!-- claim: results/astar-study-3.json /groups/all/medianMillis/dijkstra --> |
| All pairs, median: A* | 1.74 <!-- claim: results/astar-study-1.json /groups/all/medianMillis/astar --> | 1.74 <!-- claim: results/astar-study-2.json /groups/all/medianMillis/astar --> | 1.78 <!-- claim: results/astar-study-3.json /groups/all/medianMillis/astar --> |
| All pairs, median: A* chord | 1.45 <!-- claim: results/astar-study-1.json /groups/all/medianMillis/astarChord --> | 1.48 <!-- claim: results/astar-study-2.json /groups/all/medianMillis/astarChord --> | 1.51 <!-- claim: results/astar-study-3.json /groups/all/medianMillis/astarChord --> |
| All pairs, median: A* supplied | 1.30 <!-- claim: results/astar-study-1.json /groups/all/medianMillis/astarSupplied --> | 1.32 <!-- claim: results/astar-study-2.json /groups/all/medianMillis/astarSupplied --> | 1.35 <!-- claim: results/astar-study-3.json /groups/all/medianMillis/astarSupplied --> |
| All pairs, 95th percentile: Dijkstra | 4.79 <!-- claim: results/astar-study-1.json /groups/all/p95Millis/dijkstra --> | 4.84 <!-- claim: results/astar-study-2.json /groups/all/p95Millis/dijkstra --> | 4.89 <!-- claim: results/astar-study-3.json /groups/all/p95Millis/dijkstra --> |
| All pairs, 95th percentile: A* | 5.21 <!-- claim: results/astar-study-1.json /groups/all/p95Millis/astar --> | 5.21 <!-- claim: results/astar-study-2.json /groups/all/p95Millis/astar --> | 5.30 <!-- claim: results/astar-study-3.json /groups/all/p95Millis/astar --> |
| All pairs, 95th percentile: A* chord | 4.42 <!-- claim: results/astar-study-1.json /groups/all/p95Millis/astarChord --> | 4.47 <!-- claim: results/astar-study-2.json /groups/all/p95Millis/astarChord --> | 4.58 <!-- claim: results/astar-study-3.json /groups/all/p95Millis/astarChord --> |
| All pairs, 95th percentile: A* supplied | 3.99 <!-- claim: results/astar-study-1.json /groups/all/p95Millis/astarSupplied --> | 4.02 <!-- claim: results/astar-study-2.json /groups/all/p95Millis/astarSupplied --> | 4.09 <!-- claim: results/astar-study-3.json /groups/all/p95Millis/astarSupplied --> |
| A*'s slowest 50, median: Dijkstra | 4.77 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianMillis/dijkstra --> | 4.81 <!-- claim: results/astar-study-2.json /groups/astarSlowest/medianMillis/dijkstra --> | 4.84 <!-- claim: results/astar-study-3.json /groups/astarSlowest/medianMillis/dijkstra --> |
| A*'s slowest 50, median: A* | 5.64 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianMillis/astar --> | 5.69 <!-- claim: results/astar-study-2.json /groups/astarSlowest/medianMillis/astar --> | 5.77 <!-- claim: results/astar-study-3.json /groups/astarSlowest/medianMillis/astar --> |
| A*'s slowest 50, median: A* chord | 4.74 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianMillis/astarChord --> | 4.87 <!-- claim: results/astar-study-2.json /groups/astarSlowest/medianMillis/astarChord --> | 4.98 <!-- claim: results/astar-study-3.json /groups/astarSlowest/medianMillis/astarChord --> |
| A*'s slowest 50, median: A* supplied | 4.28 <!-- claim: results/astar-study-1.json /groups/astarSlowest/medianMillis/astarSupplied --> | 4.35 <!-- claim: results/astar-study-2.json /groups/astarSlowest/medianMillis/astarSupplied --> | 4.42 <!-- claim: results/astar-study-3.json /groups/astarSlowest/medianMillis/astarSupplied --> |

- A chord is never longer than the arc it spans, so the chord estimate cannot exceed the true cost.
  Checked anyway on 171,814 <!-- claim: results/astar-study-1.json /chordEstimate/edgesChecked --> edges: the smallest margin is 1 <!-- claim: results/astar-study-1.json /chordEstimate/smallestMarginMillis --> ms, and pairs whose travel time differs
  from Dijkstra's number 0 <!-- claim: results/astar-study-1.json /pairsWhereTimesDiffer -->.
- It recovers most of the cost per node, not all: it still reads three more numbers per node and takes
  a square root.
- **It would not make A* clearly faster than Dijkstra on A*'s slowest routes, only about level.** Even
  free estimates of this strength (A* supplied) gain little there. Beating that needs a stronger
  estimate, such as landmarks, which is outside phase 1.

- An equirectangular form was not tried: it is only never too high with a correction that depends on
  latitude, while the chord needs no condition.

**Against the working hypothesis (not one of Agrim's predictions)**, written above before measuring: the arithmetic is most of the extra cost
per node, as supposed. On A*'s slowest routes it examines most of the nodes Dijkstra does, though not
"nearly as many".

Not studied: the unmerged graph.

### Planted bugs `pfx verify` must catch

`./pfx planted-bugs --out results/planted-bugs-step3.json`: 13 <!-- claim: results/planted-bugs-step3.json /planted --> bugs planted one at a time in a throwaway copy,
13 <!-- claim: results/planted-bugs-step3.json /caught --> caught. Four of them are judged by `pfx verify` on the small test graph; the file records which
check saw each.

| Planted bug | A* against Dijkstra | Golden routes |
|---|---|---|
| A* estimate can exceed the true time | caught | missed |
| Search stops at the first way found to the goal | caught | missed |
| A start part-way along a road ignores the part already driven | missed | caught |
| Every road costs a second more, in the loop both routers share | missed | caught |

Neither check is enough alone.

### The chord estimate, applied: before and after

#### Prediction

Agrim, 2026-12-17, committed before the runs below. The study above had already timed the chord on the
merged graph, so the prediction is for the graph with every shape point kept, which had not been timed
with it. It is informed by the study, not blind.

| Measure | Predicted |
|---|---|
| A* median query time, every shape point kept, with the chord (8.4 ms before) | ~7.1 ms |

Reasoning, in Agrim's words: "on the merged graph, the cheaper estimate cut A*'s median by about 15%
(1.75 ms down to 1.5 ms). The shape-point graph does the same estimate work per node, just over many
more nodes, so expect a similar 15% saving: 8.4 ms × 0.85 ≈ 7.1 ms. If it comes out much better or
worse than that, the difference is your next story."

#### Prediction for the rerun, one configuration to a process

Agrim, 2026-12-17, committed before the rerun. The question showed the shared-process runs' direct
figures (19 to 23% merged, 25 to 28% every shape point), so it was not blind. Testing the script had
also timed 20 pairs on battery before the question was asked; those figures were not put in it, and are
not results. "Old estimate" here is the great-circle estimate in the current build, not the earlier
build that the shared-process "before" runs used.

| A* median query time, chord against the old estimate, each alone in its process | Predicted |
|---|---|
| Merged graph | ~14% faster |
| Every shape point kept | ~19% faster |

#### Result

- **When and where:** 2026-12-17, commit `baedfd9`; the Mac, JDK, graph files, seed and 1,000 pairs as
  step 2.
- **Conditions:** on mains power with Low Power Mode off, Finder and Terminal the only apps open
  (`results/isolated/conditions.txt`). The load average is stamped in each result.
- **Method:** each of the six configurations in a JVM of its own: an untimed pass over all the pairs,
  then the 1,000 timed 3 times over. Three runs, the order rotated (DECISIONS.md, entry 19). "Before" is
  the great-circle estimate in the current build, "after" the chord.
- **Commands.** The first writes `results/isolated/`; the second derives `summary.json` again from the
  saved runs. The saved `summary.json` comes from the second as of commit `fc0067f`,
  with the 99th percentiles added in step 3b.

```bash
scripts/bench_isolated.sh
python3 -I scripts/summarise_isolated.py results/isolated
```

Median query time:

| ms | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Merged, Dijkstra | 2.36 <!-- claim: results/isolated/merged-dijkstra-1.json /medianMillis --> | 2.40 <!-- claim: results/isolated/merged-dijkstra-2.json /medianMillis --> | 2.42 <!-- claim: results/isolated/merged-dijkstra-3.json /medianMillis --> |
| Merged, A* before | 1.63 <!-- claim: results/isolated/merged-astar-great-circle-1.json /medianMillis --> | 1.62 <!-- claim: results/isolated/merged-astar-great-circle-2.json /medianMillis --> | 1.63 <!-- claim: results/isolated/merged-astar-great-circle-3.json /medianMillis --> |
| Merged, A* after | 1.31 <!-- claim: results/isolated/merged-astar-chord-1.json /medianMillis --> | 1.29 <!-- claim: results/isolated/merged-astar-chord-2.json /medianMillis --> | 1.30 <!-- claim: results/isolated/merged-astar-chord-3.json /medianMillis --> |
| Unmerged, Dijkstra | 10.44 <!-- claim: results/isolated/unmerged-dijkstra-1.json /medianMillis --> | 10.52 <!-- claim: results/isolated/unmerged-dijkstra-2.json /medianMillis --> | 10.66 <!-- claim: results/isolated/unmerged-dijkstra-3.json /medianMillis --> |
| Unmerged, A* before | 7.91 <!-- claim: results/isolated/unmerged-astar-great-circle-1.json /medianMillis --> | 8.76 <!-- claim: results/isolated/unmerged-astar-great-circle-2.json /medianMillis --> | 7.69 <!-- claim: results/isolated/unmerged-astar-great-circle-3.json /medianMillis --> |
| Unmerged, A* after | 5.69 <!-- claim: results/isolated/unmerged-astar-chord-1.json /medianMillis --> | 5.75 <!-- claim: results/isolated/unmerged-astar-chord-2.json /medianMillis --> | 5.66 <!-- claim: results/isolated/unmerged-astar-chord-3.json /medianMillis --> |

95th percentile:

| ms | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Merged, Dijkstra | 4.30 <!-- claim: results/isolated/merged-dijkstra-1.json /p95Millis --> | 4.36 <!-- claim: results/isolated/merged-dijkstra-2.json /p95Millis --> | 4.42 <!-- claim: results/isolated/merged-dijkstra-3.json /p95Millis --> |
| Merged, A* before | 4.87 <!-- claim: results/isolated/merged-astar-great-circle-1.json /p95Millis --> | 4.83 <!-- claim: results/isolated/merged-astar-great-circle-2.json /p95Millis --> | 4.84 <!-- claim: results/isolated/merged-astar-great-circle-3.json /p95Millis --> |
| Merged, A* after | 3.97 <!-- claim: results/isolated/merged-astar-chord-1.json /p95Millis --> | 3.91 <!-- claim: results/isolated/merged-astar-chord-2.json /p95Millis --> | 3.89 <!-- claim: results/isolated/merged-astar-chord-3.json /p95Millis --> |
| Unmerged, Dijkstra | 20.61 <!-- claim: results/isolated/unmerged-dijkstra-1.json /p95Millis --> | 20.77 <!-- claim: results/isolated/unmerged-dijkstra-2.json /p95Millis --> | 20.81 <!-- claim: results/isolated/unmerged-dijkstra-3.json /p95Millis --> |
| Unmerged, A* before | 24.47 <!-- claim: results/isolated/unmerged-astar-great-circle-1.json /p95Millis --> | 27.31 <!-- claim: results/isolated/unmerged-astar-great-circle-2.json /p95Millis --> | 23.82 <!-- claim: results/isolated/unmerged-astar-great-circle-3.json /p95Millis --> |
| Unmerged, A* after | 17.85 <!-- claim: results/isolated/unmerged-astar-chord-1.json /p95Millis --> | 18.01 <!-- claim: results/isolated/unmerged-astar-chord-2.json /p95Millis --> | 17.67 <!-- claim: results/isolated/unmerged-astar-chord-3.json /p95Millis --> |

99th percentile, worked out later (step 3b) from the same saved runs by `summarise_isolated.py`. No
prediction was asked for:

| ms | Run 1 | Run 2 | Run 3 | Median of runs |
|---|---|---|---|---|
| Merged, Dijkstra | 4.50 <!-- claim: results/isolated/summary.json /graphs/merged/dijkstra/p99MillisByRun/0 --> | 4.53 <!-- claim: results/isolated/summary.json /graphs/merged/dijkstra/p99MillisByRun/1 --> | 4.58 <!-- claim: results/isolated/summary.json /graphs/merged/dijkstra/p99MillisByRun/2 --> | 4.53 <!-- claim: results/isolated/summary.json /graphs/merged/dijkstra/p99Millis --> |
| Merged, A* before | 5.86 <!-- claim: results/isolated/summary.json /graphs/merged/before/p99MillisByRun/0 --> | 5.84 <!-- claim: results/isolated/summary.json /graphs/merged/before/p99MillisByRun/1 --> | 5.88 <!-- claim: results/isolated/summary.json /graphs/merged/before/p99MillisByRun/2 --> | 5.86 <!-- claim: results/isolated/summary.json /graphs/merged/before/p99Millis --> |
| Merged, A* after | 4.80 <!-- claim: results/isolated/summary.json /graphs/merged/after/p99MillisByRun/0 --> | 4.74 <!-- claim: results/isolated/summary.json /graphs/merged/after/p99MillisByRun/1 --> | 4.72 <!-- claim: results/isolated/summary.json /graphs/merged/after/p99MillisByRun/2 --> | 4.74 <!-- claim: results/isolated/summary.json /graphs/merged/after/p99Millis --> |
| Unmerged, Dijkstra | 21.94 <!-- claim: results/isolated/summary.json /graphs/unmerged/dijkstra/p99MillisByRun/0 --> | 21.98 <!-- claim: results/isolated/summary.json /graphs/unmerged/dijkstra/p99MillisByRun/1 --> | 22.04 <!-- claim: results/isolated/summary.json /graphs/unmerged/dijkstra/p99MillisByRun/2 --> | 21.98 <!-- claim: results/isolated/summary.json /graphs/unmerged/dijkstra/p99Millis --> |
| Unmerged, A* before | 29.83 <!-- claim: results/isolated/summary.json /graphs/unmerged/before/p99MillisByRun/0 --> | 34.02 <!-- claim: results/isolated/summary.json /graphs/unmerged/before/p99MillisByRun/1 --> | 29.40 <!-- claim: results/isolated/summary.json /graphs/unmerged/before/p99MillisByRun/2 --> | 29.83 <!-- claim: results/isolated/summary.json /graphs/unmerged/before/p99Millis --> |
| Unmerged, A* after | 22.21 <!-- claim: results/isolated/summary.json /graphs/unmerged/after/p99MillisByRun/0 --> | 22.44 <!-- claim: results/isolated/summary.json /graphs/unmerged/after/p99MillisByRun/1 --> | 22.11 <!-- claim: results/isolated/summary.json /graphs/unmerged/after/p99MillisByRun/2 --> | 22.21 <!-- claim: results/isolated/summary.json /graphs/unmerged/after/p99Millis --> |

**At the 99th percentile A* is slower than Dijkstra, chord included, in every run.** The gap is clear on
the merged graph, which is the one used, and small with every shape point kept. Each figure
comes from that router's own list of times, so the routes behind them need not be the same.

Each figure below is the median over the three runs.

| | Chains merged | Every shape point kept |
|---|---|---|
| A* median query time: predicted faster | ~14% | ~19% |
| A* median query time: measured faster | 20% <!-- claim: results/isolated/summary.json /graphs/merged/aStarFasterPercent --> | 28% <!-- claim: results/isolated/summary.json /graphs/unmerged/aStarFasterPercent --> |
| A*'s time as a share of Dijkstra's, before | 68% <!-- claim: results/isolated/summary.json /graphs/merged/aStarShareOfDijkstraPercent/before --> | 76% <!-- claim: results/isolated/summary.json /graphs/unmerged/aStarShareOfDijkstraPercent/before --> |
| A*'s time as a share of Dijkstra's, after | 54% <!-- claim: results/isolated/summary.json /graphs/merged/aStarShareOfDijkstraPercent/after --> | 55% <!-- claim: results/isolated/summary.json /graphs/unmerged/aStarShareOfDijkstraPercent/after --> |

**Against the predictions.** Both savings came out larger than predicted. The first prediction, about
7.1 ms for A* with every shape point kept, compares with
5.69 <!-- claim: results/isolated/summary.json /graphs/unmerged/after/medianMillis --> ms.

**Relative to Dijkstra.** The two share rows give A*'s standing against Dijkstra. As a percentage change
that is the direct change over again: a run has one Dijkstra time, which divides both A* times and
cancels. Dijkstra does not use the estimate, so it has no separate "before" time.

**Spread.** Saving by run, merged: 19.6% <!-- claim: results/isolated/summary.json /graphs/merged/aStarFasterPercentByRun/0 -->, 20.2% <!-- claim: results/isolated/summary.json /graphs/merged/aStarFasterPercentByRun/1 -->, 20.3% <!-- claim: results/isolated/summary.json /graphs/merged/aStarFasterPercentByRun/2 -->.
With every shape point kept: 28.1% <!-- claim: results/isolated/summary.json /graphs/unmerged/aStarFasterPercentByRun/0 -->, 34.4% <!-- claim: results/isolated/summary.json /graphs/unmerged/aStarFasterPercentByRun/1 -->, 26.3% <!-- claim: results/isolated/summary.json /graphs/unmerged/aStarFasterPercentByRun/2 -->.
The wider spread is mostly in the old estimate's runs; why was not investigated, nor why the saving is
larger with every shape point kept.

At the 95th percentile the old A* was slower than Dijkstra on both graphs; with the chord it is faster,
which closes step 2's third surprise at that percentile only: at the 99th it is still slower (above).

**Pair by pair,** taking each pair's median over the three runs. The routers ran in different processes,
so these pairs were not timed side by side.

| | Merged: before | Merged: after | Unmerged: before | Unmerged: after |
|---|---|---|---|---|
| Pairs of 1,000 where A* is slower than Dijkstra | 231 <!-- claim: results/isolated/summary.json /graphs/merged/allPairs/pairsSlowerThanDijkstra/before --> | 44 <!-- claim: results/isolated/summary.json /graphs/merged/allPairs/pairsSlowerThanDijkstra/after --> | 322 <!-- claim: results/isolated/summary.json /graphs/unmerged/allPairs/pairsSlowerThanDijkstra/before --> | 44 <!-- claim: results/isolated/summary.json /graphs/unmerged/allPairs/pairsSlowerThanDijkstra/after --> |
| Old A*'s slowest 50: pairs where A* is slower than Dijkstra | 50 <!-- claim: results/isolated/summary.json /graphs/merged/oldAStarSlowest/pairsSlowerThanDijkstra/before --> | 30 <!-- claim: results/isolated/summary.json /graphs/merged/oldAStarSlowest/pairsSlowerThanDijkstra/after --> | 50 <!-- claim: results/isolated/summary.json /graphs/unmerged/oldAStarSlowest/pairsSlowerThanDijkstra/before --> | 25 <!-- claim: results/isolated/summary.json /graphs/unmerged/oldAStarSlowest/pairsSlowerThanDijkstra/after --> |
| Old A*'s slowest 50: median ms, A* | 5.25 <!-- claim: results/isolated/summary.json /graphs/merged/oldAStarSlowest/medianMillis/before --> | 4.24 <!-- claim: results/isolated/summary.json /graphs/merged/oldAStarSlowest/medianMillis/after --> | 27.34 <!-- claim: results/isolated/summary.json /graphs/unmerged/oldAStarSlowest/medianMillis/before --> | 20.30 <!-- claim: results/isolated/summary.json /graphs/unmerged/oldAStarSlowest/medianMillis/after --> |
| Old A*'s slowest 50: median ms, Dijkstra | 4.36 <!-- claim: results/isolated/summary.json /graphs/merged/oldAStarSlowest/medianMillis/dijkstra --> | 4.36 <!-- claim: results/isolated/summary.json /graphs/merged/oldAStarSlowest/medianMillis/dijkstra --> | 20.85 <!-- claim: results/isolated/summary.json /graphs/unmerged/oldAStarSlowest/medianMillis/dijkstra --> | 20.85 <!-- claim: results/isolated/summary.json /graphs/unmerged/oldAStarSlowest/medianMillis/dijkstra --> |

The 50 are the ones the old A* was slowest on in these runs. Picking them by its own time leans this
comparison towards the chord. On them the chord is only about level with Dijkstra, as part 6 above
expected.

#### Superseded: the first before and after runs

The runs first reported here are no longer used for timings. **Why:** they were on battery, with other
apps open, and Dijkstra and A* shared one JVM and its one compiled search loop. Their "before" was also
an older build (`0e0d4de`; "after" was `97a4b8b`).

| Battery, one JVM for both, median ms | Before, run 1 | run 2 | run 3 | After, run 1 | run 2 | run 3 |
|---|---|---|---|---|---|---|
| Merged, A* | 1.73 <!-- claim: results/query-time-before-1.json /graphs/merged/astar/medianMillis --> | 1.72 <!-- claim: results/query-time-before-2.json /graphs/merged/astar/medianMillis --> | 1.73 <!-- claim: results/query-time-before-3.json /graphs/merged/astar/medianMillis --> | 1.40 <!-- claim: results/query-time-chord-1.json /graphs/merged/astar/medianMillis --> | 1.37 <!-- claim: results/query-time-chord-2.json /graphs/merged/astar/medianMillis --> | 1.33 <!-- claim: results/query-time-chord-3.json /graphs/merged/astar/medianMillis --> |
| Merged, Dijkstra | 2.82 <!-- claim: results/query-time-before-1.json /graphs/merged/dijkstra/medianMillis --> | 2.77 <!-- claim: results/query-time-before-2.json /graphs/merged/dijkstra/medianMillis --> | 2.79 <!-- claim: results/query-time-before-3.json /graphs/merged/dijkstra/medianMillis --> | 2.63 <!-- claim: results/query-time-chord-1.json /graphs/merged/dijkstra/medianMillis --> | 2.60 <!-- claim: results/query-time-chord-2.json /graphs/merged/dijkstra/medianMillis --> | 2.52 <!-- claim: results/query-time-chord-3.json /graphs/merged/dijkstra/medianMillis --> |
| Unmerged, A* | 8.09 <!-- claim: results/query-time-before-1.json /graphs/unmerged/astar/medianMillis --> | 8.05 <!-- claim: results/query-time-before-2.json /graphs/unmerged/astar/medianMillis --> | 8.06 <!-- claim: results/query-time-before-3.json /graphs/unmerged/astar/medianMillis --> | 6.02 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/astar/medianMillis --> | 6.03 <!-- claim: results/query-time-chord-2.json /graphs/unmerged/astar/medianMillis --> | 5.83 <!-- claim: results/query-time-chord-3.json /graphs/unmerged/astar/medianMillis --> |
| Unmerged, Dijkstra | 12.35 <!-- claim: results/query-time-before-1.json /graphs/unmerged/dijkstra/medianMillis --> | 12.23 <!-- claim: results/query-time-before-2.json /graphs/unmerged/dijkstra/medianMillis --> | 12.19 <!-- claim: results/query-time-before-3.json /graphs/unmerged/dijkstra/medianMillis --> | 11.23 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/dijkstra/medianMillis --> | 11.31 <!-- claim: results/query-time-chord-2.json /graphs/unmerged/dijkstra/medianMillis --> | 10.98 <!-- claim: results/query-time-chord-3.json /graphs/unmerged/dijkstra/medianMillis --> |

The first prediction, about 7.1 ms, was made for these runs (A* with every shape point kept, after).
They gave direct savings of 19 to 23% merged and 25 to 28% with every shape point kept, which agree
with the runs above. Measured against Dijkstra, which this file then preferred, they gave 13 to 15% and
18 to 20%: that took away part of a real saving (FAILURES.md, entry 10). The fuller tables, with
`astar-study-chord-N.json`, are in this file at commit `2583c95`.

**The chord never exceeds an edge's travel time.** `query-bench` checks every edge of both graphs (counts, not times,
so the battery runs that saved them still serve):

| Estimate on every edge | Merged: before | Merged: after | Unmerged: before | Unmerged: after |
|---|---|---|---|---|
| Smallest margin, ms | 1 <!-- claim: results/query-time-before-1.json /graphs/merged/estimate/smallestMarginMillis --> | 1 <!-- claim: results/query-time-chord-1.json /graphs/merged/estimate/smallestMarginMillis --> | 0 <!-- claim: results/query-time-before-1.json /graphs/unmerged/estimate/smallestMarginMillis --> | 0 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/estimate/smallestMarginMillis --> |
| Edges at that margin | 22 <!-- claim: results/query-time-before-1.json /graphs/merged/estimate/edgesAtSmallestMargin --> | 22 <!-- claim: results/query-time-chord-1.json /graphs/merged/estimate/edgesAtSmallestMargin --> | 2 <!-- claim: results/query-time-before-1.json /graphs/unmerged/estimate/edgesAtSmallestMargin --> | 2 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/estimate/edgesAtSmallestMargin --> |
| Edges checked | 171,814 <!-- claim: results/query-time-before-1.json /graphs/merged/estimate/edgesChecked --> | 171,814 <!-- claim: results/query-time-chord-1.json /graphs/merged/estimate/edgesChecked --> | 722,210 <!-- claim: results/query-time-before-1.json /graphs/unmerged/estimate/edgesChecked --> | 722,210 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/estimate/edgesChecked --> |

The margin is whole milliseconds between an edge's time and the estimate across it. The two edges at
0 ms have no length (both ends at one coordinate), so both are 0; a one-off run printed them. They
come from a duplicated OpenStreetMap node on Antonio Street (DECISIONS.md, entry 18). In the tests, `theChordEstimateNeverExceedsAnyEdgesTravelTime` checks every
edge of the test graph, merged and unmerged.

**Same answers, same work.** `verify` on `97a4b8b`: pairs where A* and Dijkstra differ, 0 <!-- claim: results/verify-chord.json /mismatches -->;
golden routes off, 0 <!-- claim: results/verify-chord.json /golden/failed -->. A* examined
22,961,444 <!-- claim: results/verify-chord.json /work/astarNodesExamined --> nodes over the 1,000 pairs, against
22,961,406 <!-- claim: results/verify.json /work/astarNodesExamined --> before: a chord is slightly shorter than its arc, so
a few estimates round down differently.

The 18 timed runs above also gave the same travel time for every pair (distinct sets of answers: 1 <!-- claim: results/isolated/summary.json /distinctAnswerSets -->).

**Planted bugs** on `97a4b8b`: 14 <!-- claim: results/planted-bugs-step3-chord.json /planted --> planted,
14 <!-- claim: results/planted-bugs-step3-chord.json /caught --> caught. The new one makes the chord one per cent too long, and
the edge test fails on it. Three of the 14 repeat another's change to judge it by `pfx verify`, and one
changes this file, so they are 10 distinct code changes.

#### Hypothesis (not a finding): the estimate is too weak for A*'s worst routes

On the old A*'s slowest 50 pairs, A* examines a median of only
14 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/medianFewerNodesPercentAstarChord -->% fewer nodes than Dijkstra.
**Agrim's hypothesis:** the estimate, a straight line at
110 <!-- claim: results/graph-build-v2.json /maxSpeedKmh --> km/h, is too weak there, and ALT landmarks (phase 2) are the lever.

- **Counts against it:** at the start the estimate is
  0.54 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/medianEstimateShareOfTrueTime --> of the true time on these routes and
  0.49 <!-- claim: results/astar-study-chord-1.json /groups/typical/medianEstimateShareOfTrueTime --> on typical ones, so it is not weaker there
  at the start. And these 50 were picked by A*'s own time, which favours pairs where it saved little:
  on Dijkstra's slowest 50 it skips
  30 <!-- claim: results/astar-study-chord-1.json /groups/dijkstraSlowest/medianFewerNodesPercentAstarChord -->%.
- **What would test it:** add ALT and count nodes examined on the same 50 pairs. If the hypothesis is
  right, the share skipped rises sharply.

These are node counts, not times. The 50 are picked by timing, and six studies, on mains and on
battery, gave 13.7 to 14.0% (`results/astar-study-*.json`, `astar-study-chord-*.json`).

## Step 3b: hardening after an independent review

### Load time with the top speed check

Loading now checks every leg of every edge against the top speed (DECISIONS.md, entry 20). **The load
times in steps 1 and 2 are from before this check.**

**Working estimate, made before measuring on this machine. Not a blind prediction and not Agrim's: it
uses a rough timing from another machine.**

| Load time the check adds, median of 10 fresh JVMs | Estimated |
|---|---|
| Merged graph | about 40 ms |
| Every shape point kept | about 65 ms |

Reason: the cost is mostly converting points to 3D positions, about 894,000 conversions merged and
1,444,000 unmerged.

Measured on 2026-12-25, medians of 10 fresh JVMs per graph:

| | Without the check | With it | Added | Estimated | The estimate was |
|---|---|---|---|---|---|
| Merged graph | 48.8 ms <!-- claim: results/graph-stats-step3b-before.json /graphs/merged/loadMillis/median --> | 99.7 ms <!-- claim: results/graph-stats-step3b.json /graphs/merged/loadMillis/median --> | 51 ms | about 40 ms | 11 ms too low (21% of the measured cost) |
| Every shape point kept | 50.1 ms <!-- claim: results/graph-stats-step3b-before.json /graphs/unmerged/loadMillis/median --> | 107.3 ms <!-- claim: results/graph-stats-step3b.json /graphs/unmerged/loadMillis/median --> | 57 ms | about 65 ms | 8 ms too high (14% of the measured cost) |

- **Command:** `./pfx graph-stats --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph
  --runs 10`, with `--out results/graph-stats-step3b-before.json` in a clean copy of commit `4154234`, then
  with `--out results/graph-stats-step3b.json` on `56bdd1a`. Both builds loaded the same files.
- **Conditions:** the Mac and JDK of step 1, now on macOS 27.3.1; on mains power, Low Power Mode off.
  **Other apps were not closed**, including the Claude desktop app running the session. The two builds ran
  one after the other, not interleaved. The load average is in each file.
- "Added" is one median less the other, worked out by hand from the two files.
- **The check roughly doubles the load time on both graphs.** A program pays this once, when it starts.
- **The number of conversions does not explain the cost alone:** the merged graph needs fewer, but each
  worked out dearer. Why was not investigated.

### `pfx verify`, with the added checks

`./pfx verify --out results/verify-step3b.json`, seed 1; commit and machine as stamped in the file.
No prediction was asked for.

| Check | Pairs or routes | Differences |
|---|---|---|
| A* against Dijkstra, random pairs | 1,000 <!-- claim: results/verify-step3b.json /pairs --> | 0 <!-- claim: results/verify-step3b.json /mismatches --> (both rows together) |
| A* against Dijkstra, pairs along one edge | 100 <!-- claim: results/verify-step3b.json /sameEdgePairs --> | |
| Dijkstra against a separate, simple one | 150 <!-- claim: results/verify-step3b.json /plainDijkstra/pairs --> | 0 <!-- claim: results/verify-step3b.json /plainDijkstra/mismatches --> |
| Golden routes, to the millisecond | 20 <!-- claim: results/verify-step3b.json /golden/routes --> | 0 <!-- claim: results/verify-step3b.json /golden/failed --> |

The random pairs are the ones step 3 used, and both routers examined the same number of nodes as then
(A*: 22,961,444 <!-- claim: results/verify-step3b.json /work/astarNodesExamined -->).

### Planted bugs

`./pfx planted-bugs --out results/planted-bugs-step3b.json`: 16 <!-- claim: results/planted-bugs-step3b.json /planted --> planted,
16 <!-- claim: results/planted-bugs-step3b.json /caught --> caught. They are 12 <!-- claim: results/planted-bugs-step3b.json /distinctCodeChanges --> distinct code changes: three are
planted twice, to be judged by `pfx verify` as well as by a unit test, and one changes a figure in this
file. They are bugs chosen by hand, not a score for the tests as a whole. The two new ones:

- **Searches running at once share one cost array.** Only the new concurrency test is asked to catch it.
- **Driving straight along one edge is never considered.** On the test graph A* against Dijkstra and the
  golden routes both miss it, because the routers share that code; the separate Dijkstra catches it.

## Step 4: the HTTP service

The service itself has not been measured yet.

### Does `nodelay` matter here? An indicative check

**Why:** on Java 21 on Linux, a small test server took a median of 44 ms per small reply on a reused
connection with `sun.net.httpserver.nodelay` off, and 0.6 ms with it on, from a separate review run; no file
here holds them. In that review `scripts/NodelayCheck.java`, run on Java 21 on Linux, gave 44.0 ms off and
0.29 to 0.34 ms on, in three runs each, with no saved file here. This repeats the comparison on this Mac. No
prediction was asked for.

`java scripts/NodelayCheck.java > results/nodelay-check.json`: a bare JDK server with a 15-byte reply, one
client on one reused connection, 200 <!-- claim: results/nodelay-check.json /requestsPerRun --> requests a run after a warm-up, each run in a JVM of its own, off and on
taking turns. Java 25.0.4.1, macOS 27.3.1, on mains power, other apps open. The file holds the command, date,
JDK and system only, not the machine, power, load average or commit the other result files have.

| Median per reply, ms | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| Off (the JDK's default) | 0.12 <!-- claim: results/nodelay-check.json /medianMillisByRun/nodelayOff/0 --> | 0.12 <!-- claim: results/nodelay-check.json /medianMillisByRun/nodelayOff/1 --> | 0.12 <!-- claim: results/nodelay-check.json /medianMillisByRun/nodelayOff/2 --> |
| On | 0.12 <!-- claim: results/nodelay-check.json /medianMillisByRun/nodelayOn/0 --> | 0.12 <!-- claim: results/nodelay-check.json /medianMillisByRun/nodelayOn/1 --> | 0.12 <!-- claim: results/nodelay-check.json /medianMillisByRun/nodelayOn/2 --> |

- **No difference on this machine.** The 44 ms delay did not appear.
- **Why not is not known.** The operating system and the Java version both differ from the Linux check, and they
  were not separated.
- **The service turns it on anyway** (DECISIONS.md, entry 23): it cost nothing measurable here and the Linux
  figures say it matters there. A load test on this Mac alone would not have shown the problem.

### Do the checks still pass?

`./pfx verify --out results/verify-step4.json`: A* against Dijkstra differ on 0 <!-- claim: results/verify-step4.json /mismatches --> pairs, Dijkstra against the separate one on
0 <!-- claim: results/verify-step4.json /plainDijkstra/mismatches -->, and 0 <!-- claim: results/verify-step4.json /golden/failed --> golden routes are off. A* examined 22,961,444 <!-- claim: results/verify-step4.json /work/astarNodesExamined --> nodes, as in step 3b: the
search has not changed.

**Planted bugs.** `planted-bugs.json` was split into three lists, run at the same time with `./pfx planted-bugs
--bugs <list> --out results/planted-bugs-step4-N.json`. A bug planted twice stayed in one list with its twin,
so the distinct changes add up: 18 planted, 18 caught, 14 distinct code changes. The lists were temporary
files; plain `./pfx planted-bugs` runs all 18, one after another.

| List | Planted | Caught | Distinct code changes |
|---|---|---|---|
| 1 | 6 <!-- claim: results/planted-bugs-step4-1.json /planted --> | 6 <!-- claim: results/planted-bugs-step4-1.json /caught --> | 5 <!-- claim: results/planted-bugs-step4-1.json /distinctCodeChanges --> |
| 2 | 6 <!-- claim: results/planted-bugs-step4-2.json /planted --> | 6 <!-- claim: results/planted-bugs-step4-2.json /caught --> | 5 <!-- claim: results/planted-bugs-step4-2.json /distinctCodeChanges --> |
| 3 | 6 <!-- claim: results/planted-bugs-step4-3.json /planted --> | 6 <!-- claim: results/planted-bugs-step4-3.json /caught --> | 4 <!-- claim: results/planted-bugs-step4-3.json /distinctCodeChanges --> |

The two new ones:

- **`/health` waits for the search pool.** With the pool full, `/health` gives an error instead of answering.
- **Any number of requests may wait for a search.** The request that should get 503 waits instead, and its
  test times out.

## Step 5: the load test

The predictions, the real run, then what the dry run had shown before it. The dry run's `/route` figures were held back
so that the predictions were made without them.

### Prediction

Agrim's, 2026-12-25, committed before any real run. Agrim chose the numbers and outcomes from a short list of options; the reason
in quotation marks is in Agrim's own words.

| Question | Predicted |
|---|---|
| Top rate, A* | about 1,800 requests a second |
| Top rate, Dijkstra | about 1,000 requests a second |
| Which is the default | A* stays |
| What stops the climb | 503s |
| A*'s p99 at its top rate | about 15 ms |
| Queue of 64 against 16, a quarter above the top rate | about the same share of 503s, with longer waits |
| Regression check | catches the slowdown clearly, with p50 more than 20% slower |
| Heat | yes: the repeated 1,000 a second is noticeably slower |

The reason given: "A* predicts the shortest one quicker", and Dijkstra takes longer.

No prediction was made for A*'s p50 and p95, the queue of 4, the exact 503 shares and waits, or how far apart the
noise runs will be.

### Result

`scripts/load_test.sh`, run by Agrim on 28 December 2026 in Terminal, with only Finder open besides, on mains power: the `health`
part first, then the rest.
Every run is in `results/load/`; none was repeated or left out. `results/load-report.json` holds the middles and totals
worked out from them (`python3 -I scripts/summarise_load.py report`). Three runs each, 30 s at each rate.

| At the top rate | A\* | Dijkstra |
|---|---|---|
| Top rate, all three runs, requests a second | 1,800 <!-- claim: results/load/climb.json /astar/lowestTop --> | 1,200 <!-- claim: results/load/climb.json /dijkstra/lowestTop --> |
| p50, ms: middle run (range) | 2.87 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p50 --> (2.69 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p50/lowest --> to 3.11 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p50/highest -->) | 3.19 <!-- claim: results/load/climb.json /dijkstra/middle/latencyMillis/p50 --> (3.14 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p50/lowest --> to 3.19 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p50/highest -->) |
| p95, ms: middle run (range) | 7.42 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p95 --> (6.55 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p95/lowest --> to 8.09 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p95/highest -->) | 5.82 <!-- claim: results/load/climb.json /dijkstra/middle/latencyMillis/p95 --> (5.73 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p95/lowest --> to 5.82 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p95/highest -->) |
| p99, ms: middle run (range) | 10.00 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p99 --> (8.08 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/lowest --> to 11.22 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/highest -->) | 6.75 <!-- claim: results/load/climb.json /dijkstra/middle/latencyMillis/p99 --> (6.75 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p99/lowest --> to 6.79 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p99/highest -->) |

Rates went up by 200, so A*'s limit is somewhere from 1,800 up to 2,000 a second, and Dijkstra's from 1,200 up to 1,400. At
2,000 the service refused 3.1 <!-- claim: results/load/climb/astar-2.json /steps/7/failedPercent -->% to 5.5 <!-- claim: results/load/climb/astar-1.json /steps/8/failedPercent -->% of A*'s requests with 503s. It was then using 4.1 <!-- claim: results/load/climb/astar-3.json /steps/7/serverCores --> cores or a little more, so its four
search threads were full.

**At the same rates** (medians of three runs, ms):

| Requests a second | A\* p50 | Dijkstra p50 | A\* p95 | Dijkstra p95 | A\* p99 | Dijkstra p99 | Lower p99 |
|---|---|---|---|---|---|---|---|
| 600 | 1.88 <!-- claim: results/load-report.json /passedByAllRuns/600/astar/p50/middle --> | 2.95 <!-- claim: results/load-report.json /passedByAllRuns/600/dijkstra/p50/middle --> | 4.59 <!-- claim: results/load-report.json /passedByAllRuns/600/astar/p95/middle --> | 5.11 <!-- claim: results/load-report.json /passedByAllRuns/600/dijkstra/p95/middle --> | 5.46 <!-- claim: results/load-report.json /passedByAllRuns/600/astar/p99/middle --> | 5.36 <!-- claim: results/load-report.json /passedByAllRuns/600/dijkstra/p99/middle --> | Dijkstra |
| 800 | 1.75 <!-- claim: results/load-report.json /passedByAllRuns/800/astar/p50/middle --> | 2.80 <!-- claim: results/load-report.json /passedByAllRuns/800/dijkstra/p50/middle --> | 4.48 <!-- claim: results/load-report.json /passedByAllRuns/800/astar/p95/middle --> | 4.97 <!-- claim: results/load-report.json /passedByAllRuns/800/dijkstra/p95/middle --> | 5.40 <!-- claim: results/load-report.json /passedByAllRuns/800/astar/p99/middle --> | 5.23 <!-- claim: results/load-report.json /passedByAllRuns/800/dijkstra/p99/middle --> | Dijkstra |
| 1,000 | 1.68 <!-- claim: results/load-report.json /passedByAllRuns/1000/astar/p50/middle --> | 2.74 <!-- claim: results/load-report.json /passedByAllRuns/1000/dijkstra/p50/middle --> | 4.42 <!-- claim: results/load-report.json /passedByAllRuns/1000/astar/p95/middle --> | 4.91 <!-- claim: results/load-report.json /passedByAllRuns/1000/dijkstra/p95/middle --> | 5.31 <!-- claim: results/load-report.json /passedByAllRuns/1000/astar/p99/middle --> | 5.16 <!-- claim: results/load-report.json /passedByAllRuns/1000/dijkstra/p99/middle --> | Dijkstra |
| 1,200 | 1.63 <!-- claim: results/load-report.json /passedByAllRuns/1200/astar/p50/middle --> | 3.17 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p50/middle --> | 4.38 <!-- claim: results/load-report.json /passedByAllRuns/1200/astar/p95/middle --> | 5.77 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p95/middle --> | 5.28 <!-- claim: results/load-report.json /passedByAllRuns/1200/astar/p99/middle --> | 6.75 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p99/middle --> | **A\*** |

- **A\*'s p50 and p95 are lower at every shared rate. Its p99 goes from worse to better between 1,000 and 1,200 a second.** Up to
  1,000, Dijkstra's p99 is slightly lower, as `query-bench` found with no HTTP. At 1,200 Dijkstra's
  requests start to queue and its p99 is clearly higher. In each case every run agrees.
- **Why:** at 1,000 a second a route costs the server 1.64 <!-- claim: results/load-report.json /passedByAllRuns/1000/astar/serverCpuMillisPerReply/middle --> ms of processor time with A* and 2.41 <!-- claim: results/load-report.json /passedByAllRuns/1000/dijkstra/serverCpuMillisPerReply/middle --> ms with Dijkstra.
- At 1,400 a second A* still passed, with a p99 of 5.25 <!-- claim: results/load-report.json /passedByAllRuns/1400/astar/p99/middle --> ms, and Dijkstra failed.

**A\* stays the default, by the p99 rule and not by the top rates.** Dijkstra's top rates are all lower, but its run 1 ended
because the client fell behind on the second try at 1,400: requests left 4.25 <!-- claim: results/load/climb/dijkstra-1.json /steps/5/lateMillis/p99 --> ms late at p99, against a limit of 1 ms.
Its first try, and both tries in the other two runs, failed on 503s (3.6 <!-- claim: results/load/climb/dijkstra-2.json /steps/4/failedPercent -->% to 4.9 <!-- claim: results/load/climb/dijkstra-3.json /steps/5/failedPercent -->% refused). By the rule written
beforehand, a run the client ended does not prove a lower top rate, so the p99 at the highest rate all six runs passed
decides: 5.28 <!-- claim: results/load-report.json /passedByAllRuns/1200/astar/p99/middle --> ms against 6.75 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p99/middle --> ms at 1,200, a gap far larger than the spread between runs. The script first said "the top rates overlap", which was
wrong. That message is fixed and `climb.json` made again from the same runs; nothing else in it changed.

### Predictions against results

| Question | Predicted | Result | |
|---|---|---|---|
| Top rate, A\* | about 1,800 | 1,800 <!-- claim: results/load/climb.json /astar/middle/top --> | right |
| Top rate, Dijkstra | about 1,000 | 1,200 <!-- claim: results/load/climb.json /dijkstra/middle/top --> | **wrong:** one step too low |
| Default | A\* stays | A\* stays | right, but the p99 rule decided it |
| What stops the climb | 503s | 503s in five runs of six; the client in Dijkstra run 1 | mostly right |
| A\*'s p99 at its top rate | about 15 ms | 10.0 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p99 --> ms, 8.1 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/lowest --> to 11.2 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/highest --> | **wrong:** too high, above every run |
| Queue 64 against 16 | about the same 503s, longer waits | 8.8 <!-- claim: results/load/queue.json /sizes/64/1/busyPercent -->% against 9.1 <!-- claim: results/load/queue.json /sizes/16/1/busyPercent -->% refused; p95 wait 34.7 <!-- claim: results/load/queue.json /sizes/64/1/waitMillis/p95 --> against 9.5 <!-- claim: results/load/queue.json /sizes/16/1/waitMillis/p95 --> ms | right |
| Regression check | caught clearly, p50 more than 20% slower | caught; p50 41 <!-- claim: results/load/check.json /slowed/p50/slowerPercent -->% slower | right on p50; the p95 only just crossed its limit |
| Heat | repeated 1,000 noticeably slower | A\* no change; Dijkstra 4.9 <!-- claim: results/load/climb.json /dijkstra/runs/1/heat/slowerPercent -->% to 6.7 <!-- claim: results/load/climb.json /dijkstra/runs/0/heat/slowerPercent -->% slower | **wrong** for A\*; a small change for Dijkstra, inside the allowance |

The reason given, that A* is quicker and Dijkstra takes longer, holds for the processor time and for p50 and p95, but not for the
p99 at 1,000 a second or less.

### Queue sizes

A*, medians of three runs. Waiting time is for a search thread, from the service's log.

| Queue | Requests a second | 503s, % (range) | Wait p50, ms | Wait p95, ms | Wait p99, ms | Latency p99, ms |
|---|---|---|---|---|---|---|
| 4 | 1,800 | 0.2 <!-- claim: results/load/queue.json /sizes/4/0/busyPercent --> (0.2 <!-- claim: results/load/queue.json /sizes/4/0/busyPercentByRun/1 --> to 0.6 <!-- claim: results/load/queue.json /sizes/4/0/busyPercentByRun/0 -->) | 0.0 <!-- claim: results/load/queue.json /sizes/4/0/waitMillis/p50 --> | 0.9 <!-- claim: results/load/queue.json /sizes/4/0/waitMillis/p95 --> | 1.8 <!-- claim: results/load/queue.json /sizes/4/0/waitMillis/p99 --> | 5.8 <!-- claim: results/load/queue.json /sizes/4/0/latencyMillis/p99 --> |
| 16 | 1,800 | 0.0 <!-- claim: results/load/queue.json /sizes/16/0/busyPercent --> (0.0 <!-- claim: results/load/queue.json /sizes/16/0/busyPercentByRun/0 --> to 0.0 <!-- claim: results/load/queue.json /sizes/16/0/busyPercentByRun/0 -->) | 0.0 <!-- claim: results/load/queue.json /sizes/16/0/waitMillis/p50 --> | 1.3 <!-- claim: results/load/queue.json /sizes/16/0/waitMillis/p95 --> | 2.4 <!-- claim: results/load/queue.json /sizes/16/0/waitMillis/p99 --> | 6.1 <!-- claim: results/load/queue.json /sizes/16/0/latencyMillis/p99 --> |
| 64 | 1,800 | 0.0 <!-- claim: results/load/queue.json /sizes/64/0/busyPercent --> (0.0 <!-- claim: results/load/queue.json /sizes/64/0/busyPercentByRun/0 --> to 0.0 <!-- claim: results/load/queue.json /sizes/64/0/busyPercentByRun/0 -->) | 0.0 <!-- claim: results/load/queue.json /sizes/64/0/waitMillis/p50 --> | 1.2 <!-- claim: results/load/queue.json /sizes/64/0/waitMillis/p95 --> | 2.5 <!-- claim: results/load/queue.json /sizes/64/0/waitMillis/p99 --> | 6.1 <!-- claim: results/load/queue.json /sizes/64/0/latencyMillis/p99 --> |
| 4 | 2,250 | 10.7 <!-- claim: results/load/queue.json /sizes/4/1/busyPercent --> (10.6 <!-- claim: results/load/queue.json /sizes/4/1/busyPercentByRun/2 --> to 11.7 <!-- claim: results/load/queue.json /sizes/4/1/busyPercentByRun/0 -->) | 0.8 <!-- claim: results/load/queue.json /sizes/4/1/waitMillis/p50 --> | 2.6 <!-- claim: results/load/queue.json /sizes/4/1/waitMillis/p95 --> | 3.4 <!-- claim: results/load/queue.json /sizes/4/1/waitMillis/p99 --> | 7.8 <!-- claim: results/load/queue.json /sizes/4/1/latencyMillis/p99 --> |
| 16 | 2,250 | 9.1 <!-- claim: results/load/queue.json /sizes/16/1/busyPercent --> (7.8 <!-- claim: results/load/queue.json /sizes/16/1/busyPercentByRun/2 --> to 10.2 <!-- claim: results/load/queue.json /sizes/16/1/busyPercentByRun/0 -->) | 6.0 <!-- claim: results/load/queue.json /sizes/16/1/waitMillis/p50 --> | 9.5 <!-- claim: results/load/queue.json /sizes/16/1/waitMillis/p95 --> | 10.6 <!-- claim: results/load/queue.json /sizes/16/1/waitMillis/p99 --> | 14.6 <!-- claim: results/load/queue.json /sizes/16/1/latencyMillis/p99 --> |
| 64 | 2,250 | 8.8 <!-- claim: results/load/queue.json /sizes/64/1/busyPercent --> (8.2 <!-- claim: results/load/queue.json /sizes/64/1/busyPercentByRun/2 --> to 9.9 <!-- claim: results/load/queue.json /sizes/64/1/busyPercentByRun/0 -->) | 29.2 <!-- claim: results/load/queue.json /sizes/64/1/waitMillis/p50 --> | 34.7 <!-- claim: results/load/queue.json /sizes/64/1/waitMillis/p95 --> | 36.4 <!-- claim: results/load/queue.json /sizes/64/1/waitMillis/p99 --> | 39.6 <!-- claim: results/load/queue.json /sizes/64/1/latencyMillis/p99 --> |

**16 stays.**
- **64 buys nothing measurable.** Past the limit the queue is full whatever its size. The ranges of 503s overlap, and the
  waits are several times longer.
- **4 refuses requests that 16 has room for:** some in every run at 1,800, where 16 and 64 refused none in these runs, and more at 2,250. Its waits
  at 2,250 are shorter, so 4 would suit a service that prefers a quick refusal.
- Even spacing flatters small queues, so bursts would count further against 4. Only these three sizes were tried.

### Garbage collection

At 1,800 a second in the climb, A*'s server was paused for 0.50 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/gcPausedPercent/middle -->% of the time (middle of three runs). The longest pause was 0.49 <!-- claim: results/load/climb/astar-1.json /steps/6/serverGc/longestMillis --> ms,
while the p99 was 10.0 <!-- claim: results/load/climb.json /astar/middle/latencyMillis/p99 --> ms. **On this evidence, reusing search memory is not worth it:** ending every pause would give back about that
much, and pauses do not explain the slow requests. These figures count pauses only, not
collection done alongside the searches or the cost of allocating and clearing the arrays, so profiling (step 6) could still change this.

### Were the answers right?

**3,299,895 <!-- claim: results/load-report.json /replies/checked --> replies checked, 0 <!-- claim: results/load-report.json /replies/wrong --> wrong:** every successful `/route` reply in the measured steps of all 29 <!-- claim: results/load-report.json /replies/runs --> runs, against `pfx route`
(DECISIONS.md, entry 35). Warm-up replies are not checked, and `/health` replies carry no route.
The replies repeat 1,000 pairs of places, and `pfx route` uses the same search code. So this shows that the service gave the same
answers under load, not that the search is right. `pfx verify` checks the search, partly against a separate, simpler Dijkstra.

### Noise and the regression check

Five identical runs at 1,000 a second, then three builds in turn:

| | p50 | p95 |
|---|---|---|
| Gap between the five noise runs | 12.4 <!-- claim: results/load/noise.json /p50/gapPercent -->% | 7.9 <!-- claim: results/load/noise.json /p95/gapPercent -->% |
| Allowed slowdown, twice that | 24.8 <!-- claim: results/load/noise.json /p50/allowedPercent -->% | 15.7 <!-- claim: results/load/noise.json /p95/allowedPercent -->% |
| Same commit again, against the commit, ms | 1.67 <!-- claim: results/load/check.json /millisByRun/same/p50/2 --> against 1.69 <!-- claim: results/load/check.json /millisByRun/base/p50/1 --> | 4.40 <!-- claim: results/load/check.json /millisByRun/same/p95/2 --> against 4.46 <!-- claim: results/load/check.json /millisByRun/base/p95/1 --> |
| Planted slowdown: slower by | 41.2 <!-- claim: results/load/check.json /slowed/p50/slowerPercent -->% | 16.5 <!-- claim: results/load/check.json /slowed/p95/slowerPercent -->% |

The check worked: the same commit passed and the slowed one failed. The slowed one examines 31,538,494 <!-- claim: results/load/check/slowed-verify.json /work/astarNodesExamined --> nodes in
`pfx verify` against 22,961,444 <!-- claim: results/verify-step5.json /work/astarNodesExamined -->, 37% more, with 0 <!-- claim: results/load/check/slowed-verify.json /mismatches --> wrong answers.

- **What it would miss: anything up to 24.8 <!-- claim: results/load/noise.json /p50/allowedPercent -->% on p50 and 15.7 <!-- claim: results/load/noise.json /p95/allowedPercent -->% on p95.** A change has to exceed one of those to be caught, so this
  check finds large mistakes, not small ones.
- **Noise run 5 widened it.** Its p50 was 0.18 <!-- claim: results/load-report.json /lastNoiseRun/p50/slowerMillis --> ms above the middle of the other four, and 0.13 <!-- claim: results/load-report.json /lastNoiseRun/p50/laterMillis --> ms of that is the client waking later; at p95,
  0.17 <!-- claim: results/load-report.json /lastNoiseRun/p95/laterMillis --> of 0.28 <!-- claim: results/load-report.json /lastNoiseRun/p95/slowerMillis --> ms. The other four were only 3.1 <!-- claim: results/load-report.json /lastNoiseRun/p50/gapPercentOfTheOthers -->% and 3.6 <!-- claim: results/load-report.json /lastNoiseRun/p95/gapPercentOfTheOthers -->% apart. The run stays in and the rule stays as written.
- **Run 5 was not the odd one.** Its median lateness, 0.34 <!-- claim: results/load/noise/astar-5.json /steps/0/lateMillis/p50 --> ms, is what every later `/route` step at 1,000 a second had too. Runs 1 to 4, at
  0.21 <!-- claim: results/load/noise/astar-1.json /steps/0/lateMillis/p50 --> ms, were unusually prompt; why is not known. The three builds were compared at the same lateness.

### Was the client the bottleneck?

No, except in that one step. Against `/health` it passed at all three rates, with a p99 lateness of 0.25 <!-- claim: results/load/health/health-1.json /steps/0/lateMillis/p99 -->, 0.14 <!-- claim: results/load/health/health-1.json /steps/1/lateMillis/p99 --> and 0.06 <!-- claim: results/load/health/health-1.json /steps/2/lateMillis/p99 --> ms at
1,000, 2,000 and 4,000 a second. So a quiet Mac does meet the 1 ms limit, and the limit was not changed.

### Limits

- **One machine.** Client and server shared one fanless MacBook Air (M4), there was no real network, and requests were evenly
  spaced, which is kinder than real traffic. These rates describe this setup only.
- **Heat is possible but not shown.** At the same 1,800 a second with 16 places, the climb used 2.04 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/serverCpuMillisPerReply/middle --> ms of processor time a route against
  1.76 <!-- claim: results/load-report.json /topRateWithQueue16/serverCpuMillisPerReply/middle --> ms in the queue runs, and its p99 was 10.0 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/middle --> ms against 6.1 <!-- claim: results/load-report.json /topRateWithQueue16/p99/middle --> ms. The climb got there after six rising steps, the queue runs
  straight after the warm-up, so heat would fit. But A*'s repeated 1,000 a second was within about 0.3 <!-- claim: results/load/climb.json /astar/runs/0/heat/slowerPercent -->% of the first time. Dijkstra's p50
  was 6.7 <!-- claim: results/load/climb.json /dijkstra/runs/0/heat/slowerPercent -->%, 4.9 <!-- claim: results/load/climb.json /dijkstra/runs/1/heat/slowerPercent -->% and 5.7 <!-- claim: results/load/climb.json /dijkstra/runs/2/heat/slowerPercent -->% slower, which is inside the wide allowance, so no run was marked. The repeat is also a lighter
  load, which may let the Mac recover. macOS gave no heat warning.
- **A stall can still refuse connections.** In Dijkstra run 2 at 1,200 a second one request took 166 <!-- claim: results/load/climb/dijkstra-2.json /steps/3/latencyMillis/max --> ms, 183 <!-- claim: results/load/climb/dijkstra-2.json /steps/3/connectionsOpened --> connections were opened and 5 <!-- claim: results/load/climb/dijkstra-2.json /steps/3/failures/couldNotConnect -->
  could not connect. The client was on time, and the server's longest pause for garbage collection in that step was 1.34 <!-- claim: results/load/climb/dijkstra-2.json /steps/3/serverGc/longestMillis --> ms, so what stalled is not known. None were
  closed without a reply, so this points to the queue of 50 for new connections and not the cap of 200. It did not change
  a result, and the service is unchanged.
- **30 s at a rate** is short, and the 200 step is coarse.

### What was surprising

1. **Dijkstra did better than expected,** and has the lower p99 until the service gets busy.
2. **The same rate gave a p99 of 6.1 <!-- claim: results/load-report.json /topRateWithQueue16/p99/middle --> or 10.0 <!-- claim: results/load-report.json /passedByAllRuns/1800/astar/p99/middle --> ms** in the queue runs and in the climb, a bigger difference than between the three runs.
3. **The check is blunter than the planted slowdown suggested:** 37% more nodes made p95 only just slow enough to fail.

### Before the real run: could the client keep to its schedule?

`DRY_RUN=1 scripts/load_test.sh health`: 10 s at each rate against `/health`, which does no searching. Other apps were
open and busy, and the load average is in the file. No prediction was asked for.

| Requests a second | Sent late, p50, ms | p99, ms | Longest, ms | Connections opened | Could not connect | Closed without a reply |
|---|---|---|---|---|---|---|
| 1,000 <!-- claim: results/load-dry-run-health.json /steps/0/perSecond --> | 0.22 <!-- claim: results/load-dry-run-health.json /steps/0/lateMillis/p50 --> | 7.88 <!-- claim: results/load-dry-run-health.json /steps/0/lateMillis/p99 --> | 39.3 <!-- claim: results/load-dry-run-health.json /steps/0/lateMillis/max --> | 43 <!-- claim: results/load-dry-run-health.json /steps/0/connectionsOpened --> | 0 <!-- claim: results/load-dry-run-health.json /steps/0/failures/couldNotConnect --> | 0 <!-- claim: results/load-dry-run-health.json /steps/0/failures/closedWithoutReply --> |
| 2,000 <!-- claim: results/load-dry-run-health.json /steps/1/perSecond --> | 0.22 <!-- claim: results/load-dry-run-health.json /steps/1/lateMillis/p50 --> | 185.04 <!-- claim: results/load-dry-run-health.json /steps/1/lateMillis/p99 --> | 213.3 <!-- claim: results/load-dry-run-health.json /steps/1/lateMillis/max --> | 756 <!-- claim: results/load-dry-run-health.json /steps/1/connectionsOpened --> | 154 <!-- claim: results/load-dry-run-health.json /steps/1/failures/couldNotConnect --> | 607 <!-- claim: results/load-dry-run-health.json /steps/1/failures/closedWithoutReply --> |
| 4,000 <!-- claim: results/load-dry-run-health.json /steps/2/perSecond --> | 0.06 <!-- claim: results/load-dry-run-health.json /steps/2/lateMillis/p50 --> | 22.64 <!-- claim: results/load-dry-run-health.json /steps/2/lateMillis/p99 --> | 68.4 <!-- claim: results/load-dry-run-health.json /steps/2/lateMillis/max --> | 211 <!-- claim: results/load-dry-run-health.json /steps/2/connectionsOpened --> | 69 <!-- claim: results/load-dry-run-health.json /steps/2/failures/couldNotConnect --> | 211 <!-- claim: results/load-dry-run-health.json /steps/2/failures/closedWithoutReply --> |

- **In this run, no: every rate broke the 1 ms limit.** The median was fine, so these are stalls and not a client that is too
  slow. A separate thread that only slept and woke 1,000 times a second was more than 1 ms late on 9.7% of its wakes
  over the same 38 s, so the Mac was stalling everything (a one-off check with no saved file).
- **When the Mac was quieter, yes.** In a later dry run 4,000 a second went out with a p99 of 0.13 ms late and nothing failed,
  though 1,000 and 2,000 a second, just before, were 3 to 4 ms late. That run was not saved.
- **The client uses little:** 0.23 <!-- claim: results/load-dry-run-health.json /steps/1/clientCores --> of a core at most.
- **A stall causes failures by itself.** At 2,000 a second, after a stall of about 0.2 s, the requests that had fallen due
  all went out at once and found few free connections. Some could not connect and many were closed without a reply.
  Both the queue of 50 for new connections and the cap of 200 (DECISIONS.md, entries 25 and 32) can do this, and this
  run cannot say how much each did.

### Do the checks still pass?

`./pfx verify --out results/verify-step5.json`: A* against Dijkstra differ on 0 <!-- claim: results/verify-step5.json /mismatches --> pairs, Dijkstra against the separate one on
0 <!-- claim: results/verify-step5.json /plainDijkstra/mismatches -->, and 0 <!-- claim: results/verify-step5.json /golden/failed --> golden routes are off. A* examined 22,961,444 <!-- claim: results/verify-step5.json /work/astarNodesExamined --> nodes, as before: the search
has not changed.

**Planted bugs,** run in three lists as in step 4: 22 planted, 22 caught, 18 distinct code changes.

| List | Planted | Caught | Distinct code changes |
|---|---|---|---|
| 1 | 8 <!-- claim: results/planted-bugs-step5-1.json /planted --> | 8 <!-- claim: results/planted-bugs-step5-1.json /caught --> | 6 <!-- claim: results/planted-bugs-step5-1.json /distinctCodeChanges --> |
| 2 | 7 <!-- claim: results/planted-bugs-step5-2.json /planted --> | 7 <!-- claim: results/planted-bugs-step5-2.json /caught --> | 6 <!-- claim: results/planted-bugs-step5-2.json /distinctCodeChanges --> |
| 3 | 7 <!-- claim: results/planted-bugs-step5-3.json /planted --> | 7 <!-- claim: results/planted-bugs-step5-3.json /caught --> | 6 <!-- claim: results/planted-bugs-step5-3.json /distinctCodeChanges --> |

The four new ones are in the load test: latency counted from when a request was sent; each request waiting for
the reply before it; wrong answers not counted; and a regression check that does not need the slowed build to
fail.

## The map page

Sizes, compression and drawing are in `results/map-page-build.json`, which says how each was measured. All on this Mac, with other apps open: indicative
figures, not benchmarks.

| What | Middle | p95 | Largest |
|---|---|---|---|
| Route reply with its path | 20,089 <!-- claim: results/map-page-build.json /compression/bytes/p50 --> bytes | 41,681 <!-- claim: results/map-page-build.json /compression/bytes/p95 --> | 63,498 <!-- claim: results/map-page-build.json /compression/bytes/max --> |
| The same, compressed | 5,964 <!-- claim: results/map-page-build.json /compression/gzipBytes/p50 --> bytes | 12,630 <!-- claim: results/map-page-build.json /compression/gzipBytes/p95 --> | 19,002 <!-- claim: results/map-page-build.json /compression/gzipBytes/max --> |
| Time to compress it | 0.46 <!-- claim: results/map-page-build.json /compression/millis/p50 --> ms | 2.0 <!-- claim: results/map-page-build.json /compression/millis/p95 --> ms | 27 <!-- claim: results/map-page-build.json /compression/millis/max --> ms |

I did not look into why the slowest took so much longer than the rest. Cloud Run's processor will be slower than this one; by how much is unknown.

**Drawing,** in the first look (see [the dark map](#the-dark-map)), while zooming from the streets to the CBD: 7.9 <!-- claim: results/map-page-build.json /drawing/laptop1440x900/middleMillis --> ms of the page's own code for the middle frame at 1440 by 900. A real phone has not been measured.

### Do the checks still pass?

`./pfx verify --out results/verify-map.json`: A* against Dijkstra differ on 0 <!-- claim: results/verify-map.json /mismatches --> pairs, Dijkstra against the separate one on
0 <!-- claim: results/verify-map.json /plainDijkstra/mismatches -->, and 0 <!-- claim: results/verify-map.json /golden/failed --> golden routes are off. A* examined 22,961,444 <!-- claim: results/verify-map.json /work/astarNodesExamined --> nodes, as before: the search has not
changed.

**Planted bugs,** in three lists run at the same time as in step 4: 28 planted, 28 caught.

| List | Planted | Caught | Distinct code changes |
|---|---|---|---|
| 1 | 10 <!-- claim: results/planted-bugs-map-1.json /planted --> | 10 <!-- claim: results/planted-bugs-map-1.json /caught --> | 8 <!-- claim: results/planted-bugs-map-1.json /distinctCodeChanges --> |
| 2 | 9 <!-- claim: results/planted-bugs-map-2.json /planted --> | 9 <!-- claim: results/planted-bugs-map-2.json /caught --> | 8 <!-- claim: results/planted-bugs-map-2.json /distinctCodeChanges --> |
| 3 | 9 <!-- claim: results/planted-bugs-map-3.json /planted --> | 9 <!-- claim: results/planted-bugs-map-3.json /caught --> | 8 <!-- claim: results/planted-bugs-map-3.json /distinctCodeChanges --> |

The six new ones: a coordinate in the log; one limit shared by all visitors; a visitor choosing their own address with a forged header; a daily count that
never goes up; a refusal the page may not read; and any other site being allowed to ask.

**The page's own tests** were tried the same way by hand, on copies with one thing broken: pinch ignored, pinch about the wrong place, Enter doing
nothing, up going south, "same fastest time" always said, keyboard focus lost, names allowed to overlap, the font not allowed, no second try
when the server is starting, and roads simplified too much. All ten were caught. No result file was kept for these.

## The dark map

From `results/map-dark.json`, which says how each was measured. All on this Mac, with other apps open: indicative figures, not benchmarks.

**Sizes** are in [DECISIONS.md](DECISIONS.md), entries 52 to 55.

**Routes against the roads drawn:** across all 400 <!-- claim: results/map-dark.json /routesToRoadsDrawn/routes --> random routes on the whole map, checked every 5 m or less, the farthest any was from a drawn road is
2.26 <!-- claim: results/map-dark.json /routesToRoadsDrawn/farthestMetres --> m. A separate check of 400 other routes during review had found 2.3 m at most.

### Drawing speed, before and after

Names are now worked out as the map moves, so both pages were timed in turn, twice each, by the same script in headless Chrome. The figures are milliseconds in the page's own
code for a frame, the worse of the two runs. A screen that redraws 60 times a second allows 16.7. The long route runs from near Gawler towards Willunga.

| | Middle, before | p95 | Slowest | Middle, after | p95 | Slowest |
|---|---|---|---|---|---|---|
| Zooming from the whole map to the streets, computer | 6.8 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/before/middleMillis --> | 17.4 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/before/p95Millis --> | 21.7 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/before/slowestMillis --> | 1.9 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/after/middleMillis --> | 3.1 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/after/p95Millis --> | 13.4 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/after/slowestMillis --> |
| Dragging among the streets, computer | 1 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/before/middleMillis --> | 2.3 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/before/p95Millis --> | 3.1 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/before/slowestMillis --> | 1.3 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/after/middleMillis --> | 8.3 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/after/p95Millis --> | 12.5 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/after/slowestMillis --> |
| Dragging the whole map with a long route, computer | 2.6 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteWholeMap/before/middleMillis --> | 2.8 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteWholeMap/before/p95Millis --> | 3.4 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteWholeMap/before/slowestMillis --> | 2.5 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteWholeMap/after/middleMillis --> | 4.3 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteWholeMap/after/p95Millis --> | 10.4 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteWholeMap/after/slowestMillis --> |
| Dragging the suburbs with a long route, computer | 2.1 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteSuburbs/before/middleMillis --> | 3.5 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteSuburbs/before/p95Millis --> | 5.2 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteSuburbs/before/slowestMillis --> | 1.5 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteSuburbs/after/middleMillis --> | 2.5 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteSuburbs/after/p95Millis --> | 2.9 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragLongRouteSuburbs/after/slowestMillis --> |
| Zooming from the whole map to the streets, phone-sized | 12.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/before/middleMillis --> | 18.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/before/p95Millis --> | 28.2 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/before/slowestMillis --> | 1.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/middleMillis --> | 4.7 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/p95Millis --> | 12.1 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/slowestMillis --> |
| Dragging among the streets, phone-sized | 0.9 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/before/middleMillis --> | 1.4 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/before/p95Millis --> | 1.8 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/before/slowestMillis --> | 0.8 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/after/middleMillis --> | 3.2 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/after/p95Millis --> | 4.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/after/slowestMillis --> |
| Dragging the whole map with a long route, phone-sized | 3.4 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/before/middleMillis --> | 4.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/before/p95Millis --> | 4.4 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/before/slowestMillis --> | 3.7 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/after/middleMillis --> | 6.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/after/p95Millis --> | 7.3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/after/slowestMillis --> |
| Dragging the suburbs with a long route, phone-sized | 1.9 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/before/middleMillis --> | 2.4 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/before/p95Millis --> | 3 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/before/slowestMillis --> | 2.1 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/after/middleMillis --> | 4.5 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/after/p95Millis --> | 6.9 <!-- claim: results/map-dark.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/after/slowestMillis --> |

- **Zooming is faster.** The new page draws about 110 frames where the old drew 40, some of them only to fade names, so the middles are not quite like for like. But even its p95,
  3.1 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/after/p95Millis --> ms on the computer screen, is under the old middle, 6.8 <!-- claim: results/map-dark.json /drawing/laptop1440x900/zoomIn/before/middleMillis -->. The likely reason is that roads are no longer wobbled or drawn twice; I did not test that.
- **Dragging takes about as long as before** in the middle frame, at most 0.3 ms longer. Its slower frames take longer than they did, probably the ones that look for new names, ten a second.
- **No frame of the page's own code went over the limit** in these runs. An earlier pair of runs, before Adelaide's name was kept in the CBD with a route, had one frame of 22.7 ms while zooming in. I did not
  find out why, and its file was replaced by these.
- **One pause is outside these frames:** the first time the zoom nears the streets, unpacking their names took up to 45 <!-- claim: results/map-dark.json /drawing/namesFileReady/worstMillis --> ms, or 71 <!-- claim: results/map-dark.json /drawing/namesFileReady/worstSlowed4TimesMillis --> with the processor slowed 4 times.
- **The first version was clearly slower** and was fixed before this: it looked through every name in every frame, at 4.2 <!-- claim: results/map-dark.json /drawing/searchedEveryFrame/dragStreetsMiddleMillis --> ms for the middle frame among the streets.
- **Not measured:** a real phone, and the browser's own painting. The "phone-sized" rows are this Mac with Chrome asked to slow the processor 4 times.

### Do the checks still pass?

`./pfx verify --out results/verify-map-dark.json`: A* against Dijkstra differ on 0 <!-- claim: results/verify-map-dark.json /mismatches --> pairs, Dijkstra against the separate one on 0 <!-- claim: results/verify-map-dark.json /plainDijkstra/mismatches -->, and 0 <!-- claim: results/verify-map-dark.json /golden/failed --> golden routes
are off. A* examined 22,961,444 <!-- claim: results/verify-map-dark.json /work/astarNodesExamined --> nodes, the same as before: the search has not changed.

**Planted bugs,** the same 28 as before in three lists run at the same time:

| List | Planted | Caught | Distinct code changes |
|---|---|---|---|
| 1 | 10 <!-- claim: results/planted-bugs-map-dark-1.json /planted --> | 10 <!-- claim: results/planted-bugs-map-dark-1.json /caught --> | 8 <!-- claim: results/planted-bugs-map-dark-1.json /distinctCodeChanges --> |
| 2 | 9 <!-- claim: results/planted-bugs-map-dark-2.json /planted --> | 9 <!-- claim: results/planted-bugs-map-dark-2.json /caught --> | 8 <!-- claim: results/planted-bugs-map-dark-2.json /distinctCodeChanges --> |
| 3 | 9 <!-- claim: results/planted-bugs-map-dark-3.json /planted --> | 9 <!-- claim: results/planted-bugs-map-dark-3.json /caught --> | 8 <!-- claim: results/planted-bugs-map-dark-3.json /distinctCodeChanges --> |

**The page's own tests** were tried the same way on copies, by a throwaway script, with eight bugs: town names hidden by a route; every name kept with a route; names allowed
over the route; 30 names on a computer; a name allowed back at once; names allowed to touch; the map drawn about 4.5 m out; and the old caution. All eight were
caught, and the same tests passed with nothing broken. No result file was kept for these.

## The new look

From `results/map-redesign.json`, which says how each was measured. All on this Mac, with other apps open: indicative figures, not benchmarks. *Before* is the dark map, as merged in pull request 9.

**Download on opening the page:** 744,387 <!-- claim: results/map-redesign.json /download/before/atStart --> bytes before, 795,098 <!-- claim: results/map-redesign.json /download/after/atStart --> after, with the text files compressed. Calculated from the files the page asked for, not measured on the live site. The street names,
473,792 <!-- claim: results/map-redesign.json /download/namesLater/streetNamesBytes --> bytes, and the main roads' names, 58,329 <!-- claim: results/map-redesign.json /download/namesLater/roadNamesBytes --> bytes, come later, and only if they are needed.

### Drawing speed, before and after

As for the dark map: milliseconds in the page's own code for a frame, the worse of two runs, both pages timed in turn by the same script. A screen that redraws 60 times a second allows 16.7. The same 94.4 km route was given to both pages.

| | Middle, before | p95 | Slowest | Middle, after | p95 | Slowest |
|---|---|---|---|---|---|---|
| Zooming from the whole map to the streets, computer | 2 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/zoomIn/before/middleMillis --> | 3.4 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/zoomIn/before/p95Millis --> | 5.1 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/zoomIn/before/slowestMillis --> | 2.6 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/zoomIn/after/middleMillis --> | 3.8 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/zoomIn/after/p95Millis --> | 7.1 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/zoomIn/after/slowestMillis --> |
| Dragging among the streets, computer | 1.6 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragStreets/before/middleMillis --> | 10.2 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragStreets/before/p95Millis --> | 11.8 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragStreets/before/slowestMillis --> | 2.5 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragStreets/after/middleMillis --> | 8.7 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragStreets/after/p95Millis --> | 14.1 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragStreets/after/slowestMillis --> |
| Dragging the whole map with a long route, computer | 2.4 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteWholeMap/before/middleMillis --> | 3 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteWholeMap/before/p95Millis --> | 4.6 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteWholeMap/before/slowestMillis --> | 3 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteWholeMap/after/middleMillis --> | 4.5 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteWholeMap/after/p95Millis --> | 11 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteWholeMap/after/slowestMillis --> |
| Dragging the suburbs with a long route, computer | 3 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteSuburbs/before/middleMillis --> | 3.3 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteSuburbs/before/p95Millis --> | 3.5 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteSuburbs/before/slowestMillis --> | 3.7 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteSuburbs/after/middleMillis --> | 4.6 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteSuburbs/after/p95Millis --> | 11.7 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/dragLongRouteSuburbs/after/slowestMillis --> |
| Zooming from the whole map to the streets, phone-sized | 1.8 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/before/middleMillis --> | 4 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/before/p95Millis --> | 15.1 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/before/slowestMillis --> | 3.2 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/middleMillis --> | 6.4 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/p95Millis --> | 16.6 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/slowestMillis --> |
| Dragging among the streets, phone-sized | 1.1 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/before/middleMillis --> | 7.1 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/before/p95Millis --> | 9.3 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/before/slowestMillis --> | 2.4 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/after/middleMillis --> | 9.9 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/after/p95Millis --> | 11 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragStreets/after/slowestMillis --> |
| Dragging the whole map with a long route, phone-sized | 3.6 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/before/middleMillis --> | 4.2 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/before/p95Millis --> | 4.7 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/before/slowestMillis --> | 5.3 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/after/middleMillis --> | 8.4 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/after/p95Millis --> | 9 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteWholeMap/after/slowestMillis --> |
| Dragging the suburbs with a long route, phone-sized | 2 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/before/middleMillis --> | 2.5 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/before/p95Millis --> | 2.8 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/before/slowestMillis --> | 2.6 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/after/middleMillis --> | 4.1 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/after/p95Millis --> | 4.5 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/dragLongRouteSuburbs/after/slowestMillis --> |

| New page only | Middle | p95 | Slowest |
|---|---|---|---|
| Following at 1x, computer | 1.3 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/following/after/middleMillis --> | 3.9 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/following/after/p95Millis --> | 5 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/following/after/slowestMillis --> |
| Following at 4x, computer | 1.5 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/followingAt4x/after/middleMillis --> | 4.8 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/followingAt4x/after/p95Millis --> | 6.8 <!-- claim: results/map-redesign.json /drawing/laptop1440x900/followingAt4x/after/slowestMillis --> |
| Following at 1x, phone-sized | 2.4 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/following/after/middleMillis --> | 8.5 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/following/after/p95Millis --> | 10.8 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/following/after/slowestMillis --> |
| Following at 4x, phone-sized | 2.5 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/followingAt4x/after/middleMillis --> | 8.2 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/followingAt4x/after/p95Millis --> | 9.3 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/followingAt4x/after/slowestMillis --> |

- **The new page is a little slower to draw,** by at most 1.7 ms in the middle frame. I did not look into why. No frame went over the limit, but the slowest, 16.6 <!-- claim: results/map-redesign.json /drawing/phoneSizedProcessorSlowed4Times/zoomIn/after/slowestMillis --> ms, only just fitted.
- The *before* figures differ from those in the last section because the script and the route are new.
- **Not measured:** a real phone, and the browser's own painting. The "phone-sized" rows are this Mac with Chrome asked to slow the processor 4 times. The page was also tried by hand in Safari in the iPhone simulator, which found three faults, all fixed.

### Names of the roads on a route

From `results/road-names.json`. The page's names were compared with the OpenStreetMap download the graph was built from. **The right name** is that of the nearest road in the download, looked up every 25 m along the route, if it is within 2 m. Where roads meet, any within
0.3 m of the nearest counts. The figures are shares of the distance of 150 random routes.

| | Wrong name | Left blank |
|---|---|---|
| First 150 routes, before | 0.6 <!-- claim: results/road-names.json /tunedOn/before/wrongPercent -->% | 12.8 <!-- claim: results/road-names.json /tunedOn/before/blankPercent -->% |
| The same, after | 0.6 <!-- claim: results/road-names.json /tunedOn/after/wrongPercent -->% | 8.1 <!-- claim: results/road-names.json /tunedOn/after/blankPercent -->% |
| 150 new routes, before | 0.6 <!-- claim: results/road-names.json /newRoutes/before/wrongPercent -->% | 13.1 <!-- claim: results/road-names.json /newRoutes/before/blankPercent -->% |
| The same, after | 0.6 <!-- claim: results/road-names.json /newRoutes/after/wrongPercent -->% | 8.3 <!-- claim: results/road-names.json /newRoutes/after/blankPercent -->% |

*After* is the rule for long gaps in [DECISIONS.md](DECISIONS.md), entry 59. It was set on the first routes only. Some blanks are right: on the new routes, 0.9 <!-- claim: results/road-names.json /newRoutes/after/percent/blankAndHasNone -->% of the distance has no name in the download either.
To measure again: `node scripts/road_names.mjs --seed 2028`.

### Do the checks still pass?

`./pfx verify --out results/verify-map-redesign.json`: A* against Dijkstra differ on 0 <!-- claim: results/verify-map-redesign.json /mismatches --> pairs, Dijkstra against the separate one on 0 <!-- claim: results/verify-map-redesign.json /plainDijkstra/mismatches -->, and 0 <!-- claim: results/verify-map-redesign.json /golden/failed --> golden routes
are off. A* examined 22,961,444 <!-- claim: results/verify-map-redesign.json /work/astarNodesExamined --> nodes, the same as before. No Java changed, so the 28 bugs in the Java code were not planted again.
(Note, 31 December 2026: not all 28 are in Java code. Two are in Python scripts and one is in this file.)

**Planted bugs in the page:** 24 <!-- claim: results/planted-bugs-map-redesign.json /planted --> planted, 24 <!-- claim: results/planted-bugs-map-redesign.json /caught --> caught, one at a time on copies, by a throwaway script. Each named test was also run without the bug, and passed. They are listed in `results/planted-bugs-map-redesign.json`.

## The image for going live

From `results/container.json`: the image from `Dockerfile`, held to 512 MB and 1 processor in Docker on this Mac. **These are not Cloud Run figures.** Its processor, its start and its network are different, and nothing has run there.

| | |
|---|---|
| Image, compressed, for Cloud Run's kind of processor (amd64) | 85.6 <!-- claim: results/container.json /image/amd64/compressedBytes /1e6 --> MB |
| The same, unpacked | 228 <!-- claim: results/container.json /image/amd64/unpackedBytes /1e6 --> MB |
| Start until it answers, middle of 10 | 611 <!-- claim: results/container.json /untilItAnswersMs/median --> ms |
| Slowest of the 10 | 762 <!-- claim: results/container.json /untilItAnswersMs/slowest --> ms |
| Most memory the program held, just started | 105 <!-- claim: results/container.json /afterStarting/programPeakMb --> MB |
| Most memory the program held, after 1,500 searches | 131 <!-- claim: results/container.json /after1500Searches/programPeakMb --> MB |
| Time to stop | 219 <!-- claim: results/container.json /stopMs --> ms |

- **Start** is counted from the `docker run` command, so it includes Docker's own work. The image was already on the Mac.
- **Memory** is the program's own peak as Linux reports it. All but the size was measured with the arm64 image, because this Mac would only imitate amd64.
- **The 1,500 searches** were the 20 golden routes in turn, both searches, with their paths, at 5 a second. That is the real daily limit, reached with a real clock: search 1,501 was refused.

**Checked in the container:** the 20 golden routes to the millisecond; another site refused; too large, garbled and random requests refused; the limits for one visitor, for everyone and for the day; a forged address in front of the real one; no
coordinate or address in the log; the program running as user 10001, unable to write to its own folder; and the page built for GitHub Pages getting a route from it in headless Chrome.
**A wrong graph** stops the image build at the checksum. To run them again: `node --test --test-timeout=600000 src/test/go-live/container.test.mjs`.

**Planted bugs:** 28 <!-- claim: results/planted-bugs-daily-limit.json /planted --> planted bugs, 24 <!-- claim: results/planted-bugs-daily-limit.json /distinctCodeChanges --> of them distinct code changes, and all 28 <!-- claim: results/planted-bugs-daily-limit.json /caught --> caught. This ran on 31 December 2026 on a clean copy of `f5a6994`,
after the daily limit changed. The run in `results/planted-bugs-go-live.json` tested the commit before that change.

`./pfx verify --out results/verify-daily-limit.json`, on a clean copy of the same commit: 0 <!-- claim: results/verify-daily-limit.json /mismatches --> differences between A* and Dijkstra, and 0 <!-- claim: results/verify-daily-limit.json /golden/failed --> golden routes off.
