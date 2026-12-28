#!/usr/bin/env python3
"""Turn the runs of load_test.sh into the figures it reports. DECISIONS.md, entries 32 to 38, has the rules.

  run RUN.json SERVER.log SERVER-GC.log CLIENT-GC.log   add waiting times, garbage collection and settings
  part NAME FOLDER COMMIT    write FOLDER/NAME.json from FOLDER/NAME/*.json; exit 1 if the check did not work
  state NAME FOLDER COMMIT   print missing, ok or bad
  queue-rates FOLDER         print the two rates to try queue sizes at
  report FOLDER COMMIT OUT.json   middles, ranges and totals across the finished runs, for MEASUREMENTS.md
"""
import json
import pathlib
import re
import statistics
import sys
from datetime import datetime

PAUSE = re.compile(r"\[([^]]+)\].*\bPause\b.* ([\d.]+)ms$")


def percentile(values, percent):
    """Nearest rank, as in the Java code."""
    return sorted(values)[max(0, -(-percent * len(values) // 100) - 1)]


def utc(time):
    """Times as text that sorts: the logs and results are all in UTC, with more or fewer decimals."""
    return time.removesuffix("Z").removesuffix("+0000")


def pauses(gc_log, start, end):
    found = [float(m[2]) for m in map(PAUSE.match, gc_log.read_text().splitlines())
             if m and start <= utc(m[1]) <= end]
    return {"pauses": len(found), "totalMillis": sum(found), "longestMillis": max(found, default=0)}


def add_logs(run_file, server_log, server_gc, client_gc):
    run = json.loads(run_file.read_text())
    with server_log.open() as lines:
        run["server"] = json.loads(next(lines))
        asked = [json.loads(line) for line in lines if '"path":"/route"' in line]
    waits = [(utc(line["time"]), line["waitMillis"]) for line in asked if "waitMillis" in line]
    for step in run["steps"]:
        start, end = utc(step["started"]), utc(step["ended"])
        step["serverGc"] = pauses(server_gc, start, end)
        step["clientGc"] = pauses(client_gc, start, end)
        waited = [wait for time, wait in waits if start <= time <= end]
        if waited:
            step["waitMillis"] = {f"p{p}": percentile(waited, p) for p in (50, 95, 99)} | {"max": max(waited)}
    run_file.write_text(json.dumps(run, indent=2) + "\n")


def runs(folder, part, prefix, commit):
    files = sorted((folder / part).glob(f"{prefix}-[0-9].json"))
    if not files:
        sys.exit(f"no runs of {part} {prefix} in {folder}")
    found = [json.loads(f.read_text()) for f in files]
    for file, run in zip(files, found):
        if run["run"]["commit"] != commit:
            sys.exit(f"{file} is from commit {run['run']['commit']}, not {commit}")
        if "problem" in run:
            sys.exit(f"{file}: {run['problem']}")
    return found


def finished(folder, part, commit):
    file = folder / f"{part}.json"
    summary = json.loads(file.read_text()) if file.exists() else {}
    return summary if summary.get("commit") == commit else None


def needed(folder, part, commit):
    return finished(folder, part, commit) or sys.exit(f"run the {part} part first: it has not finished at this commit")


def only_step(run):
    """The step of a fixed-rate run, which means nothing unless it passed."""
    step, = run["steps"]
    if step["verdict"] != "PASSED":
        sys.exit(f"{step['perSecond']} a second: {step['verdict']}, {step['failedPercent']:.2f}% failed; "
                 "this part cannot be judged")
    return step


def noise(folder, commit):
    steps = [only_step(run) for run in runs(folder, "noise", "astar", commit)]
    result = {"perSecond": steps[0]["perSecond"], "ok": True}
    for p in ("p50", "p95"):
        values = [step["latencyMillis"][p] for step in steps]
        gap = 100 * (max(values) - min(values)) / statistics.median(values)
        result[p] = {"millisByRun": values, "gapPercent": gap, "allowedPercent": max(5, 2 * gap)}
    return result


def health(folder, commit):
    run, = runs(folder, "health", "health", commit)
    keys = ("perSecond", "sentPerSecond", "lateMillis", "latencyMillis", "failedPercent", "clientCores",
            "serverCores", "verdict")
    passed = [step["perSecond"] for step in run["steps"] if step["verdict"] == "PASSED"]
    return {"top": max(passed, default=0), "steps": [{key: step[key] for key in keys} for step in run["steps"]],
            "ok": True}


def passed_at(run, rate):
    """The last try at a rate on the way up, if it passed."""
    tries = [s for s in run["steps"] if s["perSecond"] == rate and not s.get("repeat")]
    return tries[-1] if tries and tries[-1]["verdict"] == "PASSED" else None


def heat(run, allowed):
    """How much slower the repeated rate was than the first time, or None if it was not repeated."""
    again = [s for s in run["steps"] if s.get("repeat")]
    if not again or "p50" not in again[0]["latencyMillis"]:
        return None
    first = passed_at(run, again[0]["perSecond"])["latencyMillis"]["p50"]
    slower = 100 * (again[0]["latencyMillis"]["p50"] / first - 1)
    return {"perSecond": again[0]["perSecond"], "slowerPercent": slower, "affected": slower > allowed}


def above(high, low):
    """Every run of one got further than any run of the other, which was stopped by failures and nothing else."""
    return (min(run["top"] for run in high) > max(run["top"] for run in low)
            and all(run["stoppedBy"] == "failures" for run in low))


def choose(astar, dijkstra, shared):
    """Which algorithm should be the default (entries 26 and 33), and why."""
    if above(astar, dijkstra):
        return "astar", "its lowest top rate is above Dijkstra's highest"
    if above(dijkstra, astar):
        return "dijkstra", "its lowest top rate is above A*'s highest"
    tops = [[run["top"] for run in runs] for runs in (astar, dijkstra)]
    apart = min(tops[0]) > max(tops[1]) or min(tops[1]) > max(tops[0])
    # Apart and still here: above() refused, because failures did not end every run of the lower one.
    first = ("the client ended a run with a lower top rate, so the top rates do not decide" if apart
             else "the top rates overlap")
    if not shared:
        return "astar", f"{first}; no rate passed in every run: undecided, so the default stays"
    middle = {name: statistics.median(p99s) for name, p99s in shared["p99ByRun"].items()}
    spread = max(max(p99s) - min(p99s) for p99s in shared["p99ByRun"].values())
    if abs(middle["astar"] - middle["dijkstra"]) <= spread:
        return "astar", f"{first}; the p99s differ by no more than the runs do: a tie, so the default stays"
    return min(middle, key=middle.get), f"{first}; it has the lower p99 at the highest rate all runs passed"


def climb(folder, commit):
    allowed = needed(folder, "noise", commit)["p50"]["allowedPercent"]
    client_top = needed(folder, "health", commit)["top"]
    result, every = {}, {}
    for name in ("astar", "dijkstra"):
        every[name] = runs(folder, "climb", name, commit)
        by_run = [run["climb"] | {"latencyMillis": (passed_at(run, run["climb"]["top"]) or {}).get("latencyMillis"),
                                  "heat": heat(run, allowed)} for run in every[name]]
        middle = sorted(by_run, key=lambda run: (run["top"], (run["latencyMillis"] or {}).get("p99", 0)))[len(by_run) // 2]
        result[name] = {"middle": middle, "lowestTop": min(run["top"] for run in by_run),
                        "highestTop": max(run["top"] for run in by_run), "runs": by_run}
    everything = every["astar"] + every["dijkstra"]
    rates = [s["perSecond"] for s in everything[0]["steps"] if all(passed_at(run, s["perSecond"]) for run in everything)]
    shared = None
    if rates:
        shared = {"perSecond": max(rates), "p99ByRun": {
            name: [passed_at(run, max(rates))["latencyMillis"]["p99"] for run in every[name]] for name in every}}
    default, why = choose(result["astar"]["runs"], result["dijkstra"]["runs"], shared)
    top = max(result[name]["highestTop"] for name in every)
    return result | {"highestRateAllPassed": shared, "default": default, "why": why,
                     "clientManagedMoreOnHealth": client_top > top, "ok": True}


def queue_rates(climbed):
    top = climbed["astar"]["middle"]["top"]
    return [top, top * 5 // 4] if top else sys.exit("no rate passed with A*, so there is none to try queue sizes at")


def queue(folder, commit):
    result = {"ok": True, "rates": queue_rates(needed(folder, "climb", commit)), "sizes": {}}
    for size in (4, 16, 64):
        found = runs(folder, "queue", f"queue{size}", commit)
        rows = result["sizes"][str(size)] = []
        for i, rate in enumerate(result["rates"]):
            steps = [run["steps"][i] for run in found]
            row = {"perSecond": rate, "verdicts": [step["verdict"] for step in steps]}
            row["busyPercentByRun"] = [100 * step["failures"]["busy503"] / step["requests"] for step in steps]
            row["busyPercent"] = statistics.median(row["busyPercentByRun"])
            for what in ("waitMillis", "latencyMillis"):
                row[what] = {p: statistics.median(values) for p in ("p50", "p95", "p99")
                             if (values := [step[what][p] for step in steps if p in step.get(what, {})])}
            rows.append(row)
    return result


def slower(candidate, base, allowed):
    """The regression rule: by how much each percentile's middle run is slower, and whether that is too much."""
    result = {"tooSlow": False}
    for p in ("p50", "p95"):
        percent = 100 * (statistics.median(candidate[p]) / statistics.median(base[p]) - 1)
        result[p] = {"slowerPercent": percent, "allowedPercent": allowed[p]["allowedPercent"]}
        result["tooSlow"] |= percent > allowed[p]["allowedPercent"]
    return result


def check(folder, commit):
    allowed = needed(folder, "noise", commit)
    times = {}
    for build in ("base", "same", "slowed"):
        steps = [only_step(run) for run in runs(folder, "check", build, commit)]
        times[build] = {p: [step["latencyMillis"][p] for step in steps] for p in ("p50", "p95")}
    same, slowed = (slower(times[build], times["base"], allowed) for build in ("same", "slowed"))
    return {"millisByRun": times, "same": same, "slowed": slowed, "ok": slowed["tooSlow"] and not same["tooSlow"]}


def spread(values):
    return {"middle": statistics.median(values), "lowest": min(values), "highest": max(values)}


def seconds(step):
    # Python before 3.11 cannot read the Z.
    started, ended = (datetime.fromisoformat(utc(step[key])) for key in ("started", "ended"))
    return (ended - started).total_seconds()


def across(steps):
    result = {p: spread([step["latencyMillis"][p] for step in steps]) for p in ("p50", "p95", "p99")}
    return result | {
        "serverCpuMillisPerReply": spread([1000 * step["serverCores"] * seconds(step) / step["ok"] for step in steps]),
        "gcPausedPercent": spread([step["serverGc"]["totalMillis"] / 10 / seconds(step) for step in steps])}


def report(folder, commit):
    climbs = {name: runs(folder, "climb", name, commit) for name in ("astar", "dijkstra")}
    rates = {}
    for name, found in climbs.items():
        for rate in sorted({step["perSecond"] for step in found[0]["steps"]}):
            if all(steps := [passed_at(run, rate) for run in found]):
                rates.setdefault(str(rate), {})[name] = across(steps)
    top = needed(folder, "climb", commit)["astar"]["middle"]["top"]
    queue16 = runs(folder, "queue", "queue16", commit)
    noisy = [only_step(run) for run in runs(folder, "noise", "astar", commit)]
    last = {}
    for p in ("p50", "p95"):
        others = [step["latencyMillis"][p] for step in noisy[:-1]]
        middle = statistics.median(others)
        last[p] = {"slowerMillis": noisy[-1]["latencyMillis"][p] - middle,
                   "laterMillis": noisy[-1]["lateMillis"][p] - statistics.median(s["lateMillis"][p] for s in noisy[:-1]),
                   "gapPercentOfTheOthers": 100 * (max(others) - min(others)) / middle}
    # /health replies carry no route, so they are not counted as checked.
    routes = (climbs["astar"] + climbs["dijkstra"] + runs(folder, "noise", "astar", commit)
              + [run for size in (4, 16, 64) for run in runs(folder, "queue", f"queue{size}", commit)]
              + [run for build in ("base", "same", "slowed") for run in runs(folder, "check", build, commit)])
    steps = [step for run in routes for step in run["steps"]]
    return {"passedByAllRuns": rates,
            "repeated": {name: across([run["steps"][-1] for run in found]) for name, found in climbs.items()},
            "topRateWithQueue16": across([run["steps"][[s["perSecond"] for s in run["steps"]].index(top)] for run in queue16]),
            "lastNoiseRun": last,
            "replies": {"runs": len(routes), "checked": sum(step["ok"] for step in steps),
                        "wrong": sum(step["wrongAnswers"] for step in steps)}}


PARTS = {"noise": noise, "health": health, "climb": climb, "queue": queue, "check": check}


def main():
    command, *rest = sys.argv[1:]
    if command == "run":
        add_logs(*map(pathlib.Path, rest))
    elif command == "queue-rates":
        print(",".join(map(str, queue_rates(json.loads((pathlib.Path(rest[0]) / "climb.json").read_text())))))
    elif command == "report":
        folder, commit, out = pathlib.Path(rest[0]), rest[1], pathlib.Path(rest[2])
        out.write_text(json.dumps({"commit": commit} | report(folder, commit), indent=2) + "\n")
    else:
        part, folder, commit = rest[0], pathlib.Path(rest[1]), rest[2]
        if command == "state":
            summary = finished(folder, part, commit)
            print("missing" if summary is None else "ok" if summary["ok"] else "bad")
            return
        summary = {"part": part, "commit": commit} | PARTS[part](folder, commit)
        text = json.dumps(summary, indent=2)
        (folder / f"{part}.json").write_text(text + "\n")
        print(text)
        if not summary["ok"]:
            sys.exit("The regression check did not work: the same commit must pass and the slowed one must fail.")


if __name__ == "__main__":
    main()
