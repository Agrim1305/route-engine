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
