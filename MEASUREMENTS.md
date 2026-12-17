# Measurements

For every measurement: the prediction (written down first), the result, and what was surprising.

Results come from commands in this repo and are saved as JSON under `results/`, together with the
command, machine, JDK, power source, load average, date and commit. A figure followed by a `claim:`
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
6. **My first two explanations of an odd heap reading were wrong** (FAILURES.md, entry 3). The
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
   profiling (step 6), so that the prediction for that step stays blind.
4. **Merging no longer loads faster or uses less memory.** Storing times along each merged edge made
   the merged file bigger; it now loads about as fast as the unmerged one and holds more heap. Why the
   load time rose was not tested. Faster searching is what merging still buys.
5. These times hint at how much less work A* does than Dijkstra, which is a step 3 prediction, so that
   one is no longer fully blind. Node counts have not been looked at.

### Spot check against Google Maps (by hand)

Our times assume every road is driven at its speed limit or class default, with no traffic, traffic
lights or turn delays. The Google columns are typed in by hand by Agrim, not produced by a command, so
no check covers them. To compare like with like, set Google's departure time to late at night.

| Route | From | To | Our time | Our distance | Google time | Departure set in Google | Link |
|---|---|---|---|---|---|---|---|
| Victoria Square to Adelaide Airport | -34.92852,138.60070 | -34.93943,138.53453 | 7.3 min <!-- claim: results/spot-check.json /routes/0/seconds /60 --> | 6.8 km <!-- claim: results/spot-check.json /routes/0/meters /1000 --> | | 2:00 am, weekday | [open](https://www.google.com/maps/dir/?api=1&origin=-34.92852,138.60070&destination=-34.93943,138.53453&travelmode=driving) |
| Elizabeth to Noarlunga Centre | -34.71683,138.66885 | -35.13885,138.49693 | 45.8 min <!-- claim: results/spot-check.json /routes/1/seconds /60 --> | 55.4 km <!-- claim: results/spot-check.json /routes/1/meters /1000 --> | | 2:00 am, weekday | [open](https://www.google.com/maps/dir/?api=1&origin=-34.71683,138.66885&destination=-35.13885,138.49693&travelmode=driving) |
| Victoria Square to Mount Barker | -34.92852,138.60070 | -35.06661,138.85882 | 22.5 min <!-- claim: results/spot-check.json /routes/2/seconds /60 --> | 32.5 km <!-- claim: results/spot-check.json /routes/2/meters /1000 --> | | 2:00 am, weekday | [open](https://www.google.com/maps/dir/?api=1&origin=-34.92852,138.60070&destination=-35.06661,138.85882&travelmode=driving) |

These are the snapped points that were routed between. The airport destination is 236 m <!-- claim: results/spot-check.json /routes/0/toSnappedMeters -->
from the coordinate asked for in `golden/spot-check.json`, the nearest road in the graph.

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

No prediction was given for why A* is slower on the slowest routes. Claude's guess, written before
measuring: most of the extra cost is the estimate's arithmetic (a `StrictMath` haversine for every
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
both are shown. A* examined more of the network than predicted it would skip on the median pair; in
total it is close to the prediction.
