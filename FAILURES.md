# Failures

Everything that broke: how it was noticed, the root cause, the fix, and the commit.
Newest last.
Figures here come from one-off investigation runs whose output was not saved; they are not results.

## 1. First Overpass download died with HTTP 502 (2026-12-17)
- **Noticed:** the first real download exited 1 with `urllib.error.HTTPError: HTTP Error 502: Bad Gateway`.
- **Root cause:** The script retried only 429 and 504 and treated every
  other status as fatal, so a passing gateway error ended the run.
- **Fix:** retry 429, 502, 503, 504 and network errors. `DownloadTest` runs the script against a
  local server that returns a 502 first; it failed before the fix and passes after.
- **Commit:** `f4d2349`

## 2. Download gave up: HTTP 502 on every attempt (2026-12-17)
- **Noticed:** after fix 1 the download retried five times, then stopped with
  "Overpass failed 5 times".
- **Investigation:** the server's status page said it was "currently at capacity" with its queue
  full. Tiny test queries succeeded but took 35 to 42 s, with or without the `[date:]` pin, so the
  pin was not the cause (checked for small queries only).
- **Root cause:** the server was overloaded (outside our control), and the script
  split an area into tiles only on 504 or a query timeout, never on repeated 502s.
- **Fix:** split after three 502s or 504s, and double the wait between retries as the server asks.
  A new case in `DownloadTest` failed before the fix and passes after.
- **Commit:** `24cb0b5`
- **Afterwards:** the next run got the whole area on its third attempt, so no split was needed.
  The split after repeated 502s has only run against the test's local server, not the real one.

## 3. A heap figure that did not mean what its name said (2026-12-17)
- **Noticed:** repeating the load measurement under SerialGC, `graphHeapBytes` (heap after load
  minus heap before) came out smaller than the graph's own arrays, which is impossible.
- **Root cause:** the measuring method. The "before" reading under SerialGC was about
  1.4 MB higher than the baseline implied by the "after" reading. What that memory is was not
  identified, so the subtraction cannot be trusted.
- **Fix:** removed the field. Only the total live heap after loading is measured and quoted.
- **Commit:** `9650551`
- **Update, same day:** re-measuring showed the SerialGC total itself had risen by about 2 MB after
  that change, because `load-once` now called the collector only twice. **Root cause found:** with
  SerialGC, readings taken after one or two `System.gc()` calls are about 2 MB higher than the
  value it settles at; G1 is flat from the first. (The first guess, dead space left by skipping
  compaction, was wrong: `-XX:MarkSweepDeadRatio=0` changed nothing.) What the 2 MB is remains
  unidentified. **Fix:** collect five times before reading. **Commit:** `54adafe`
- **Correction:** that fix did not work. With five collections the SerialGC total was still about
  11.7 MB, not the first session's 9.6 MB, so the call count was not the explanation for
  `load-once` (it did describe the throwaway probe). Reverted in `6fbdc76`. **The SerialGC difference
  stays unexplained**, and SerialGC is no longer used as evidence. The G1 question it was meant to
  answer is tested directly instead: the same G1 collector with 32 MB regions.
- **Lesson:** twice a cause was written down before it was tested.

## 4. A saved result that could not be reproduced from its commit (2026-12-17)
- **Noticed:** in review, before step 1 was reported.
- **Root cause:** `planted-bugs` copied the working tree, including
  documents and results not yet committed, while stamping the last commit and checking only code
  for uncommitted changes.
- **Fix:** it copies the last commit with `git archive`. **Commit:** `be11769`

## 5. The claims check let a figure be rounded in the author's favour (2026-12-17)
- **Noticed:** in review. "under 1.1 ms" with a saved value of 1.11 passed.
- **Root cause:** The check compared only the rounded value.
- **Fix:** words such as "under" and "at least" must be true of the saved value. The new test failed
  before the fix. **Commit:** `f8e3284`

## 6. Snapping looped forever for a query near a pole (2026-12-17)
- **Noticed:** the test run did not finish. A thread dump showed `Snapper.nearest` still running
  after more than ten minutes, called from the "far away" test with latitude -90.
- **Root cause:** The search stops when a ring of grid cells is further out
  than the best point or the 1 km limit. It measured a ring by the cell's width in metres, which is
  almost zero near a pole.
- **Fix:** queries more than 1 km north or south of every point return at once. Tests and CI now have
  time limits, because nothing would have stopped this hang. **Broken:** `05ac5da`. **Commit:** `dfabb57`

## 7. A new graph format crashed commands on the old data file (2026-12-17)
- **Noticed:** the first run of `pfx route` printed a stack trace on the graph built in step 1.
- **Root cause:** The file format changed, and `./pfx` rebuilds the
  program but not the data.
- **Fix:** the message says to rebuild, and a command that cannot run prints one line and exits 2.
  Step 4's `serve` must rebuild an old graph itself. **Commit:** `9eb82db`
- **Changed, 2026-12-25:** `serve` will not rebuild an old graph. It will refuse to start and say how to
  rebuild.

## 8. The build broke on duplicate class files (2026-12-17)
- **Noticed:** tests failed to start on a file named `TestGraphs 2.class`, which no code creates.
- **Root cause:** the project is under `~/Desktop`, which iCloud Drive syncs. It made conflict
  copies of build outputs in `target/`. None were found in `src/` or `.git/`, and `git fsck` passed.
- **Fix:** `./pfx` rebuilds from clean, and local test runs use `mvn clean`. The cause remains while
  the project is in a synced folder. **Commit:** `cfed49b`
- **Afterwards:** Agrim moved the project to `~/Projects/route-engine`, outside iCloud, on
  2026-12-17. A clean build and all tests passed there, no duplicate files were found, and the graph
  files matched the hashes in the saved results.

## 9. A profile blamed the estimate for work it did not do (2026-12-17)
- **Noticed:** the first A* study showed Dijkstra, which computes no estimate, spending 26 to 40% of
  its samples in `SearchRouter.estimate`.
- **Root cause:** the compiler had merged `estimate` into the search loop, and samples from the loop and
  queue were booked to it. Adding `DebugNonSafepoints` alone did not fix it; keeping `estimate`
  un-inlined did.
- **Fix:** `astar-study` refuses to profile without both settings, and profiling is off by default. The
  three wrong profiles stay in `results/astar-study-*.json`; their timings are unaffected.
- **Commit:** `1d4b8bd`

## 10. Dividing by Dijkstra took away part of a real saving (2026-12-17)
- **Noticed:** timed one configuration to a process, A* gained as much as the direct figures from the
  battery runs had said, more than the figures measured against Dijkstra.
- **Root cause:** Dijkstra's speed-up between the two builds was divided out
  of A*'s, although a one-off check suggested it came from the two routers sharing a compiled loop, and
  nothing showed it applied to A* in the same proportion. The rerun's summary script then carried the
  same comparison, which there can only repeat the direct figure; the two identical columns in its test
  run were overlooked.
- **Fix:** no change "against Dijkstra" is reported; A*'s share of Dijkstra's time is. **Commit:** `fc0067f`

## 11. A wrong top speed in the graph file gave wrong routes (2026-12-25)
- **Noticed:** in an independent review. With the header's 110 km/h changed to 100, the graph loaded and
  `verify` passed all 1,000 pairs. Reproduced: of about 39,000 pairs drawn near roads faster than 100, A*
  gave a slower route than Dijkstra on 14, one of them by 8 seconds.
- **Root cause:** The load checks covered the arrays and only asked that the
  speed was above zero, though A* is right only if no road is faster than it.
- **Fix:** every leg of every edge is checked against the top speed on load. **Commit:** `d045378`

## 12. `pfx verify` could pass having checked nothing (2026-12-25)
- **Noticed:** in review. `--pairs 0` with an empty golden list printed `PASSED` and exited 0.
- **Root cause:** Passing meant "no failures", which is also true of no checks.
- **Fix:** exit 2. The same change adds pairs along one edge and a separate Dijkstra: with the search made to
  ignore the direct way along an edge, the older checks saw nothing on the test graph and the new one
  failed. **Commit:** `2650776`

## 13. An impossible coordinate was routed as Victoria Square (2026-12-25)
- **Noticed:** in review. Latitude 394.5682296, longitude 568.0974 gave a route and exit 0.
- **Root cause:** The value in 1e-7 degrees was cast to `int` unchecked, and wrapped.
- **Fix:** one converter checks the range before the cast. **Commit:** `54fe8b1`

## 14. A test that passed on the Mac timed out on CI (2026-12-28)
- **Noticed:** on CI, the test that uses up the day's 2,000 routes hit its 60 s limit. On the Mac it took under a second.
- **Root cause:** The JDK's server reads its no-delay setting once per process. In the test process `DownloadTest` starts a plain server
  first, so the setting was off for ours, and Linux then holds back part of each small reply. The real service sets it before
  its only server starts, and `ServerSettingsTest` checks that in a process of its own, so visitors were not affected.
- **Fix:** Maven turns the setting on for the whole test process. On a copy it read off before the fix and on after. **Commit:** `7b8554d`

## 15. The page tests failed on CI, and could hang on the Mac (2026-12-28)
- **Noticed:** two CI runs each failed one browser test, not the same one. Repeating the tests on the Mac then showed runs that passed but never ended.
- **Root cause:** Both were in the tests. They read the page's text before the page had arrived. And Chrome had started Google's updater, which kept
  open the pipe the tests read Chrome's messages from.
- **Fix:** a page that has not arrived counts as saying nothing yet, and the tests close that pipe themselves. With the page made half a second
  late, all nine browser tests failed before the fix and passed after. **Commit:** `78a2e8d`

## 16. A malformed request body gave a 500 (2026-12-28)
- **Noticed:** in review. In public mode the body `from=%` returned 500, and the log got a stack trace that quoted part of the request.
  Trying other bad bodies then found more: one cut short or badly chunked got no reply, and a chunk length too big for
  32 bits left no line in the log either.
- **Root cause:** `URLDecoder` throws `IllegalArgumentException` for a broken percent code, and nothing caught it. Failures to read the body were
  not caught either. The JDK's server also reads the rest of a request while closing it, and if that fails it drops a reply not yet sent.
- **Fix:** both are a 400 `bad_request` with none of the request's text in the log; the reply is sent before closing; and the log line is always
  written. Tests cover broken percent codes, 2,000 bodies of random bytes and six that cannot be read. **Commit:** `2bed314`

## 17. The test for flickering names failed on CI (2026-12-28)
- **Noticed:** both CI runs of the dark map said a road's name flickered while zooming in. On the Mac the test passed.
- **Root cause:** in the test. The page promises that a name that goes stays away for a second. The test asked that it not return during the whole
  zoom, which is the same only if the zoom is quick. On CI the steps of a zoom came far apart: the test took 66 s against 15 on the Mac.
  Slowing the processor did not show it; waiting 0.3 s between steps did. The likely reason for the slowness is that three tabs were open together; I did not prove that.
- **Fix:** the test times each absence by the page's own clock, and the screens are tested one at a time. It passes with steps 0.3 and 0.7 s apart, and
  with the page's one-second rule taken out, it fails. **Commit:** `41034da`

## 18. The test that drags an end failed on CI, some of the time (2026-12-30)
- **Noticed:** on two commits in a row, one of the two CI runs said the pin was not under the pointer: `1039,558.7` is not `1030,552.7`. That is one step
  of the drag. The other run of each commit passed, and so did every run on the Mac.
- **Likely cause:** in the test. It read the pin's place 30 ms after the last step, but the page moves the pin when it draws its next frame.
  CI's log does not say when frames were drawn, so **it cannot prove this**. On the Mac, with every frame made 60 ms late, the test failed with the same numbers.
  Slowing the processor, or running eight copies at once, did not show it.
- **Fix:** the test waits until the pin is still, for at most ten seconds, and after the last step for two drawn frames. Then it checks once, to the same pixel.
  It passes with frames 60 ms late, and fails if the page keeps the pin one step behind.
- **The same weakness elsewhere:** late frames also broke the checks that names come along with a dragged map, that + and - zoom, that the car is in the middle, and
  that the map is dark at night. They wait in the same way now.
- **A separate failure, on Linux:** all 30 browser tests passed, then deleting Chrome's temporary folder failed with `ENOTEMPTY`. It is not in the logs of the CI runs above. Probably
  Chrome's helpers were still writing there. The tests now ask Chrome to close, wait for it and its helpers, and only warn if the folder still cannot be deleted.
- **Commit:** `9bcb2d7`
