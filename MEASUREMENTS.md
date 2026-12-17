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

Claude's notes on it:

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
slow routes than on typical ones, so I have not found what about these routes makes A* save less.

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
The profile puts less of A* in the estimate than the controls in part 3 imply. I trust the controls: each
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

**Against Claude's guess** (written above before measuring): the arithmetic is most of the extra cost
per node, as guessed. On A*'s slowest routes it examines most of the nodes Dijkstra does, though not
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

#### Result

- **When and where:** 2026-12-17. "Before" is commit `0e0d4de` (great-circle estimate), "after" is
  commit `97a4b8b` (chord). Same Mac, JDK, graph files, seed and pairs.
- **Conditions:** **on battery power**, unlike the earlier runs in this file, with other apps open and
  the load average stamped in each result. Before and after runs alternated, one JVM each. The "before"
  medians are close to step 2's, which were taken on mains power.
- **Commands,** three times each:

```bash
./pfx query-bench --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph --pairs 1000 --warmup 200 --rounds 3 --seed 1 --out results/query-time-before-N.json
./pfx query-bench --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph --pairs 1000 --warmup 200 --rounds 3 --seed 1 --out results/query-time-chord-N.json
./pfx astar-study --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph --out results/astar-study-chord-N.json
```

The first is run in a checkout of `0e0d4de`, the other two here. Milliseconds, `query-bench`:

| ms | Before, run 1 | run 2 | run 3 | After, run 1 | run 2 | run 3 |
|---|---|---|---|---|---|---|
| Merged, A*, median | 1.73 <!-- claim: results/query-time-before-1.json /graphs/merged/astar/medianMillis --> | 1.72 <!-- claim: results/query-time-before-2.json /graphs/merged/astar/medianMillis --> | 1.73 <!-- claim: results/query-time-before-3.json /graphs/merged/astar/medianMillis --> | 1.40 <!-- claim: results/query-time-chord-1.json /graphs/merged/astar/medianMillis --> | 1.37 <!-- claim: results/query-time-chord-2.json /graphs/merged/astar/medianMillis --> | 1.33 <!-- claim: results/query-time-chord-3.json /graphs/merged/astar/medianMillis --> |
| Merged, A*, 95th percentile | 5.22 <!-- claim: results/query-time-before-1.json /graphs/merged/astar/p95Millis --> | 5.17 <!-- claim: results/query-time-before-2.json /graphs/merged/astar/p95Millis --> | 5.19 <!-- claim: results/query-time-before-3.json /graphs/merged/astar/p95Millis --> | 4.30 <!-- claim: results/query-time-chord-1.json /graphs/merged/astar/p95Millis --> | 4.23 <!-- claim: results/query-time-chord-2.json /graphs/merged/astar/p95Millis --> | 4.09 <!-- claim: results/query-time-chord-3.json /graphs/merged/astar/p95Millis --> |
| Merged, Dijkstra, median | 2.82 <!-- claim: results/query-time-before-1.json /graphs/merged/dijkstra/medianMillis --> | 2.77 <!-- claim: results/query-time-before-2.json /graphs/merged/dijkstra/medianMillis --> | 2.79 <!-- claim: results/query-time-before-3.json /graphs/merged/dijkstra/medianMillis --> | 2.63 <!-- claim: results/query-time-chord-1.json /graphs/merged/dijkstra/medianMillis --> | 2.60 <!-- claim: results/query-time-chord-2.json /graphs/merged/dijkstra/medianMillis --> | 2.52 <!-- claim: results/query-time-chord-3.json /graphs/merged/dijkstra/medianMillis --> |
| Merged, Dijkstra, 95th percentile | 5.14 <!-- claim: results/query-time-before-1.json /graphs/merged/dijkstra/p95Millis --> | 5.07 <!-- claim: results/query-time-before-2.json /graphs/merged/dijkstra/p95Millis --> | 5.08 <!-- claim: results/query-time-before-3.json /graphs/merged/dijkstra/p95Millis --> | 4.82 <!-- claim: results/query-time-chord-1.json /graphs/merged/dijkstra/p95Millis --> | 4.73 <!-- claim: results/query-time-chord-2.json /graphs/merged/dijkstra/p95Millis --> | 4.61 <!-- claim: results/query-time-chord-3.json /graphs/merged/dijkstra/p95Millis --> |
| Unmerged, A*, median | 8.09 <!-- claim: results/query-time-before-1.json /graphs/unmerged/astar/medianMillis --> | 8.05 <!-- claim: results/query-time-before-2.json /graphs/unmerged/astar/medianMillis --> | 8.06 <!-- claim: results/query-time-before-3.json /graphs/unmerged/astar/medianMillis --> | 6.02 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/astar/medianMillis --> | 6.03 <!-- claim: results/query-time-chord-2.json /graphs/unmerged/astar/medianMillis --> | 5.83 <!-- claim: results/query-time-chord-3.json /graphs/unmerged/astar/medianMillis --> |
| Unmerged, A*, 95th percentile | 25.34 <!-- claim: results/query-time-before-1.json /graphs/unmerged/astar/p95Millis --> | 25.39 <!-- claim: results/query-time-before-2.json /graphs/unmerged/astar/p95Millis --> | 25.35 <!-- claim: results/query-time-before-3.json /graphs/unmerged/astar/p95Millis --> | 19.48 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/astar/p95Millis --> | 19.19 <!-- claim: results/query-time-chord-2.json /graphs/unmerged/astar/p95Millis --> | 18.63 <!-- claim: results/query-time-chord-3.json /graphs/unmerged/astar/p95Millis --> |
| Unmerged, Dijkstra, median | 12.35 <!-- claim: results/query-time-before-1.json /graphs/unmerged/dijkstra/medianMillis --> | 12.23 <!-- claim: results/query-time-before-2.json /graphs/unmerged/dijkstra/medianMillis --> | 12.19 <!-- claim: results/query-time-before-3.json /graphs/unmerged/dijkstra/medianMillis --> | 11.23 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/dijkstra/medianMillis --> | 11.31 <!-- claim: results/query-time-chord-2.json /graphs/unmerged/dijkstra/medianMillis --> | 10.98 <!-- claim: results/query-time-chord-3.json /graphs/unmerged/dijkstra/medianMillis --> |
| Unmerged, Dijkstra, 95th percentile | 24.32 <!-- claim: results/query-time-before-1.json /graphs/unmerged/dijkstra/p95Millis --> | 24.33 <!-- claim: results/query-time-before-2.json /graphs/unmerged/dijkstra/p95Millis --> | 24.14 <!-- claim: results/query-time-before-3.json /graphs/unmerged/dijkstra/p95Millis --> | 22.10 <!-- claim: results/query-time-chord-1.json /graphs/unmerged/dijkstra/p95Millis --> | 22.38 <!-- claim: results/query-time-chord-2.json /graphs/unmerged/dijkstra/p95Millis --> | 21.84 <!-- claim: results/query-time-chord-3.json /graphs/unmerged/dijkstra/p95Millis --> |

**Against the prediction.** A* on the graph with every shape point kept was predicted at about 7.1 ms
and took 6.02, 6.03 and 5.83 ms (table above): 25 to 28% under the runs before, where 15% was
predicted. Part of that is not A*'s doing. Dijkstra's code did not change, yet its medians fell by 6
to 10% as well. Timed alone, in a JVM that never ran A*, Dijkstra took the same time in the old and new
builds (a one-off run on other pairs, not saved). That points to sharing a JVM, and its one compiled
search loop, with the old estimate. Measured against Dijkstra in the same run (A* median ÷ Dijkstra median),
A* improved by 13 to 15% on the merged graph, as the study had suggested, and 18 to 20% with every
shape point kept. Why the second is larger was not investigated, and A* alone in its own JVM was not
measured.

At the 95th percentile A* is now faster than Dijkstra on both graphs, which closes step 2's third
surprise.

**Both estimates in one run, `astar-study`,** merged graph:

| ms unless said | Run 1 | Run 2 | Run 3 |
|---|---|---|---|
| All pairs, median: Dijkstra | 2.59 <!-- claim: results/astar-study-chord-1.json /groups/all/medianMillis/dijkstra --> | 2.66 <!-- claim: results/astar-study-chord-2.json /groups/all/medianMillis/dijkstra --> | 2.68 <!-- claim: results/astar-study-chord-3.json /groups/all/medianMillis/dijkstra --> |
| All pairs, median: A* before | 1.76 <!-- claim: results/astar-study-chord-1.json /groups/all/medianMillis/astarGreatCircle --> | 1.78 <!-- claim: results/astar-study-chord-2.json /groups/all/medianMillis/astarGreatCircle --> | 1.79 <!-- claim: results/astar-study-chord-3.json /groups/all/medianMillis/astarGreatCircle --> |
| All pairs, median: A* after | 1.40 <!-- claim: results/astar-study-chord-1.json /groups/all/medianMillis/astarChord --> | 1.41 <!-- claim: results/astar-study-chord-2.json /groups/all/medianMillis/astarChord --> | 1.41 <!-- claim: results/astar-study-chord-3.json /groups/all/medianMillis/astarChord --> |
| All pairs, 95th percentile: Dijkstra | 4.76 <!-- claim: results/astar-study-chord-1.json /groups/all/p95Millis/dijkstra --> | 4.87 <!-- claim: results/astar-study-chord-2.json /groups/all/p95Millis/dijkstra --> | 4.89 <!-- claim: results/astar-study-chord-3.json /groups/all/p95Millis/dijkstra --> |
| All pairs, 95th percentile: A* before | 5.25 <!-- claim: results/astar-study-chord-1.json /groups/all/p95Millis/astarGreatCircle --> | 5.31 <!-- claim: results/astar-study-chord-2.json /groups/all/p95Millis/astarGreatCircle --> | 5.34 <!-- claim: results/astar-study-chord-3.json /groups/all/p95Millis/astarGreatCircle --> |
| All pairs, 95th percentile: A* after | 4.26 <!-- claim: results/astar-study-chord-1.json /groups/all/p95Millis/astarChord --> | 4.33 <!-- claim: results/astar-study-chord-2.json /groups/all/p95Millis/astarChord --> | 4.32 <!-- claim: results/astar-study-chord-3.json /groups/all/p95Millis/astarChord --> |
| All pairs: pairs where A* before is slower than Dijkstra | 236 <!-- claim: results/astar-study-chord-1.json /groups/all/pairsWhereAstarGreatCircleSlower --> | 218 <!-- claim: results/astar-study-chord-2.json /groups/all/pairsWhereAstarGreatCircleSlower --> | 227 <!-- claim: results/astar-study-chord-3.json /groups/all/pairsWhereAstarGreatCircleSlower --> |
| All pairs: pairs where A* after is slower than Dijkstra | 41 <!-- claim: results/astar-study-chord-1.json /groups/all/pairsWhereAstarChordSlower --> | 40 <!-- claim: results/astar-study-chord-2.json /groups/all/pairsWhereAstarChordSlower --> | 38 <!-- claim: results/astar-study-chord-3.json /groups/all/pairsWhereAstarChordSlower --> |
| Old A*'s slowest 50, median: Dijkstra | 4.72 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/medianMillis/dijkstra --> | 4.83 <!-- claim: results/astar-study-chord-2.json /groups/astarSlowest/medianMillis/dijkstra --> | 4.87 <!-- claim: results/astar-study-chord-3.json /groups/astarSlowest/medianMillis/dijkstra --> |
| Old A*'s slowest 50, median: A* before | 5.66 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/medianMillis/astarGreatCircle --> | 5.75 <!-- claim: results/astar-study-chord-2.json /groups/astarSlowest/medianMillis/astarGreatCircle --> | 5.82 <!-- claim: results/astar-study-chord-3.json /groups/astarSlowest/medianMillis/astarGreatCircle --> |
| Old A*'s slowest 50, median: A* after | 4.59 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/medianMillis/astarChord --> | 4.68 <!-- claim: results/astar-study-chord-2.json /groups/astarSlowest/medianMillis/astarChord --> | 4.67 <!-- claim: results/astar-study-chord-3.json /groups/astarSlowest/medianMillis/astarChord --> |
| Old A*'s slowest 50: pairs where A* before is slower than Dijkstra | 50 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/pairsWhereAstarGreatCircleSlower --> | 50 <!-- claim: results/astar-study-chord-2.json /groups/astarSlowest/pairsWhereAstarGreatCircleSlower --> | 50 <!-- claim: results/astar-study-chord-3.json /groups/astarSlowest/pairsWhereAstarGreatCircleSlower --> |
| Old A*'s slowest 50: pairs where A* after is slower than Dijkstra | 29 <!-- claim: results/astar-study-chord-1.json /groups/astarSlowest/pairsWhereAstarChordSlower --> | 28 <!-- claim: results/astar-study-chord-2.json /groups/astarSlowest/pairsWhereAstarChordSlower --> | 27 <!-- claim: results/astar-study-chord-3.json /groups/astarSlowest/pairsWhereAstarChordSlower --> |
| All pairs, ns per node examined: A* before | 102 <!-- claim: results/astar-study-chord-1.json /groups/all/nanosPerNodeExamined/astarGreatCircle --> | 103 <!-- claim: results/astar-study-chord-2.json /groups/all/nanosPerNodeExamined/astarGreatCircle --> | 104 <!-- claim: results/astar-study-chord-3.json /groups/all/nanosPerNodeExamined/astarGreatCircle --> |
| All pairs, ns per node examined: A* after | 82 <!-- claim: results/astar-study-chord-1.json /groups/all/nanosPerNodeExamined/astarChord --> | 83 <!-- claim: results/astar-study-chord-2.json /groups/all/nanosPerNodeExamined/astarChord --> | 83 <!-- claim: results/astar-study-chord-3.json /groups/all/nanosPerNodeExamined/astarChord --> |

On the old A*'s slowest 50 pairs the new A* is only about level with Dijkstra, as part 6 above
expected: the chord removes most of the extra cost per node and saves no extra nodes.

**The chord never exceeds an edge's travel time.** `query-bench` checks every edge of both graphs:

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

**Planted bugs** on the same commit: 14 <!-- claim: results/planted-bugs-step3-chord.json /planted --> planted,
14 <!-- claim: results/planted-bugs-step3-chord.json /caught --> caught. The new one makes the chord one per cent too long, and
the edge test fails on it.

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
