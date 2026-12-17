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

open_apps() {
  lsappinfo list | awk '
    /^ *[0-9]+\) "/ { name = $0; sub(/^ *[0-9]+\) "/, "", name); sub(/".*/, "", name) }
    /type="Foreground"/ { print name }' | sort
}

if [ "${DRY_RUN:-}" != 1 ]; then
  problems=""
  pmset -g batt | head -1 | grep -q "AC Power" || problems+="- plug in the charger"$'\n'
  [ "$(pmset -g | awk '/lowpowermode/ {print $2}')" != 1 ] || problems+="- turn Low Power Mode off"$'\n'
  others=$(open_apps | grep -vxE 'Finder|Terminal|iTerm2|Ghostty|Warp' || true)
  [ -z "$others" ] || problems+="- quit: $(echo "$others" | paste -sd, -)"$'\n'
  ! pgrep -x claude >/dev/null || problems+="- quit the Claude app with Cmd-Q and end any Claude Code sessions"$'\n'
  [ -z "$(git status --porcelain -- src scripts pom.xml pfx golden planted-bugs.json)" ] ||
    problems+="- commit or discard the code changes"$'\n'
  if [ -n "$problems" ]; then
    printf 'Not started. First:\n%s' "$problems" >&2
    exit 1
  fi
  caffeinate -is -w $$ & # no sleeping part-way
fi

mvn -q -B -DskipTests clean package
mkdir -p "$out"
{
  date -u '+started %Y-%m-%dT%H:%M:%SZ'
  pmset -g batt | head -1
  pmset -g | grep lowpowermode || true
  echo "open apps: $(open_apps | paste -sd, -)"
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
