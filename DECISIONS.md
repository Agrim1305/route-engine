# Decisions

Each entry: what was chosen, what else was considered, and why.

## 1. Compile for Java 21, run on JDK 25
- **Chosen:** `--release 21` on the installed Temurin 25. CI runs Temurin 21.
- **Alternative:** install JDK 21 and use it everywhere.
- **Why:** the code is proven to build and pass on 21 (CI) with nothing extra to install locally.
  All local measurements are JDK 25 numbers and are labelled so; 25 does not pin virtual threads
  inside `synchronized` blocks and 21 does, so they may not carry over.

## 2. Library versions
- **Chosen:** JUnit 5.14.5, Jackson 2.23.1, picocli 4.7.7.
- **Alternative:** JUnit 6 and Jackson 3, both newer.
- **Why:** the brief asks for JUnit 5. Jackson 3 changes package names and nothing here needs it.

## 3. Python fetches and applies map rules; Java builds the graph
- **Chosen:** `scripts/prepare_data.py` downloads and applies the OpenStreetMap tag rules, then
  writes a plain list of directed road segments. Java does the connectivity cleanup, travel times,
  chain merging and binary file.
- **Alternative:** Python writes the binary graph (what the first plan said).
- **Why:** the A* estimate must be computed the same way as edge lengths, so there is now one
  distance function, in Java. The graph algorithms get JUnit tests, and the script stays small.

## 4. Which roads, and where
- **Chosen:** the box 35.35°S 138.43°E to 34.50°S 139.10°E. Motorway through residential including
  `unclassified`, plus `_link` roads. Roads closed to cars are dropped, the most specific of
  `motorcar`, `motor_vehicle`, `vehicle`, `access` winning.
- **Alternative:** the official Greater Adelaide statistical boundary; `service` and
  `living_street` roads too.
- **Why:** a box is exact and simple to repeat. The two extra classes are mostly car parks and
  shared zones. Ceiling: roads entirely outside the box are missing. (This
  first said roads leaving the box are cut off at its edge; they are kept whole.)

## 5. One snapshot of the map
- **Chosen:** every tile asks Overpass for the map as of one instant (`[date:]`, in the script), and
  each raw file's SHA-256 is recorded.
- **Alternative:** download "latest".
- **Why:** a later re-download should give the same roads, and tiles must not disagree at their
  edges. It depends on Overpass keeping history.

## 6. One-way rules
- **Chosen:** `oneway=yes/true/1` forward, `-1/reverse` backward, `no` both. Without a tag,
  roundabouts and motorways are one-way, as OpenStreetMap defines. `reversible` roads are dropped.
- **Alternative:** only honour explicit `oneway` tags, as the brief said.
- **Why:** otherwise routes go the wrong way round roundabouts. Time-of-day direction is not modelled.
- **Link roads** without the tag are two-way, because OpenStreetMap implies nothing for them. Every
  `motorway_link` in this download states its direction; some other link roads do not, so a
  forgotten tag there would allow wrong-way routing.

## 7. Speeds
- **Chosen:** the `maxspeed` tag (directional tags first); `AU:urban` = 50, `AU:rural` = 100; the
  lowest of a `;` list. Above 110 km/h or unreadable counts as a tag error. Otherwise by class:

  | Class | km/h | Its `_link` |
  |---|---|---|
  | motorway | 100 | 60 |
  | trunk | 80 | 50 |
  | primary, secondary, tertiary | 60 | 50 |
  | unclassified, residential | 50 | |

- **Alternative:** separate urban and rural defaults from land-use boundaries.
- **Why:** 50 and 60 are typical Adelaide street and arterial limits. Ceiling: untagged rural
  `unclassified` roads are often 80 or 100 in reality, so routes over them look slower than they are.
  A single bad tag would set the "fastest speed anywhere" and weaken A*, hence the 110 cap.

## 8. Travel times are whole milliseconds
- **Chosen:** each road segment is rounded up; a merged edge is the sum of its rounded segments.
- **Alternative:** floating point; or round a merged edge once.
- **Why:** A*, Dijkstra, merged and unmerged graphs can then be compared for exact equality.
  Cost: up to 1 ms too slow per segment.

## 9. Keep only the largest strongly connected part
- **Chosen:** drop any road you cannot both reach and leave.
- **Alternative:** keep everything and report "no route".
- **Why:** one-way traps and islands cut off by the box would make random pairs fail for reasons
  unrelated to the router. Unreachable pairs are tested separately on small hand-made graphs.

## 10. Merge chains of shape points, and let routes start mid-road
- **Chosen:** a point with one road in and one out, or the same two both ways, is folded into one edge
  that keeps its shape and the time from its start to each point. Merging continues across changes of
  speed or road class, because the time is summed segment by segment. A ring with no junction keeps one
  node. Routes can start and end at any folded point, so merging never changes an answer.
- **Alternatives:** every shape point a node (simpler, searches several times slower); merge but snap
  only to junctions (simple and fast, but refuses points that are on a road). Figures in
  MEASUREMENTS.md, step 2.
- **Why:** search time is what a service pays on every request. The cost is extra code in snapping and
  at both ends of a search, and it gave back the load-time and memory advantage.

## 11. Graph file
- **Chosen:** a small header, then raw little-endian `int` arrays; counts, offsets and the times along
  each edge are validated on load. Version 2 added those times.
- **Alternative:** a serialisation library; or compressing coordinates.
- **Why:** quick to load, easy to explain, nothing to add to the build.

## 12. Same graph file on every machine
- **Chosen:** `StrictMath` in the distance function.
- **Alternative:** `Math`, which is faster but may differ in the last bit between processors.
- **Why:** edge weights, and so the file's SHA-256, stay the same on a Mac and on CI. Revisit for
  the A* estimate in step 2 if profiling shows it matters. (Revisited: entry 17.)

## 13. Proving the checks work
- **Chosen:** quoted figures carry a `claim:` comment that a test compares with the saved JSON;
  `./pfx planted-bugs` breaks a throwaway copy of the code and requires the tests to fail.
- **Alternative:** trust that green tests mean something; a mutation-testing library.
- **Why:** a check that has never failed is unproven. A short hand-picked list is enough to read.

## 14. One search loop for Dijkstra and A*
The estimate described here was replaced in step 3; see entry 17.
- **Chosen:** best-first search with a binary heap of `long`s, stale entries skipped when popped, no
  closed set. A* adds `floor(straight-line distance / fastest speed in the graph)` in ms, using the
  same coordinates and distance function as edge lengths. Fresh arrays for every search.
- **Alternatives:** two separate implementations; a closed set; arrays reused between searches.
- **Why:** edge costs are whole milliseconds rounded up, so they are never below the straight-line
  time, which makes the floored estimate consistent except for floating-point rounding. Without a
  closed set, rounding cannot cost optimality anyway. Reusing arrays waits for profiling.
- **Limit:** A* and Dijkstra share this loop, so comparing them cannot catch a bug that changes both
  answers the same way. The golden routes and a separate, deliberately simple Dijkstra in the unit
  tests cover that; since step 3b `pfx verify` runs a separate one too. (This first said "a bug inside it"; a planted early stop showed that too strong.)

## 15. Snapping
- **Chosen:** the nearest node or shape point within 1 km, found through a grid of cells about 275 m
  across. A two-way road can be joined in either direction.
- **Alternative:** the nearest position along a road segment.
- **Why:** the brief asks for nearest-node snapping. Ceiling: on a long straight segment the nearest
  point can be some way from the true position. The 1 km limit is to a mapped point, so a few long
  straight stretches refuse a coordinate that is on the road. There is no notion of heading or side of
  the road.

## 16. What `pfx verify` checks
Checks were added in step 3b; see entry 21.
- **Chosen:** A* against Dijkstra on seeded random pairs of road points, mid-road included, requiring
  the same whole milliseconds; then 20 named routes within 1% of recorded times. Exit 0 passed, 1 a
  check failed, 2 it could not run.
- **Alternatives:** junction pairs only; a tolerance between the routers; expected times taken from a
  map service.
- **Why:** mid-road places run code that junction pairs never reach. The two routers share the weights,
  so any difference at all is a bug. The times are deterministic, so 1% only allows for trivial change;
  a new map download may need the golden times recorded again. Times from this engine detect change
  only; times from a map service would include traffic and lights, which are not modelled.

## 17. A*'s estimate is the chord
- **Chosen:** `floor(chord / fastest speed in the graph)` in ms. The chord is the straight line
  through the Earth between the two points. Each node's x, y, z is worked out once when the router is
  made (24 bytes a node), so an estimate needs no trigonometry.
- **Alternatives:** the great-circle distance used until step 3 (entry 14), which calls sines, cosines
  and an arcsine for every node reached; an equirectangular formula, which is only never too high with
  a correction that depends on latitude.
- **Why:** the step 3 study found that trigonometry was most of A*'s extra cost per node.
- **Why it cannot overestimate:** an edge's time is the sum of its segments' great-circle lengths, each
  at its own speed and rounded up. No segment is faster than the top speed, a chord is never longer
  than its arc, and the segments together are no shorter than the arc between the edge's ends. So an
  edge takes at least the chord between its ends at top speed. With the triangle inequality for
  straight lines and whole-millisecond edge times, the floored estimate is consistent. The chord is
  also shortened by one part in a million against rounding. A test checks every edge of the test
  graph, merged and unmerged, and `query-bench` reports the margin on every edge of both Adelaide
  graphs.
- **Deviation from the brief:** it asked for straight-line distance over the fastest speed. The first
  version took that to mean the distance over the ground; this is the line through the Earth,
  shorter by under 3 parts in 100,000 for points up to about 100 km apart (tested).
- **Same answer on every machine:** `Math.sqrt` is correctly rounded by the Java specification, and
  the x, y, z use `StrictMath`.

## 18. Segments of no length are kept
- **Found:** the two edges where the estimate equals the travel time, both 0 ms, are the two
  directions of one segment of Antonio Street (OpenStreetMap way 205715088). Its ends are two nodes,
  2156875297 and 13463361188, at one coordinate (-35.1600045, 138.5094406): a duplicated node. No
  other coordinate in the download is shared by two nodes (a one-off check of the raw file).
- **Chosen:** keep them.
- **Alternative:** the graph builder joins two nodes when a segment of no length connects them.
- **Why:** routing is unaffected. The road is two-way, so either node reaches the other in 0 ms, and
  the estimate is the same at both. The second node is on that way only, so merging chains folds it
  into a longer edge; the zero edge exists only in the unmerged graph, which is not what ships.
  Joining them would be new code and a new graph file, with every recorded size and hash to redo, for
  one segment. Nodes that share a coordinate without a segment between them should not be joined at
  all on that evidence: they may be roads that do not meet. The map is the better place to fix it,
  by an edit to OpenStreetMap, which is Agrim's call.

## 19. Before and after timings: one configuration to a process
- **Chosen:** `scripts/bench_isolated.sh` times Dijkstra, the old estimate and the chord on each graph
  in a JVM of its own, after an untimed pass over every pair, three runs with the order rotated. It
  starts only on mains power with other apps closed.
- **Alternative:** all routers in one JVM, taking turns pair by pair, as `query-bench` does by default
  and `astar-study` always does.
- **Why:** taking turns cancels drift, but the routers share one compiled search loop. In the first
  before and after runs, Dijkstra's code had not changed and it still came out faster after. The cost
  of separate processes is that drift between them is no longer cancelled; three rotated runs show
  how large it is.
- **Consequence:** a run has one Dijkstra time, so A*'s change "against Dijkstra" cancels to its direct
  change. What is reported is A*'s time as a share of Dijkstra's, before and after.

## 20. The top speed is checked when a graph is loaded
- **Chosen:** `Graph.load` requires chord metres × 3600 ≤ milliseconds × top speed for every leg between
  neighbouring points of every edge, in real numbers and with the chord A* uses, and a finite top speed.
  The file format is unchanged.
- **Alternatives:** trust the header; work the top speed out again on load; a checksum in the file.
- **Why:** A* is only correct if no road is faster than the top speed it uses. If that number is too low,
  routes can be wrong with no error, so a bad graph should fail when it loads. A checksum would catch a
  damaged file but not a builder that wrote the wrong speed, and it would change the file format. Working
  the speed out again would hide the fault instead of reporting it.

## 21. A stricter `pfx verify`
- **Chosen:** golden times must match to the millisecond on the graph file they were recorded on, known by
  its SHA-256, and within 1% on any other, which the output states. A tenth as many pairs again start and
  end on one edge. A separate, simple Dijkstra (`PlainDijkstra`) checks those and one random pair in
  twenty. Nothing to check is exit 2.
- **Alternatives:** 1% always; the separate
  Dijkstra on every pair; leaving it to the unit tests.
- **Why:** Travel times are whole milliseconds and do not vary between runs, so any difference on the same
  graph file comes from the code. A new map can change times for good reasons, so 1% is allowed there. A*
  and Dijkstra share one search loop, so comparing them cannot catch every bug in it; a separate Dijkstra
  can catch those. It is slow, so it checks only some of the pairs.

## 22. Licence
- **Chosen:** MIT for the code. Map data and graphs built from it stay under the ODbL.
- **Alternatives:** no licence; Apache 2.0; a
  copyleft licence.
- **Why:** This is a portfolio project meant to be read and reused. MIT is short, widely understood and asks
  only that the notice is kept.
