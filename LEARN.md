# What this project has taught

In plain English. The evidence is in [MEASUREMENTS.md](MEASUREMENTS.md) and [FAILURES.md](FAILURES.md).

## Why the first profile said Dijkstra was computing estimates

Dijkstra uses no estimate, and never calls the method that computes one. Yet the first profile put
26% <!-- claim: results/astar-study-1.json /profile/dijkstra/percentByArea/estimate -->,
26% <!-- claim: results/astar-study-2.json /profile/dijkstra/percentByArea/estimate --> and
40% <!-- claim: results/astar-study-3.json /profile/dijkstra/percentByArea/estimate --> of Dijkstra's
samples there, in three runs. The profile was wrong, not the search.

**What a sampling profiler does.** Java Flight Recorder looks at the running thread many times a
second and notes where the processor is. What it sees is an address in machine code, which it then
has to translate back into the name of a Java method.

**Where the translation goes wrong.**

- While the program runs, the JVM compiles busy Java into machine code. To save the cost of a call it
  copies small methods into the method that calls them ("inlining"). `estimate` was copied into the
  search loop, so one block of machine code held both, mixed together. Dijkstra and A* run that same
  block, so the estimate's instructions sit inside the code Dijkstra runs even though it skips them.
- To translate an address, the profiler relies on notes the compiler leaves about which method each
  stretch of machine code came from. By default the notes are kept only for certain spots
  (safepoints, where the JVM may pause a thread), which is all the JVM itself needs. A sample between
  two notes is named after a note nearby, which may belong to a different, copied-in method.

So time spent in the search loop and the queue was booked to `estimate`.

**What fixed it.** Two JVM settings, used together:

```
-XX:+UnlockDiagnosticVMOptions -XX:+DebugNonSafepoints
-XX:CompileCommand=dontinline,routeengine/route/SearchRouter.estimate
```

- `DebugNonSafepoints` keeps the notes between safepoints too (`UnlockDiagnosticVMOptions` only
  allows it to be set). **On its own it did not fix this.**
- `dontinline` keeps `estimate` as its own block of machine code, so a sample is booked to it only
  when the processor really is in it.

With both, Dijkstra's share in the estimate is
0.2% <!-- claim: results/astar-profile-1.json /profile/dijkstra/percentByArea/estimate -->,
0.3% <!-- claim: results/astar-profile-2.json /profile/dijkstra/percentByArea/estimate --> and
0.3% <!-- claim: results/astar-profile-3.json /profile/dijkstra/percentByArea/estimate -->. Why the
first setting was not enough alone was not investigated, so the explanation above is the general
one and may not be the whole story.

**What is still not right.**

- Stopping a method being inlined changes the program being measured. A profile is only used to say
  where time goes, never how long a search takes. `pfx astar-study` refuses to profile without both
  settings.
- Even the corrected profile books less of A*'s time to the estimate than timed experiments imply
  (MEASUREMENTS.md, step 3, part 5). Treat a profile as a lead, then change one thing and time it.

**What caught it:** asking the profiler about something whose answer was already known. Dijkstra's
share in the estimate has to be about zero.
