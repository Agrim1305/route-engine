#!/usr/bin/env python3
"""Turn the one-configuration-per-process runs of bench_isolated.sh into the derived figures.

Usage: summarise_isolated.py results/isolated    (writes summary.json there)
"""
import json
import pathlib
import statistics
import sys

GRAPHS = ("merged", "unmerged")
LABELS = {"dijkstra": "dijkstra", "astar-great-circle": "before", "astar-chord": "after"}


def faster_percent(new, old):
    return 100 * (1 - new / old)


def percentile(values, percent):
    """Nearest rank, as in query-bench, whose p95 is saved with each run."""
    return sorted(values)[-(-percent * len(values) // 100) - 1]


def per_pair(runs):
    """Each pair's median time over every round of every run."""
    pairs = runs[0]["pairs"]
    return [statistics.median(ms for run in runs for ms in run["allMillis"][i::pairs]) for i in range(pairs)]


def summarise(folder):
    summary = {"graphs": {}}
    hashes, commits = set(), set()
    for graph in GRAPHS:
        runs = {}
        for algorithm, label in LABELS.items():
            files = sorted(folder.glob(f"{graph}-{algorithm}-[0-9].json"))
            if not files:
                sys.exit(f"no runs of {graph} {algorithm} in {folder}")
            runs[label] = [json.loads(f.read_text()) for f in files]
            hashes.update(run["answersHash"] for run in runs[label])
            commits.update(run["run"]["commit"] for run in runs[label])
        entry = summary["graphs"][graph] = {}
        for label, data in runs.items():
            entry[label] = {key: statistics.median(run[key] for run in data) for key in ("medianMillis", "p95Millis")}
            p99s = [percentile(run["allMillis"], 99) for run in data]
            entry[label] |= {"p99Millis": statistics.median(p99s), "p99MillisByRun": p99s}

        medians = {label: [run["medianMillis"] for run in data] for label, data in runs.items()}
        by_run = [faster_percent(a, b) for a, b in zip(medians["after"], medians["before"])]
        entry["aStarFasterPercent"] = statistics.median(by_run)
        entry["aStarFasterPercentByRun"] = by_run
        # A run has one Dijkstra time, so the *change* in this share is the direct change over again.
        entry["aStarShareOfDijkstraPercent"] = {
            label: statistics.median(100 * a / d for a, d in zip(medians[label], medians["dijkstra"]))
            for label in ("before", "after")}

        times = {label: per_pair(data) for label, data in runs.items()}
        pairs = range(len(times["before"]))
        slowest = sorted(pairs, key=lambda i: times["before"][i])[-max(1, len(pairs) // 20):]
        for name, members in (("allPairs", pairs), ("oldAStarSlowest", slowest)):
            entry[name] = {
                "pairs": len(members),
                "medianMillis": {label: statistics.median(times[label][i] for i in members) for label in times},
                "pairsSlowerThanDijkstra": {
                    label: sum(times[label][i] > times["dijkstra"][i] for i in members)
                    for label in ("before", "after")},
            }
    if len(hashes) != 1:
        sys.exit(f"the configurations did not get the same travel times: {len(hashes)} different answers")
    summary["distinctAnswerSets"] = len(hashes)
    summary["commits"] = sorted(commits)
    return summary


def main():
    folder = pathlib.Path(sys.argv[1])
    summary = summarise(folder)
    (folder / "summary.json").write_text(json.dumps(summary, indent=2) + "\n")
    print("\nmedian ms       Dijkstra  A* before  A* after   A* faster   A* as % of Dijkstra")
    for graph, entry in summary["graphs"].items():
        share = entry["aStarShareOfDijkstraPercent"]
        print(f"{graph:<12} {entry['dijkstra']['medianMillis']:>11.2f} {entry['before']['medianMillis']:>10.2f}"
              f" {entry['after']['medianMillis']:>9.2f} {entry['aStarFasterPercent']:>10.0f}%"
              f" {share['before']:>10.0f} -> {share['after']:.0f}")


if __name__ == "__main__":
    main()
