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

# Step 4: the HTTP service

Entries 23 to 31 were chosen on 2026-12-25, before the service was built. The command is `./pfx serve`, with
`--graph`, `--host`, `--port`, `--threads` and `--queue`. The search code does not change.

## 23. The JDK's own HTTP server
- **Chosen:** `com.sun.net.httpserver`, with `GET /route`, `GET /health` and `GET /metrics`.
- **Alternatives:** Javalin or Jetty; Spring Boot; Netty.
- **Why:** three read-only addresses need no framework. It adds no dependency, and its source for Java 21
  and 25 has what this design needs: settings for a cap on connections and for time limits on slow
  clients, and a stop that waits for running requests.
- **What it lacks, and what we do about it:**
  - By default it has no time limits and no cap on connections. **The limits are ours:** 10 s to send a
    request, 10 s to be answered, and 200 open connections (entry 25 says why).
  - By default it leaves `TCP_NODELAY` off, so the system may hold back a small packet until the last one is
    acknowledged. On a reused connection that can delay every small reply. We turn it on
    (`sun.net.httpserver.nodelay=true`).
  - All of these are JVM-wide settings, read once, so they are set before the server is created. A test starts
    a fresh JVM and reads back what the server is using.
  - It matches the start of a path, so `/routexyz` would reach `/route`. We compare the whole path.
  - It answers a request that is not valid HTTP itself, with a short HTML 400, or by closing the
    connection. Neither is in our log.
  - HTTP/1.1 only. HTTPS would come from a proxy in front.

## 24. What `/route` accepts
- **Chosen:** `/route?from=-34.92852,138.60070&to=-34.93943,138.53453`, latitude first as in the route files,
  with optional `algorithm=astar|dijkstra` and `path=true|false`. The order is: check the request, convert both
  points with `Geo.latitudeE7` and `longitudeE7`, snap both, search.
- **Alternatives:** four parameters (`fromLat`, `fromLng`, ...); a POST with a JSON body; ignoring parameters
  we do not know.
- **Why:** a GET can be tried from a browser or `curl`. The converter is the one the CLI uses, so an
  impossible coordinate is refused in both (FAILURES.md, entry 13). A missing, repeated or unknown parameter
  is an error, so a typo such as `algoritm=dijkstra` cannot quietly give the default. Coordinates must be plain
  decimals: Java's own parser would also take `1d` and `0x1p3`.

## 25. Four search threads, sixteen waiting, then 503
- **Chosen:** two separate groups of threads.
  - **Search pool:** 4 threads and a queue of 16. It does the snapping and the search, nothing else. When all 4
    are busy and 16 wait, the next request gets 503 at once, with `Retry-After: 1`.
  - **HTTP threads:** made as needed, one per request in progress, with at most 200 open connections. They read
    and check the request, wait for the search, and write the reply. `/health` and `/metrics` run here and
    never touch the search pool. Bad requests are refused here too, so they never use a search slot.
- **Why 4:** a search is pure computing, so more threads than fast cores only take turns. The Mac has 4
  performance cores.
- **`--threads` and `--queue`** change the two sizes, so the load test can try others. Each must be at least 1,
  and together they must stay under 200, or connections would be closed before the queue could fill. The start
  line logs both.
- **Why a limit:** without one, a rush makes every request wait longer and longer and uses more memory. A
  quick 503 is honest and lets the client retry.
- **Why 16:** it began as a judgement: four turns of the pool, so a request waits for a few searches at most. **The load
  test (MEASUREMENTS.md, step 5) settled it: 16 stays.** At 1,800 a second, A*'s top rate, 16 and 64 refused nothing in those runs and 4
  refused 0.2 <!-- claim: results/load/queue.json /sizes/4/0/busyPercent -->%. At 2,250, 64 refused about as many as 16 (8.8 <!-- claim: results/load/queue.json /sizes/64/1/busyPercent -->% and 9.1 <!-- claim: results/load/queue.json /sizes/16/1/busyPercent -->%) but its p95 wait was 34.7 <!-- claim: results/load/queue.json /sizes/64/1/waitMillis/p95 --> ms, not
  9.5 <!-- claim: results/load/queue.json /sizes/16/1/waitMillis/p95 -->. Requests were evenly spaced and only these three sizes were tried.
- **Alternatives:** one pool for everything, where four slow searches would block `/health`; no queue, which
  refuses small bursts that would clear in moments; an unlimited queue; virtual threads for the HTTP side,
  which Java 21 pins while this server reads a request (entry 1).
- **Why 200 connections:** the JDK's default is no cap, so this is our setting. Each request in progress holds a
  thread, and the queue limits only searches, so without a cap slow clients could pile up threads without end.
  200 is ten times the 20 requests the pool accepts, which leaves room for `/health`, `/metrics` and idle
  connections. It is a judgement, not a measurement. No connection was closed without a reply in the load test's real
  run, so it did not test this cap.
- **What the cap does:** past 200 open connections the server closes new ones without a reply, `/health`
  included. That is not a 503. **The load test must count connections closed without a reply as failures,
  separately from 503s,** or the service would look better than it is.
- **Limit:** a search cannot be cancelled, because that would mean changing the search code; if the client leaves, it still
  finishes. Each search makes its own arrays, as now: nothing is pooled or reused.

## 26. A* is the default
- **Chosen:** `algorithm=astar` unless the request says `dijkstra`. Both give the same travel time.
- **Alternative:** Dijkstra as the default.
- **The comparison** (`results/isolated/summary.json`, merged graph; medians of three runs, 1,000 pairs):

  | Milliseconds | A* | Dijkstra | A* is |
  |---|---|---|---|
  | Median | 1.30 | 2.40 | 1.10 faster |
  | 95th percentile | 3.91 | 4.36 | 0.45 faster |
  | 99th percentile | 4.74 | 4.53 | 0.21 slower |

  Pair by pair, A* was slower on 44 of the 1,000.
- **Why:** A* saves much more on the usual request than it loses on the rare slow one. Less computing per
  request should also free the search threads sooner, which matters most when the service is busy. That was
  reasoning when it was written; the load test bears it out.
- **Settled by the load test (MEASUREMENTS.md, step 5): A\* stays.** The p99 rule of entry 33 decided it: at 1,200 requests a second, the
  highest rate all six runs passed, A*'s p99 was 5.28 <!-- claim: results/load-report.json /passedByAllRuns/1200/astar/p99/middle --> ms and Dijkstra's 6.75 <!-- claim: results/load-report.json /passedByAllRuns/1200/dijkstra/p99/middle -->. A* also reached 1,800 <!-- claim: results/load/climb.json /astar/lowestTop --> a second in every run and Dijkstra
  1,200 <!-- claim: results/load/climb.json /dijkstra/highestTop -->, but the client ended one Dijkstra run, so by the rule the top rates could not decide.
- **When Dijkstra would be right:** if the promise were about the slowest 1% only, and the service never went above 1,000 requests a
  second. There its p99 was slightly lower: 5.16 <!-- claim: results/load-report.json /passedByAllRuns/1000/dijkstra/p99/middle --> against 5.31 <!-- claim: results/load-report.json /passedByAllRuns/1000/astar/p99/middle --> ms at 1,000.
- **Cost:** A* keeps 24 bytes a node, once, shared by all threads.

## 27. What `/route` returns
- **Chosen:** JSON with `algorithm`, `millis`, `seconds`, `meters`, `fromSnapped`, `fromSnappedMeters`, `toSnapped`
  and `toSnappedMeters`: the names `pfx route --json` already uses. With `path=true`, also `path`, a list of
  `[latitude, longitude]`.
- **Alternatives:** always send the path; GeoJSON, which puts longitude first; an encoded polyline, which is
  smaller but needs a decoder.
- **Why:** how far each point moved is always sent, because a route from a point 900 m away is a poor answer
  and the caller should be able to tell. The path can be large, so it is only sent when asked for. Leaving it
  out makes the reply smaller, not the search faster: the search builds the path anyway.

## 28. Errors
- **Chosen:** every error we send is `{"error": {"code": "...", "message": "..."}}`.

  | Status | When | `code` |
  |---|---|---|
  | 400 | a parameter is missing, repeated, unknown or impossible | `bad_request` |
  | 404 | no mapped road point within 1 km; the message says which end | `no_road_nearby` |
  | 404 | both ends are on roads but nothing connects them | `no_route` |
  | 404 | no such address | `not_found` |
  | 405 | not a GET | `method_not_allowed` |
  | 503 | the search queue is full | `busy` |
  | 503 | cut off by a stop after 10 s; in the log only, the connection is closed | `stopping` |
  | 500 | a bug | `internal` |

- **Alternatives:** 200 with an empty result when there is no route; 422 for a point with no road nearby.
- **Why:** 404 has several causes, so `code` tells them apart without reading the message. A 500 gives the caller
  a request number only; the stack trace goes to the log under that number. `no_route` cannot happen on the
  Adelaide graph (entry 9), so it is tested on a small hand-made one.

## 29. Logs, `/health` and `/metrics`
- **Logs:** one JSON object a line on standard output, written with Jackson, which is already here. One line for
  start, stop and each request: time, request number, address, status, total time, and for a route the
  algorithm, time waiting, time searching and nodes examined.
- **Coordinates are not logged,** in a request line or an error. They show where people live and go. The cost is
  that a bad route cannot be replayed from the log alone.
- **`/health`:** 200 and `{"status": "ok"}`. The port opens only once the graph is loaded and both routers are
  ready, so an answer means it can route. A full pool is still healthy; `/metrics` shows that it is busy.
- **`/metrics`:** Prometheus text: requests by address and status, searches running, searches waiting, and the
  count and total of search time and waiting time. An unknown address is counted as `other`, so a stranger
  cannot create endless new entries. Totals give an average but no percentiles; those come from the log.
- **Alternatives:** a logging library with a JSON plug-in; metrics as JSON; the Prometheus client library.
- **Why:** each is a few lines without a library, and common monitoring tools read the Prometheus format.

## 30. Starting and stopping
- **Refuses to start on a bad graph:** `serve` prints the problem and `./pfx build-graph`, and exits 2, if the
  file is missing, in an old format, damaged, has a road faster than the file's top speed, or has no roads. The first
  four already fail in `Graph.load`; an empty graph loads today, so `serve` checks for it.
- **What that cannot catch:** a file that is wrong but consistent, such as roads that are too slow. The start line
  logs the file's SHA-256, so it can be compared with the one `pfx verify` passed.
- **Stopping (Ctrl-C or `kill`):** take no new connections, let accepted requests finish for up to 10 s, those
  waiting for a search included, then stop the threads and write the last log line. Anything still running
  after 10 s is cut off.
- **Alternatives:** rebuild the graph at start, the first plan (FAILURES.md, entry 7); start anyway and report
  unhealthy; stop at once.
- **Why:** rebuilding needs the map data and hides that the file was wrong. Refusing is simple, and nothing gets
  a wrong route meanwhile. The search pool must stop after the server: the other way round, requests already
  accepted would get a false 503.

## 31. Listens on this computer only
- **Chosen:** 127.0.0.1, port 8080. `--host` and `--port` change them.
- **Alternative:** every network interface, which is what the JDK does if given only a port.
- **Why:** there is no login, HTTPS or limit per client. Opening it to a network should be a choice someone
  makes, not the default. A container would need `--host 0.0.0.0`.

**How it is tested.** The service takes a `Router`, an interface that already exists, so a test can pass one
that waits until told to go. That fills the 4 threads and 16 places exactly, with no sleeping: the next request
must get 503, `/health` and `/metrics` must answer in time, and once released all 20 must get 200. The
shutdown test holds a request open the same way. Two planted bugs go with them: `/health` moved to the search
pool, and a queue with no limit.

# Step 5: the load test

Entries 32 to 38 were chosen on 2026-12-25, before any load test code was written. The service and search code do
not change.

## 32. The client
- **Chosen:** a new command, `./pfx load-test`, in a process of its own: plain sockets, with a virtual thread for
  each request. Requests fall due at an even, fixed rate and are sent whether or not earlier replies are back.
  Latency runs from when a request was **due**, not when it was sent, to the end of its reply. Nothing limits
  how many are unanswered.
- **Requests:** 1,000 pairs of road junctions drawn with seed 1 by `query-bench`'s code, asked in turn. Connections
  are reused. Each server is new and gets 30 s of other pairs at 500 a second first, not measured.
- **Failures,** each counted apart: 503; could not connect; connection closed without a reply; no reply in 2 s;
  anything else. Latency is for successful requests only, so it is never shown without the failure rate beside
  it.
- **Alternatives:** `wrk`, which is installed but waits for replies, so a slow server slows the test and hides its
  own delays; `wrk2`, `k6` or `vegeta`, each a new tool, and the answer check (entry 35) would still need writing.
- **Why not the JDK's `HttpClient`,** which this entry first chose: it cannot say how many connections it opens.
  Java 25 labels the ones that gave a reply, so those that failed would be missed, and Java 21 has no label. It
  also quietly resends a GET when a reused connection closes without a reply, which hides a failure entry 25
  says must be counted. The service speaks plain HTTP/1.1 and always gives a length, so little code is needed.
- **Never resends.** A test proves it, with a server that hangs up: one attempt, counted as closed.
- **Connections opened** are counted in each step. A free one is reused if there is one; otherwise a new one is
  opened, with no limit. One idle for 10 s is closed, because the server drops them after 30 s and the client
  should not reuse one that is just closing.
- **The queue for new connections:** the service calls `HttpServer.create(address, 0)`, and for 0 Java asks the system
  for a queue of 50. On this Mac, with nobody accepting, 50 connected and the 51st timed out (a one-off check). After
  a pause of the server many requests find no free connection at once, and each opens one: at 2,000 a second,
  25 ms is enough for 50. So a burst after a pause could fill it, and those would show as slow or failed to
  connect. The service is not changed here; if the results point to this, they will say so. A dry run already saw it
  happen, on a busy Mac (MEASUREMENTS.md, step 5).
- **Limit:** even spacing is kinder than real traffic, which comes in bursts. It flatters small queues most.

## 33. The main result
- **Chosen:** start at 600 requests a second and go up by 200, 30 s at each rate, to 4,000 at most. A rate passes if
  under 1% of its requests fail. One that fails is tried once more at once; if it fails again the climb stops.
  Both tries are saved. The result is the last rate that passed, with its p50, p95 and p99. Each step starts
  only when every earlier request has finished or timed out.
- **Heat:** the climb puts the highest rates last, when the Mac is hottest (entry 38). So each run ends by repeating
  1,000 a second. If its p50 is slower than the first time by more than entry 37 allows, the run is marked as
  affected by heat.
- **A\* and Dijkstra** each get three runs, a new server each time, order rotated. All three are reported; the
  headline is the middle one with the range. The two are also compared at the same rates, because
  percentiles at two different top rates cannot be compared.
- **Does A\* stay the default (entry 26)?** Yes if its lowest top rate is above Dijkstra's highest. If they overlap,
  the lower p99 at the highest rate all six runs passed decides, and the overlap is stated. **If the two middle p99s
  there differ by no more than the spread between runs** (the larger of the two algorithms' slowest less
  fastest), **it is a tie and the current default stays.**
- **Alternatives:** a search that homes in on the limit, which is finer but gives each run different rates; random
  arrival times, which are more like real traffic but were not asked for.
- **Limits:** the answer is only as fine as the 200 step. 1% of 30 s is 0.3 s, so one long pause can fail
  a rate; the second try is for that, and it leans slightly in the service's favour.
- **Rough ceiling:** four threads doing nothing but the searches of `results/isolated` would manage about 2,500 a
  second with A* and 1,700 with Dijkstra. Those were timed one at a time, so expect less.

## 34. Is the client the bottleneck?
- **Chosen:** every step records the rate asked for, the rate sent, and how late requests left (p99). A step counts
  only if at least 99% of the rate was sent and the p99 lateness is under 1 ms. If the client falls behind, the
  step is neither a pass nor a failure of the service: the climb stops, and the result is "at least" the last
  rate that passed, limited by the client.
- **How it keeps to the schedule:** one thread sleeps until each request is due, then starts a virtual thread for it.
  Nothing spins. macOS wakes it late by about a tenth of the sleep, so lateness is worst at low rates: about 5 ms at
  20 a second, which only a dry run uses. "Sent" is when that thread starts work, before it takes or opens a connection, so time spent
  connecting counts as latency. In a prototype that sent nothing, with other apps open, sleeping left the p99
  lateness at 0.13 to 0.36 ms from 1,000 to 4,000 a second and used under 0.1 of a core. Spinning throughout used a
  whole core, which the service needs, and was not reliably better.
- **Is 1 ms realistic here?** Not while other apps are busy: some dry runs against `/health` were later than that and
  one was well under it (MEASUREMENTS.md, step 5). A thread that only sleeps was late at the same moments, so it
  is the Mac and not the client. The limit stays at 1 ms, and the noise runs, which come first, will show whether a
  quiet Mac meets it.
- **Processor time** of the client and of the server is recorded for every step, as cores used.
- **Against `/health`:** the same client at 1,000, 2,000 and 4,000 a second, which does no searching. It must pass at
  a rate above any `/route` result. This alone is not enough, because the searches are not then competing for the
  processor, so lateness is checked during the `/route` steps too.
- **Cross-check:** the client's counts of 200s and 503s must match the change in the server's `/metrics`.

## 35. Fast but wrong must not pass
- **Chosen:** before the runs, `./pfx route` answers all 1,000 pairs in a process of its own. Under load, every
  successful reply is compared: the same whole milliseconds and the same snapped points. One difference fails
  the run. Replies are timed first and compared after the step, so comparing does not slow the client.
- **Alternative:** a sample, as first asked. Comparing them all takes the same code.
- **Why not the distance:** `pfx route` uses Dijkstra, and two routes that take equal time can differ in length.
- **Limit:** `pfx route` shares the search loop, so this catches faults under load, not faults in the search.
  `pfx verify` covers those.

## 36. Queue sizes
- **Chosen:** A* with `--queue` 4, 16 and 64, three runs each, order rotated. Two rates: the top rate found in entry
  33, and a quarter above it. For each: waiting time (p50, p95, p99), 503s and latency.
- **Alternative:** every size at every rate. Well below the limit the queue is empty and all sizes look the same.
- **Waiting time** comes from the service's own log (`waitMillis`), so the service is unchanged. Every run of
  every part writes that log to a file in the same way, so logging costs the same everywhere. The logs,
  about 1 GB in all, go to `data/load-logs/`, which git ignores, and stay until the results are accepted.
- **What it decides:** whether 16 stays (entry 25). Changing it would be a separate change.

## 37. Noise first, then a regression check
- **Noise:** five identical A* runs at 1,000 a second, before anything else. The allowed slowdown, for p50 and for
  p95, is twice the gap between the fastest and slowest of the five, and at least 5%. **If any of them fails 1% of
  its requests, or the client falls behind, everything stops there with a message,** because later parts depend
  on that rate.
- **Check:** three builds take turns at the same rate, three runs each: the current commit, the same commit again,
  and one with a planted slowdown. A build fails if its middle p50 or p95 is slower than the current commit's by
  more than the allowance. **The same commit must pass and the slowed one must fail,** or the script exits 1.
- **The slowdown:** in a throwaway copy, A*'s estimate is halved. Answers stay right but more nodes are searched, as
  in a real mistake: 31,538,494 for the 1,000 pairs of `pfx verify` against 22,961,444, or 37% more, with no wrong
  answers (counted in the dry run; the script counts it again and saves it). If the check misses it,
  that is reported; the slowdown is not made bigger until it is caught.
- **Alternatives:** a limit chosen by feel; an added sleep, which uses no processor time; comparing top rates, which
  move in steps of 200.
- **Not in CI:** shared machines are too noisy, so no time limits there. CI tests the logic instead: requests go out
  while the first is still unanswered, latency counts from the due time, each failure lands in its own count,
  a wrong answer is caught, and the pass/fail rule is right on made-up numbers.

## 38. One script, run by hand
- **Chosen:** `scripts/load_test.sh`, run in Terminal with every other app closed. Like `bench_isolated.sh`, it will not start
  on battery, in Low Power Mode, with other apps open or with uncommitted code, and it keeps the Mac awake.
  `DRY_RUN=1` does a tiny run into `data/load-dry-run/`.
- **Parts:** with no arguments it does `noise`, `health`, `climb`, `queue` and `check` in that order; with names, only those. A
  part already finished at the same commit is skipped, so a late failure loses nothing before it. A part
  that stopped half way starts again, and what it had is kept with the logs. A finished part whose answer was
  bad stays finished: it is reported again, not run again until it looks better.
- **It takes about 95 minutes,** and up to 2 hours if the top rates are higher than expected:

  | Part | Runs | Minutes |
  |---|---|---|
  | Build, expected answers, settle | | 2 |
  | Noise | 5 | 8 |
  | `/health` | 1 | 3 |
  | A* and Dijkstra | 6 | 42 |
  | Queue sizes | 9 | 24 |
  | Regression check | 9 | 14 |

- **Saved with each run:** commit, seed, machine, JDK, power, load average, the server's settings, and garbage
  collection pauses (count, total, longest) for server and client. The server's come from the JVM's own log.
- **Heat:** this Mac is a MacBook Air with no fan, so long load may slow it. There is a pause of 30 to 60 s after every
  run, order is rotated, and entry 33 repeats a rate to look for it. The system's heat warnings are saved, but
  no warning does not prove there was no slowing.
- **Limits, to be stated with the results:** client and server share this Mac and its 4 fast cores, so the client takes
  some of what the service could use, and there is no real network. The rates describe this setup, not what the
  service would do on a server of its own.
- **Alternative:** a second machine for the client, which would remove that limit but needs one, and a good network.

# The map page

Entries 39 to 50 were **approved on 2026-12-28.** Agrim has chosen Melbourne, a public GitHub Release for the
map data and a A$10 spend cap. **The first pull request, the page and the service's public mode, is built;** entry 51 says what changed on the way. Entries 52 to 56 are
the dark map that replaced the first look, which Agrim approved from screenshots the same day.
The second, everything for going live that needs no Google account, is built too; entry 63 says what
changed. Nothing is deployed and no account exists. Sizes and memory come
from throwaway scripts (`results/map-page-design.json`); what the build measured again is in `results/map-page-build.json`. Prices were read that day from Google's own pages.

**Note, 31 December 2026:** the map data Release is now published, and a Google project was created on this day. Billing is not active yet, and nothing is deployed.

## 39. Two parts, two pull requests
- **Proposed:** GitHub Pages serves the page and the road files. Google Cloud Run runs `pfx serve` and answers route requests only.
- **Why apart:** the map draws at once, even while the service is starting, and drawing it costs the service nothing.
- **First pull request:** the page, the road files and the service's public mode, all working on this Mac.
- **Second pull request:** the image, the deploy script, monitoring and going live.
- **The search code does not change,** nor does the graph file. The service does:
  - `/route` also returns `nodesExamined`, which today goes only to the log;
  - replies are compressed when the browser says it can read that. The middle route reply shrinks from 20,013 <!-- claim: results/map-page-design.json /routeReplies/bytes/p50 --> bytes to
    5,943 <!-- claim: results/map-page-design.json /routeReplies/gzipBytes/p50 -->, using the JDK's own gzip. Measured in the build, that takes 0.46 <!-- claim: results/map-page-build.json /compression/millis/p50 --> ms
    for the middle reply and 2.0 <!-- claim: results/map-page-build.json /compression/millis/p95 --> ms at p95 on this Mac. Replies under 1,000 bytes are sent as they are;
  - a public mode (entry 45), off unless `--public <page address>` is given.

## 40. The look
**Replaced by entry 52,** except for phones, keyboards, the credit and building it plainly.

- **Proposed:** black lines on white, drawn on a canvas from our own OpenStreetMap roads. Lines wobble slightly and big roads are drawn twice,
  like a pen going over them again. The wobble depends only on the place, so nothing shimmers as the map moves.
- **Zoom:** motorways to secondary roads first, then tertiary roads, then every street. **The route is the only colour,** a strong red.
- **All of Greater Adelaide** shows at the start: Gawler to Willunga, and out to Mount Barker. About 15 place names, in a handwriting font, help people find
  their way, and more appear with the streets (entry 51).
- **Phones and keyboards:** drag, pinch and tap; or arrows to move, + and - to zoom and Enter to pick the centre. Buttons are at least 44 pixels.
- **Credit:** "© OpenStreetMap contributors", linked to its copyright page, always in the corner.
- **Built with** plain HTML, CSS and JavaScript in `web/`: no framework or build step.
- **Alternative:** the MapLibre library, 270 <!-- claim: results/map-page-design.json /mapFiles/mapLibreGl6_23_1GzipBytes /1e3 --> KB compressed before any map, which draws clean lines rather than sketched ones.

## 41. What the visitor sees
**Changed by entries 57 to 60:** how ends are chosen, the example, the wording and the warning about traffic. The two requests and the messages stay.

- **Proposed:** the first click is the start, the second the end, a third starts again. A card then shows the time, the distance and, for example,
  "The smart search (A*) checked 9,468 <!-- claim: results/map-page-design.json /exampleRoute/astarNodesExamined --> junctions. The basic one (Dijkstra) checked 50,886 <!-- claim: results/map-page-design.json /exampleRoute/dijkstraNodesExamined -->. Both find the same fastest time."
  The last sentence shows only when the two replies agree to the millisecond.
- **"Try an example"** on the first card shows Victoria Square to Mount Barker in one click, or one key.
- **Always beside the time:** "Ignores traffic, traffic lights and turn bans, so real trips take longer and some turns may not be allowed." (This
  first said only that real trips take longer.)
- **Two requests a route:** A* with the path, drawn at once, then Dijkstra for its count.
- **"Junctions"** are the graph's nodes, which include a few dead ends.
- **Messages:**

  | When | Message |
  |---|---|
  | Point outside the map | "That is outside the map. Pick a point in Greater Adelaide." |
  | No road within 1 km | "No road near that point. Try closer to a street." |
  | No route | "There is no way to drive between those two points." |
  | Service full (503) | "Busy right now. Try again in a moment." |
  | Visitor's limit (429) | "That was a lot of routes. Try again in a few seconds." |
  | Service's rate limit (429) | "The map is popular right now. Try again in a few seconds." |
  | Service's daily limit (429) | "Today's routes are used up. They come back at midnight, Adelaide time." |
  | No answer after 1 s | "Starting the server…", retrying for up to 30 s |
  | Still no answer | "The route server is not answering. The map still works; try again later." |
  | Anything else | "Something went wrong finding that route. Try again." |

- **If only the second request fails,** the route stays and the comparison is left out.

## 42. The road files
- **Proposed:** `scripts/prepare_map.py` makes the road files from the map data we have, by the rules of `prepare_data.py`. They are kept in `web/`.

  | File | Loads | Size | Compressed |
  |---|---|---|---|
  | Main roads | first | 158 <!-- claim: results/map-page-build.json /mapFiles/mainRoads/bytes /1e3 --> KB | 139 <!-- claim: results/map-page-build.json /mapFiles/mainRoads/gzipBytes /1e3 --> KB |
  | Small streets | straight after | 473 <!-- claim: results/map-page-build.json /mapFiles/smallStreets/bytes /1e3 --> KB | 408 <!-- claim: results/map-page-build.json /mapFiles/smallStreets/gzipBytes /1e3 --> KB |
  | Names | with them | 19 <!-- claim: results/map-page-build.json /mapFiles/names/bytes /1e3 --> KB | 7 <!-- claim: results/map-page-build.json /mapFiles/names/gzipBytes /1e3 --> KB |

- **The dark map adds** water, parks and street names (entries 53 and 55). The two road files are unchanged, byte for byte.
- **Fast on a phone because** the map appears after the first file, and the browser keeps both for the next visit.
- **Small because** lines are joined, points that matter by less than about 1.5 m are dropped, and each point is stored as its step from the last. The
  same roads as plain GeoJSON are 18.3 <!-- claim: results/map-page-design.json /mapFiles/plainGeoJson/bytes /1e6 --> MB, or 3.6 <!-- claim: results/map-page-design.json /mapFiles/plainGeoJson/gzipBytes /1e6 --> MB compressed.
- **Alternative:** map tiles. At this size they would only add requests.
- **Drawing speed:** the page's own code took 7.9 <!-- claim: results/map-page-build.json /drawing/laptop1440x900/middleMillis --> ms for the middle frame and 17 <!-- claim: results/map-page-build.json /drawing/laptop1440x900/slowestMillis --> ms for the slowest while zooming to the CBD in
  headless Chrome on this Mac. The browser's own painting is not in that.
- **Still unknown:** drawing speed on a real phone, and whether Pages compresses these files. If it does not, they are sent at full size.

## 43. Cloud Run in Melbourne
- **Proposed:** Melbourne (`australia-southeast2`), 1 processor, 512 MB, no copies when idle and **at most one copy**.
- **Why Melbourne:** Sydney costs the same. Melbourne is about 650 km from Adelaide in a straight line and Sydney 1,160, and Google lists its
  electricity as [cleaner](https://cloud.google.com/sustainability/region-carbon) (416 against 468 g of CO2 a kWh). The difference in delay is not measured.
- **Memory:** the service used 115 <!-- claim: results/map-page-design.json /serviceMemory/runs/1/residentMb --> to 212 <!-- claim: results/map-page-design.json /serviceMemory/runs/3/residentMb --> MB on this Mac with heaps of 64 to 256 MB, and never ran out. In the Linux image, with 512 MB, it reached 130.8 <!-- claim: results/container.json /after1500Searches/programPeakMb --> MB after a full day's 1,500 searches; Cloud Run is not measured.
- **One copy** makes the visitor limit in entry 45 exact and holds processor cost down. Google says the maximum can be
  [exceeded briefly](https://docs.cloud.google.com/run/docs/configuring/max-instances).
- **One search thread, and a queue of 16.** The laptop's 4 threads and 16 places were tested on a machine with many processors, not on one.
  - **One thread,** because a search is all processor work: with one processor, more threads would only take turns and each hold its own memory.
  - **Sixteen places,** to match the 16 requests the whole service lets through at once (entry 45), so a burst within the limit is not refused as busy.
    That holds while a search takes under a fifth of a second, since 5 more may arrive each second.
  - **Not tested yet.** Search time on Cloud Run's processor is unknown. The cloud load test tries 1 and 2 threads, and the choice is revisited if 2 is better.
- **Requests at once:** Cloud Run is allowed 80, more than our search and queue hold, so that visitors get our own busy message and not
  Google's.

## 44. The image and the map data
- **Proposed:** a small Java 21 image (Temurin on Alpine, fixed by its digest), running as a user with no privileges, holding the program and
  `adelaide.graph`. The base is 77 <!-- claim: results/map-page-design.json /image/javaBaseCompressedBytes /1e6 --> MB compressed, the graph 9.5 <!-- claim: results/map-page-design.json /image/graphBytes /1e6 --> MB.
- **How the build gets the graph:** `data/` is not in Git, so the graph and its road list are attached to a **GitHub Release**. The build downloads the graph and
  stops unless its SHA-256 matches the one kept in Git. The image build checks it again.
- **Alternatives:** the graph in Git, which keeps every old copy for ever; downloading from OpenStreetMap in each build, which is slow, depends on
  a volunteer service and could change the graph unseen.
- **What the [ODbL](https://opendatacommons.org/licenses/odbl/1-0/) asks,** as I read it and not as legal advice:
  - credit OpenStreetMap wherever the map or routes are shown (4.3);
  - keep databases made from it, here the graph and road files, under the ODbL with a notice beside them (4.2, 4.4);
  - offer those databases to people who use the map (4.6). The Release does this, and the page links to it.

## 45. Safety
- **HTTPS:** both hosts provide it, and Cloud Run sends plain HTTP on to it.
- **Coordinates are sent in the body of a POST,** in the same form as today's query. In public mode a GET to `/route` is refused.
- **No coordinates in any log:**
  - Google writes a [request log](https://docs.cloud.google.com/run/docs/logging) with each full address, but its fields do not include the body;
  - that log is also excluded before the first deploy, in case someone types coordinates into an address. This drops visitors' network addresses too;
  - our own log already leaves them out, and tests keep it so.
- **Limit per visitor:** 10 requests at once, then 1 a second, which is 5 routes and then one every 2 seconds. Past it, 429 with `Retry-After`.
  - Behind Cloud Run every connection comes from Google, so the visitor's address is read from the last entry of `X-Forwarded-For`. Earlier entries
    can be forged. I found no Google page that promises this order for Cloud Run, so **a forged header is tested before the link is shared.**
  - IPv6 counts by /64 block. At most 10,000 addresses are held, in memory only.
- **Limits for the whole service,** checked after the visitor's own, so one visitor's refused requests do not use them up:
  - **Rate:** 16 requests at once, then 5 a second. That is 2 or 3 new routes a second, far above the busiest day allowed below, and it holds the
    data sent down when many addresses attack together.
  - **Daily:** 1,500 requests, which is 750 routes, starting again at midnight in Adelaide. Only requests that reach a search count.
  - **Why 750:** if every day were full and the service also started afresh every 15 minutes, a month would come to A$8.90 <!-- claim: results/go-live-costs.json /aud/everyDayFull/listPrice --> at list price, under the
    A$10 cap, and A$1.96 <!-- claim: results/go-live-costs.json /aud/everyDayFull/afterFree --> after the free tier. That is 4,650 <!-- claim: results/go-live-costs.json /visitsAMonthOf5Routes --> visits a month of 5 routes each,
    though if every visit needed a fresh start the cap would act first (entry 46).
  - **It was 2,000** until 2026-12-30. A full month then came to A$9.76 <!-- claim: results/map-page-design.json /costs/aud/everyDayFull/listPrice -->, so close to the cap that a small error in the assumptions would have passed it.
  - **After a restart the daily count is zero again,** because it is kept in memory. Google may stop an idle copy within 15 minutes, so this will happen often.
    The daily limit is therefore a guide, not a guarantee. The rate limit still holds, and the spend cap is behind both.
  - **Alternative:** keep the count in a database. That adds a service, a cost and a way to fail, to protect a limit the cap already backs up.
- **Only our page:** requests from any other `Origin` get 403, and only our page may read replies. That permission goes on errors too, or the page could not tell "busy"
  from "broken".
- **What this does not stop:**
  - a program, unlike a browser, can claim to be our page;
  - many addresses together get past the limit per visitor, and people sharing one address share a limit;
  - one determined visitor, at 1 request a second, can use up the day's routes for everyone in about 25 <!-- claim: results/go-live-costs.json /minutesForOneVisitorToUseADay --> minutes;
  - every limit starts afresh when the service restarts;
  - every site under the same `github.io` address counts as our page;
  - a large attack can take routes offline. The map itself would stay up.
- **Kept:** every check, limit and message the service has now. Bodies over 1 KB are refused, and `/metrics` is closed in public mode.
- **The page** loads nothing from other sites and has no cookies or analytics.

## 46. What it costs
All in Australian dollars a month, before tax, after the 90-day trial, at the Reserve Bank's rate for 24 December (US$1 = A$1.534 <!-- claim: results/map-page-design.json /costs/audPerUsd -->).
Google's prices: [Cloud Run](https://cloud.google.com/run/pricing), [data sent](https://cloud.google.com/vpc/network-pricing),
[images](https://cloud.google.com/artifact-registry/pricing) and [logs and monitoring](https://cloud.google.com/products/observability/pricing).

| | US price | Normal: 1,000 visits | Worst, before the changes | Worst, after them |
|---|---|---|---|---|
| Processor and memory | $0.0000336 a processor-second, $0.0000035 a GiB-second | 0, inside the free tier | 137 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/asFirstDesigned/processorAndMemory --> | 137 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/withCompressionAndLimits/processorAndMemory --> |
| Requests | $0.40 a million after 2 million | 0 | 163 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/asFirstDesigned/requests --> | 163 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/withCompressionAndLimits/requests --> |
| Data sent to Australia | $0.19 a GiB, none free; $0.18 past 1,024 | 0.01 <!-- claim: results/map-page-design.json /costs/aud/visits1000/afterFreeTier --> | 1,463 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/asFirstDesigned/dataSent --> | 73 <!-- claim: results/go-live-costs.json /aud/noCapAt100RequestsASecond/dataSent --> |
| Logs | $0.50 a GiB after 50 | 0 | 4 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/asFirstDesigned/logs --> | 4 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/withCompressionAndLimits/logs --> |
| Images | about $0.10 a GiB after 0.5 | 0, keeping five | 0 | 0 |
| **Total** |  | **0.01 <!-- claim: results/map-page-design.json /costs/aud/visits1000/afterFreeTier -->** | **1,767 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/asFirstDesigned/total -->** | **377 <!-- claim: results/go-live-costs.json /aud/noCapAt100RequestsASecond/total -->** |

- **Correction:** the first version of this table gave a worst case of A$377 before any of these changes, because it counted 1,000 bytes a reply and left out
  the route itself. With the middle route reply of 20,013 bytes plus 1,000 for headers, it was A$1,767.
- **The worst case, with no spend cap,** is 100 requests a second for 31 days from many addresses, keeping one copy busy.
  - *Before* means every reply is a full uncompressed route. *After* means 1,500 compressed routes a day, and a 1,000-byte refusal for the rest.
  - If restarts kept clearing the daily count, *after* would be A$398 <!-- claim: results/map-page-design.json /costs/aud/noCapAt100RequestsASecond/withDailyCountAlwaysLost/total -->.
  - **Our limits cut the data, not the rest.** Google charges for a request we refuse, and for the processor while we refuse it. **Requests have no ceiling of their own,**
    so a bigger attack costs more. Only the spend cap stops that.
- **Normal use is an assumption:** 5 routes a visit. To be safe it charges a full second for each request and a 20-second start for every visit;
  neither is measured. The 1,000 bytes of headers are assumed too. Without the free tier it would be A$2.67 <!-- claim: results/map-page-design.json /costs/aud/visits1000/beforeFreeTier -->.
- **The budget alert does not stop spending.** It sends emails at 50%, 90% and 100% of A$5, counted before credits (entry 63).
- **A spend cap does:** Google now offers a [monthly cap for Cloud Run](https://docs.cloud.google.com/billing/docs/how-to/budgets-spend-caps) that pauses it. Chosen: **A$10.**
  - It counts list prices and ignores the free tier. On the assumptions above, routes would pause after about 3,700 visits in a month, when the real bill was near
    A$3.05 <!-- claim: results/map-page-design.json /costs/aud/visitsWhenCapReached/afterFreeTier -->. So the cap also keeps normal use under the A$5 goal.
  - Without the cap, 5,000 visits would cost A$6.31 <!-- claim: results/map-page-design.json /costs/aud/visits5000/afterFreeTier -->.
- **The most Agrim could owe if the cap is late and data sent does not count.** Google says the cap is not instant and that anything over is billed, but not how late it can
  be or whether data counts. These figures assume the longest replies, the daily count never holding, and no free tier:

  | Attack | Cap acts 1 hour late | Cap acts 24 hours late |
  |---|---|---|
  | 100 requests a second | A$15 <!-- claim: results/map-page-design.json /costs/aud/capOf10TriggersLateAndDataNotCounted/at100ASecondHourLate/total --> | A$30 <!-- claim: results/map-page-design.json /costs/aud/capOf10TriggersLateAndDataNotCounted/at100ASecondDayLate/total --> |
  | 1,000 requests a second | A$18 <!-- claim: results/map-page-design.json /costs/aud/capOf10TriggersLateAndDataNotCounted/at1000ASecondHourLate/total --> | A$98 <!-- claim: results/map-page-design.json /costs/aud/capOf10TriggersLateAndDataNotCounted/at1000ASecondDayLate/total --> |

  - **So plan for about A$100 at the very worst.** It is not a guarantee: a faster attack or a longer delay costs more, and whether one copy can even
    answer 1,000 a second is unknown.
  - A slow attack is no better. Five of the longest replies a second all month would send A$79 <!-- claim: results/map-page-design.json /costs/aud/capOf10TriggersLateAndDataNotCounted/dataIf5LongestRepliesASecondAllMonth --> of data that the cap might not see.
    That is why the budget alert at A$5 matters: it counts the whole project, and the switch-off command below ends it.
- **Spend caps on a trial account: unknown.** Google's pages on [spend caps](https://docs.cloud.google.com/billing/docs/how-to/budgets-spend-caps), the
  [trial](https://docs.cloud.google.com/free/docs/free-cloud-features) and its [questions](https://cloud.google.com/signup-faqs) do not say. So **before the link is shared**, Agrim sets the cap and sees its status read "Configured".
  Then a small cap is set on the separate load-test copy's own project, to see it pause and how late it acts. If the trial refuses a cap, the link waits
  until the account is a paid one with the cap set. During the trial Google does not bill, so the risk begins with the paid account.
  (On 31 December 2026 Google asked for a one-time prepayment of A$50 before billing becomes active.)
- **The trial:** US$300 for [90 days](https://docs.cloud.google.com/free/docs/free-cloud-features). Unless the account is upgraded to a paid one, everything stops when it ends.
- **Alerts** are free for now; Google plans to charge from September 2027 at the earliest.
- **Switching off:** one command stops all route requests. The map stays up and says the server is not answering. The stored images stay, inside the free tier.

  ```bash
  gcloud run services update route-engine --region australia-southeast2 --scaling=0
  ```

## 47. Releasing
- **Proposed:** `scripts/deploy.sh`, run by GitHub Actions on `main` only after the tests pass. It:
  1. builds the image and checks the graph;
  2. deploys it as a new version that gets no visitors;
  3. asks that version for the 20 golden routes, one a second to stay inside the limits, and checks a refused origin;
  4. sends visitors to it, then removes its test address, because the switch-off command does not cover versions with one.
- **If a check fails,** the old version keeps running. If the service has been switched off, the script stops and does not turn it back on.
- **No long-lived keys:** GitHub proves who it is for each run through
  [Workload Identity Federation](https://docs.cloud.google.com/iam/docs/workload-identity-federation-with-deployment-pipelines), accepted only from this repository's `main` branch. The deploying
  account can only deploy and store images; the service's own account has no permissions.
- **Rolling back:**

  ```bash
  gcloud run services update-traffic route-engine --region australia-southeast2 --to-revisions=<earlier version>=100
  ```

- **Testing the rollback:** deploy two good versions, roll back while asking for a route every second, and record how long the change takes and any failures. Then
  give the script a version with a wrong graph and see it refused.
- **By hand, once, by Agrim:** the Google account and card, the budget, the cap, and the link between GitHub and Google. (A script now does the last three: entry 63.)

## 48. Watching it
- **Proposed:** one dashboard from Google's own free measurements: requests a second, errors by type, p99 time and copies running.
- **One alert:** an email when more than 10 replies in 5 minutes are server errors (5xx). That covers both a broken service and one that is too busy.
- **Limit:** with the request log excluded, a problem is traced through our own log lines only.

## 49. Proof
- **Service tests:** POST gives the same answers as GET did; public mode refuses GET, other origins, large bodies and `/metrics`; every error can be read by the page; the
  visitor limit, with a clock the test controls and forged headers; no coordinate or network address in the log after any kind of request.
- **Tests for the service's limits,** with the same clock: the 17th request at once is refused and one more is let in a fifth of a second later; request 1,501 of a day
  is refused and the first after midnight in Adelaide is not; a visitor over their own limit does not use up the service's; bad requests do not count towards the day; `/health` always
  answers; and a new service starts from zero, as entry 45 says.
- **Compression tests:** the unpacked reply equals the plain one, and a client that does not ask gets it plain.
- **Planted bugs:** one limit shared by all visitors, **a daily count that never goes up,** a coordinate in the log, and an error reply the page may not read.
- **Page tests:** reading the road files, zoom and messages, with Node's own test runner. One run in headless Chrome, with page and service on different
  addresses as they will be live: two clicks give a route, and each error gives its message. By hand: a phone, a slow connection, keyboard only.
- **Deployment tests:** a wrong graph checksum stops the build; the image is not running as root; once live, HTTP moves to HTTPS, a forged header does not dodge the
  limit, a marked coordinate is searched for in every Google log and not found, the switch-off command works, and the alert arrives.
- **The wait after idling:** Google keeps an idle copy for up to 15 minutes. So: wait until it reports none running, time one route from Adelaide, and
  repeat 10 times. Every time is reported, beside the same request to a running copy.
- **One small cloud load test:** 5, 10, 20 and 40 requests a second for a minute each, 3 runs for each algorithm, with one search thread. That is 27,000 requests, about
  A$0.15 <!-- claim: results/map-page-design.json /costs/aud/cloudLoadTest --> before the free tier. The same again with 2 threads doubles it.
  - It runs against a separate copy of the service, in a project of its own, that needs a Google sign-in and has the visitor and service limits raised. It is deleted afterwards.
  - Results are saved and reported apart from the laptop's, since they include the network from Adelaide.
  - **Agrim's predictions are asked for and committed first.**
- **Existing checks stay:** all tests, planted bugs and `pfx verify`.

## 50. Left out
- Kubernetes, Terraform, other cloud providers, a search replay, ALT landmarks, user accounts and live traffic.
- Address search, turn-by-turn directions, and links that carry a route, which would put coordinates in an address.
- Water and parks: our data is roads only. (Added since, at Agrim's request: entry 53. Names were left out here too, and added: entry 51.)
- A domain name of its own, which costs money.

## 51. What building the page changed
Entries 52 and 54 replace the first three points: the names, how they are placed, and the font.

- **More names, at Agrim's request.** All the suburbs and towns appear with the streets, then 13 streets and 9 landmarks around the CBD. Positions are
  OpenStreetMap's, from the same day as the roads. The script picks the streets and landmarks from a short list in it.
- **Names never overlap,** nor sit under the route or its ends. Each has a few spots to try, in a fixed order; if none is free it is left out until the
  map is closer. A landmark's name goes on the landmark or nowhere, since a block away it would mislead.
- **A font of our own:** Architects Daughter, under the SIL Open Font License, which is beside it. Cut to the letters needed, it is 6.7 <!-- claim: results/map-page-build.json /mapFiles/font/bytes /1e3 --> KB, not 43 <!-- claim: results/map-page-build.json /mapFiles/font/wholeFontBytes /1e3 -->.
  Names wait for it. The distance is in the system's font, because in this one "4.1 km" is easily read as "41 km". It was made with:

  ```bash
  pyftsubset ArchitectsDaughter-Regular.ttf --unicodes=20,27,28,29,2C,2D,2E,30-39,41-5A,61-7A --flavor=woff2 --output-file=web/hand.woff2
  ```

- **Specks removed.** Bits of big road only 5 to 44 m long, joined to nothing else of their class, showed as dots on the wide map. Any such piece
  under about 100 m is now drawn with the next class down, where it joins on.
- **The card may not hide the route:** if an end is under it, or part of the route is off the screen, the map moves to show the whole route.
- **The page's planted bugs are not in `planted-bugs.json`,** whose tests run through Maven. The page's tests run in Node, as a step of their own in CI.
- **On this Mac the visitor's limit can be dodged** by sending a made-up `X-Forwarded-For`, because nothing in front of the service adds the true one.
  Behind Cloud Run the last entry should be Google's; entry 45 already says to test that before the link is shared.

## 52. A dark map
**Replaced by entry 57,** except that no curves are added to the roads.

- **Chosen:** a deep navy background; plain, smooth roads, brighter and wider the bigger they are; one glowing cyan route; a rounded dark card. Dark only.
- **Why:** the pencil look was hard to read at a glance. The aim is that someone understands the page within five seconds.
- **No curves are added to make roads look smooth,** because that would move them. Points under 0.7 of a pixel apart are passed over; it was 3, which is
  2.8 m at the closest zoom.
- **The glow** is wide, faint strokes under the route, not the canvas's own blur, which I expected to be slower and did not measure.
- **Font:** Inter 4.1, under the SIL Open Font License, which is beside it. Cut to plain letters and weights 400 to 700 it is 13.8 <!-- claim: results/map-dark.json /mapFiles/font/bytes /1e3 --> KB, not 880 <!-- claim: results/map-dark.json /mapFiles/font/wholeFontBytes /1e3 -->.
  It was made with fonttools 4.60.1:

  ```bash
  fonttools varLib.instancer InterVariable.ttf wght=400:700 opsz=14 -o small.ttf
  pyftsubset small.ttf --unicodes=20-7E,A9,2212,2026,2019,2014,B7 --layout-features=kern --flavor=woff2 --output-file=web/inter.woff2
  ```

## 53. Water and parks
- **Chosen:** the sea, lakes and parks of at least 10 hectares, and the River Torrens, from OpenStreetMap as of the same instant as the roads. One file in the roads'
  own format, 78 <!-- claim: results/map-dark.json /mapFiles/waterAndParks/bytes /1e3 --> KB, or 69 <!-- claim: results/map-dark.json /mapFiles/waterAndParks/gzipBytes /1e3 --> KB compressed. The goal was under 150.
- **The sea is worked out from the coastline,** which OpenStreetMap draws with the water on its right. It reaches far past the roads, because a wide screen
  shows beyond them. If the coast had a gap the script would stop rather than flood the land.
- **Less exact than the roads:** these shapes may be about 5 m out, and the coast beyond the roads about 170 m.
- **Left out:** water that is often dry, parks closed to the public, and golf courses, except the one in the Park Lands, which would leave a hole in them.
- The map works without this file, so failing to load it is not shown as an error.

## 54. Names that stay calm
- **What shows:** eight towns on the whole map, then main suburbs, then all suburbs and main roads, then streets, written along them. Nine landmarks near the CBD stay from
  the first look.
- **Main suburbs were chosen by hand.** OpenStreetMap has no population for most suburbs. Modbury is not in its data as of that date, so it has no name here.
- **Limits:** 12 names at once on a phone and 25 on a computer, at least 13 and 14 pixels high. Bigger places win. A phone on its side counts as a phone.
- **Calm because** a name keeps its place on the map until it no longer fits; a new one needs more room to come in than to stay; none come in during a zoom; one
  that has gone waits a second before it may return; and they fade.
- **Never under anything:** a name that would meet the route, its ends, the card, a button or the credit goes at once instead of fading.
- **With a route,** the towns stay at every zoom, Adelaide too (without one, its name gives way to its streets), and so do names near its ends; the rest go, so that the route is what you see. A name right at an end stands beside it. A name elsewhere is
  never moved aside, even Adelaide's: where the route covers its spot, it goes.
- **Alternative:** working out one fixed layout for each zoom, as before. It could not count what is on the screen, or keep clear of the card.

## 55. Street names for the whole map
- **Chosen:** from the roads already downloaded, the script finds the straight parts of each named street and keeps the middle, slope and length of each. The page writes a
  name only where it fits, so nothing has to bend.
- **Two files, loaded only when the zoom nears them:** main roads, 58 <!-- claim: results/map-dark.json /mapFiles/roadNames/bytes /1e3 --> KB (48 <!-- claim: results/map-dark.json /mapFiles/roadNames/gzipBytes /1e3 --> compressed), and all other streets, 474 <!-- claim: results/map-dark.json /mapFiles/streetNames/bytes /1e3 --> KB (317 <!-- claim: results/map-dark.json /mapFiles/streetNames/gzipBytes /1e3 --> compressed).
- **Straight means** within 2.5 m at street level. Main roads also have looser spots, within 15 m, for the suburb view, where that is under 4 pixels.
- **Limit:** a street too short or too winding for its name at the closest zoom has none.
- **Alternatives:** the same as JSON was 1,022 KB; bending the letters along each street needs every street's shape a second time.

## 56. Proof for the dark map
- **Routes stay on the roads drawn:** a test asks the real service for 200 routes on the small graph and fails if any part is over 3 m from a drawn road. On the whole
  map, 400 routes were at most 2.26 <!-- claim: results/map-dark.json /routesToRoadsDrawn/farthestMetres --> m away. CI cannot run that one, as the graph is not in Git.
- **Names are checked as drawn.** The tests record the page's own calls to write text, in every frame, at six zooms and while dragging, on a computer and on a phone both
  ways up: how many, how big, how clear, whether any overlap or are covered, and whether any jump or flicker.
- **They found two faults while it was being built:** a name jumping along its street during a drag, and one blinking at the edge of the screen.
- **Names in every frame made dragging slower,** 4.2 <!-- claim: results/map-dark.json /drawing/searchedEveryFrame/dragStreetsMiddleMillis --> ms against 1.0 <!-- claim: results/map-dark.json /drawing/laptop1440x900/dragStreets/before/middleMillis --> at street level. Now only names on the screen are checked in every frame, and new ones are looked for ten times a
  second. The figures are in [MEASUREMENTS.md](MEASUREMENTS.md), the dark map.

## 57. A new look
Replaces entry 52.
- **Chosen:** a light map by day, a dark one when the device asks for it, and one red for the route and the main button. No glow. The design follows a working prototype; its router, graph
  and demo data are not used.
- **Why:** the page should show within a few seconds that it is an engineering project. So the panel says what the two searches found, shows how many junctions each checked as
  two bars, and links to "How it's tested" and "Code". The dark, glowing map was only a look, and gave these one small line.
- **On a phone** the panel is a sheet at the bottom that can be dragged. The map credit moves to the top, clear of it.
- **Changed from the prototype:** text and map names are darker or lighter where they were hard to read, the sheet's handle is big enough for a finger, and a phone on its side counts as a phone.
- **Font:** Overpass, 40 <!-- claim: results/map-redesign.json /download/after/each/overpass.woff2/bytes /1e3 --> KB, under the SIL Open Font License, as it came with the design. Icons: Phosphor, written into the page. Both licences are in `web/`.
- **Movement** uses the page's own code. The GSAP library would add 28 <!-- claim: results/map-redesign.json /download/gsapNotUsed/gzipBytes /1e3 --> KB compressed and replace about 15 lines. With reduced motion on, the map and panel jump.
- **Cost:** opening the page now takes 795 <!-- claim: results/map-redesign.json /download/after/atStart /1e3 --> KB, not 744 <!-- claim: results/map-redesign.json /download/before/atStart /1e3 -->. Most of the extra is the font, the page's own code and the saved example.

## 58. A saved example first
- **Chosen:** the page opens on Victoria Square to Mount Barker, from `web/example.json`, labelled "Saved example". It asks the service for nothing. If the file does not load, four trips to try are
  offered instead.
- **Made by** `node scripts/make_example.mjs`, from the real service's A* and Dijkstra replies. The file records the graph's checksum.
- **Its road names come from the OpenStreetMap download,** not from the page's name files: every 25 m, the name of the nearest road. A stretch is blank only where the download has no name. The file records the download's
  checksum and time. The page's own method had left 8.3 of the 32.5 km blank, most of it on the South Eastern Freeway.
- **Checked by** `node scripts/make_example.mjs --check`, which asks the service again and compares. **CI cannot run it,** because the full graph and the download are not in Git. CI does check that the roads add up to
  the route's length.

## 59. Search and road names in the browser
- **Search** covers the suburbs, streets and nine landmarks in the files the page already had. **What is typed never leaves the browser.** One or two wrong letters are forgiven. A street found near many suburbs is listed once for each.
- **"Near Glenelg", not "Glenelg":** we have only the middle of each suburb, not its borders.
- **"No match" says why:** house numbers, most shops and some small streets are not included. The streets missing are those too short or winding for a name (entry 55).
- **The other street names,** 474 <!-- claim: results/map-redesign.json /download/namesLater/streetNamesBytes /1e3 --> KB, and the main roads' names, 58 <!-- claim: results/map-redesign.json /download/namesLater/roadNamesBytes /1e3 --> KB, load on the first search or live route, or as someone zooms in, not at the start.
- **Roads of a live route** are worked out from the route line and the name files, so `/route` did not change. A road is named only if it is within 9 m, going the same way, and 5 m closer than any other. Otherwise the page says "Other roads, or not sure", and the
  total still adds up.
- **One change was tried and kept:** a gap of any length inside one road now gets its name, if no other named road was near anywhere in the gap. Over 1 km it used to stay blank. On 150 new routes the blank share fell from
  13.1 <!-- claim: results/road-names.json /newRoutes/before/blankPercent -->% to 8.3 <!-- claim: results/road-names.json /newRoutes/after/blankPercent -->% and the wrong share stayed at 0.6 <!-- claim: results/road-names.json /newRoutes/after/wrongPercent -->%.

## 60. Following the drive
- **Chosen:** the car moves at a steady 300 m a second at 1x, called playback speed because it is not a driving speed. It shows the distance left, not minutes: the service gives one time for the whole route, and sharing it out would
  be a guess.
- **Only the pause and stop buttons, Escape or arriving stop the car.** Zooming keeps the map on it. Dragging or "See the whole route" frees the map while it drives on.
- **The road ahead points up,** except when zoomed far out or with reduced motion on, when north does.
- **Names:** while following, streets round the car show too, within the same limits as entry 54.
- **Dragging an end asks once,** when it is let go: the usual two requests. If the drag is interrupted, or ends outside the map, the old route returns and nothing is asked.

## 61. Not built: watching the search
The prototype showed every junction in the order the searches checked it. The service would have to send them. Worked out from 150 real searches, not built:

| What is sent | Extra for the middle route, compressed | A month with every day full |
|---|---|---|
| Every junction, as text | 369 <!-- claim: results/map-redesign.json /watchTheSearchDots/everyDotAsText/gzipBytesARoute/middle /1e3 --> KB | A$2.23 <!-- claim: results/go-live-costs.json /aud/watchTheSearchDotsIfEveryDayIsFull/everyDotAsText --> |
| Every junction, packed | 269 <!-- claim: results/map-redesign.json /watchTheSearchDots/everyDotPacked/gzipBytesARoute/middle /1e3 --> KB | A$1.62 <!-- claim: results/go-live-costs.json /aud/watchTheSearchDotsIfEveryDayIsFull/everyDotPacked --> |
| At most 1,000 for each search | 10 <!-- claim: results/map-redesign.json /watchTheSearchDots/thousandDotsAsText/gzipBytesARoute/middle /1e3 --> KB | A$0.06 <!-- claim: results/go-live-costs.json /aud/watchTheSearchDotsIfEveryDayIsFull/thousandDotsAsText --> |

- **Today** the middle route reply is about 6 <!-- claim: results/map-page-build.json /compression/gzipBytes/p50 /1e3 --> KB compressed.
- **Daily limit:** no more requests, if the dots come in the two replies the page already asks for. But a month of full days is already A$8.90 <!-- claim: results/go-live-costs.json /aud/everyDayFull/listPrice --> at list price, against the A$10 cap. Sending every junction would pass it, at
  A$10.52 <!-- claim: results/go-live-costs.json /aud/everyDayFullWithEveryDot/everyDotPacked --> even when packed, so the limit of 1,500 would have to fall. The thinned version would fit.
- **Not measured:** the time the service would take to collect and compress them. It would also be a change to the Java code.

## 62. Proof for the new look
- **Every older page test is kept.** Those that used removed buttons or wording now reach the same check another way. Names are checked by day and at night, each against the colour drawn round it.
- **New tests** in real Chrome: search, one pair of requests for a dragged end, every playback speed, the car driving on while the map is zoomed, dragged and shown whole, reduced motion, the contrast of all text by day and
  night, and no sideways scrolling at 360, 390, 700 and 1440 wide.
- **The drawn route** is compared with the service's points, and is within a pixel both with north up and with the map turned.
- **Planted bugs:** 24 <!-- claim: results/planted-bugs-map-redesign.json /caught --> of 24 <!-- claim: results/planted-bugs-map-redesign.json /planted --> caught. The figures are in [MEASUREMENTS.md](MEASUREMENTS.md), the new look.

## 63. Getting ready to go live
Built on 2026-12-30. **Nothing is deployed or published, and no Google account exists.** The steps are in [docs/GO-LIVE.md](docs/GO-LIVE.md). Entries 43 to 49 were followed except as below.

**Note, 31 December 2026:** the map data Release was published on 30 December, and a Google project was created on 31 December. Billing is not active yet, and nothing is deployed.

**Where Google's pages differ from those entries,** all read on 2026-12-30:

| Now | Page | So |
|---|---|---|
| A script can set the spend cap and read its status | [Budget API](https://docs.cloud.google.com/billing/docs/reference/budget/rest/v1/billingAccounts.budgets) | `scripts/google_setup.sh` does both, and prints the steps by hand if the status is not "Configured" |
| Cloud Run samples requests into Cloud Trace. This cannot be configured, and leaving out the request log does not cover it | [Tracing](https://docs.cloud.google.com/run/docs/trace) | Trace is added to the check for coordinates. The page never puts them in an address |
| A version that has only a test address does not count towards the service's limit of copies | [Maximum instances](https://docs.cloud.google.com/run/docs/configuring/max-instances) | One copy is set on the service and on every version |

**Changes to the design, approved by Agrim:**
- **The budget email counts spending before credits.** The trial's credit would otherwise probably keep it silent for 90 days. The catch: it may come before anything is owed.
- **The service begins as Google's sample page,** private and at most one copy. `gcloud` refuses to deploy a first version with no visitors. The setup script makes it public once, as its last step, and only if the
  cap reads "Configured". So the account GitHub uses never needs permission to change who may visit.
- **The test address is removed however a deploy ends.** The script does it on success, failure and most interruptions, and a separate step in the workflow does it again, because GitHub kills a cancelled step after about ten seconds. If it
  cannot be removed, the job fails and prints the command to run. **Not covered:** GitHub's own machine dying. Then the next deploy stops and says so, and the version is still held to one copy.
- **1,500 searches a day,** not 2,000: entry 45.

**Who can deploy.** Google accepts a job only if GitHub vouches for all of these: this repository's permanent number and its owner's, the `main` branch, a push, and the environment `cloud-run`. The last is there because GitHub Pages
makes the job that publishes the page hold the same permission (`id-token`). Only the deploy job names `cloud-run`, so Google refuses the other. Both jobs are skipped on pull requests. GitHub gives a
pull request from someone's copy no such permission, and if a branch in this repository changed the workflow to ask for it, Google would refuse the branch.

**Two deploys at once.** GitHub queues them and never cancels one that has begun. By hand, the script stops if it sees another's test address. That is a look and not a lock.

**Other choices:**
- **`scripts/check_service.mjs`** wants the golden routes to the millisecond, not within 1%, because the image must hold the very same graph.
- **The image** is 85.6 <!-- claim: results/container.json /image/amd64/compressedBytes /1e6 --> MB compressed. It holds the program and the graph, both read-only, on the Java base, and runs as user 10001.
- **The third-party actions,** Google's two, are fixed by commit. GitHub's own are fixed by version, as before.
- **Google's tool is fixed at 596.0.2** in the workflow. Every command in the scripts was given to that version with no network, and it accepted all their options. That shows they are spelled right, not that they work.

**Tests:** `src/test/go-live/scripts.test.mjs` runs in CI, with a stand-in for Google that I wrote, so it can share my mistakes. `container.test.mjs` uses the real graph, which is not in Git, so it is run by hand.
**Not tested at all:** anything on the real Google, the Release and Pages. `docs/GO-LIVE.md` marks each such step.
(Note, 31 December 2026: the Release is now published. The first deploy, which downloads the graph from it, has not run.)
