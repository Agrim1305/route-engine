#!/usr/bin/env bash
# Times Dijkstra, the old A* estimate and the chord alone: one JVM per configuration, on the merged
# and unmerged graphs, three runs each. Run it from a terminal, on mains power, with every other app
# closed. DRY_RUN=1 skips the checks and does a tiny run into target/dry-run, to test this script.
set -euo pipefail
cd "$(dirname "$0")/.."

out=results/isolated
pairs=1000 warmup=200 rounds=3 runs=3 settle=60 pause=10
if [ "${DRY_RUN:-}" = 1 ]; then
  out=target/dry-run
  pairs=20 warmup=5 rounds=1 runs=1 settle=0 pause=0
fi

. scripts/quiet_mac.sh
[ "${DRY_RUN:-}" = 1 ] || require_quiet_mac

mvn -q -B -DskipTests clean package
mkdir -p "$out"
{
  conditions
} >"$out/conditions.txt"
echo "Letting the machine settle for ${settle}s..."
sleep "$settle"

configs=(merged:dijkstra merged:astar-great-circle merged:astar-chord
  unmerged:dijkstra unmerged:astar-great-circle unmerged:astar-chord)
for run in $(seq 1 "$runs"); do
  for k in 0 1 2 3 4 5; do
    config=${configs[$(((k + run - 1) % 6))]} # each run starts one configuration later
    echo "run $run of $runs: $config"
    java -jar target/pfx.jar query-bench \
      --graph merged=data/adelaide.graph --graph unmerged=data/adelaide-unmerged.graph \
      --pairs "$pairs" --warmup "$warmup" --rounds "$rounds" --seed 1 \
      --only "$config" --out "$out/${config/:/-}-$run.json"
    sleep "$pause"
  done
done

python3 -I scripts/summarise_isolated.py "$out"
echo
echo "DONE. Reopen Claude and say the runs have finished."
