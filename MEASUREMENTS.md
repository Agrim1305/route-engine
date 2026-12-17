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

### Not measured or not verified

- Query time, merged against unmerged. It needs the router (step 2), so the merge decision is open.
- That downloading again with the same date gives an identical file.
- That another machine builds a byte-identical graph. CI has never run: there is no GitHub repo yet.
- Running on a Java 21 JVM. The code is compiled for 21 but has only run on 25.
- Splitting into tiles against the real Overpass server (only against the test's local one).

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
