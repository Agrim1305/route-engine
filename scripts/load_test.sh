#!/usr/bin/env bash
# The load test of DECISIONS.md, entries 32 to 38. Run it from a terminal, on mains power, with every other
# app closed: about 95 minutes for everything.
#
#   scripts/load_test.sh                 every part, in order
#   scripts/load_test.sh climb queue     only these: noise, health, climb, queue, check
#
# A part already finished at this commit is skipped. DRY_RUN=1 skips the checks on the Mac and does a tiny run
# into data/load-dry-run, to test this script; it does not show what the service did.
set -euo pipefail
cd "$(dirname "$0")/.."

out=results/load logs=data/load-logs
seconds=30 warmup=(--warmup-seconds 30) route_options=() settle=60 short_pause=30 long_pause=60
fixed_rate=1000 climb=600:200:4000
if [ "${DRY_RUN:-}" = 1 ]; then
  out=data/load-dry-run logs=data/load-dry-run/logs
  # At rates this low macOS wakes the client late, which says nothing about the real rates.
  seconds=1 warmup=(--warmup-seconds 1) route_options=(--warmup-rate 50 --max-late-millis 1000 --min-sent-percent 1)
  settle=0 short_pause=0 long_pause=0 fixed_rate=40 climb=20:20:60
fi

all_parts="noise health climb queue check"
for part in "$@"; do
  case " $all_parts " in *" $part "*) ;; *) echo "no such part: $part. There are: $all_parts" >&2; exit 2 ;; esac
done
asked=" ${*:-$all_parts} "

. scripts/quiet_mac.sh
[ "${DRY_RUN:-}" = 1 ] || require_quiet_mac

server=""
work=$(mktemp -d)
trap '[ -z "$server" ] || kill "$server" 2>/dev/null || true; rm -rf "$work"' EXIT
commit=$(git rev-parse HEAD)
summarise() { python3 -I scripts/summarise_load.py "$@"; }

stop() {
  echo "STOPPED in $part: $1" >&2
  [ "$part" != noise ] || echo "Every later part depends on $fixed_rate requests a second passing, so none was started." >&2
  echo "Parts finished before it are kept. To go on from here, run the same command again." >&2
  exit 1
}

# What a command says about the service: shown, except in a dry run.
say() {
  if [ "${DRY_RUN:-}" = 1 ] && [ "$part" != health ]; then
    "$@" >>"$logs/output.txt" 2>&1
  else
    "$@"
  fi
}

# one <name> <jar> <queue> <load-test options>: a new server, one client run, and what the logs add to it.
one() {
  local name=$1 jar=$2 queue=$3 log=$logs/$part-$1 port="" i
  shift 3
  echo "$(date +%H:%M:%S) $part: $name"
  java "-Xlog:gc:file=$log-server-gc.log:utctime:filecount=0" -jar "$jar" serve --port 0 --queue "$queue" \
    >"$log-server.log" 2>"$log-server-errors.log" &
  server=$!
  for i in $(seq 100); do
    port=$(sed -n '1s/.*"event":"start".*"port":\([0-9]*\).*/\1/p' "$log-server.log")
    [ -z "$port" ] || break
    kill -0 "$server" 2>/dev/null || break
    sleep 0.2
  done
  [ -n "$port" ] || stop "the server did not start: $(cat "$log-server-errors.log")"
  say java "-Xlog:gc:file=$log-client-gc.log:utctime:filecount=0" -jar "$work/pfx.jar" load-test \
    --port "$port" --server-pid "$server" --answers "$work/answers.json" --seconds "$seconds" "${warmup[@]}" \
    --out "$out/$part/$name.json" "$@" || stop "run $name did not pass; the line above and $out/$part/$name.json say why"
  kill "$server"
  wait "$server" || true # it reports the signal that ended it
  server=""
  summarise run "$out/$part/$name.json" "$log-server.log" "$log-server-gc.log" "$log-client-gc.log" ||
    stop "could not read the logs of $name"
  { echo "after $name:"; pmset -g therm; } >>"$out/$part/conditions.txt"
}

# The same commit with A*'s estimate halved: right answers, more searching (entry 37).
build_slowed() {
  local copy=$work/slowed file=src/main/java/routeengine/route/SearchRouter.java
  mkdir "$copy"
  git archive HEAD | tar -x -C "$copy"
  [ "$(grep -cF 'meters * 3600 / graph.maxSpeedKmh' "$copy/$file")" = 1 ] || stop "cannot plant the slowdown in $file"
  sed -i.bak 's|meters \* 3600 / graph.maxSpeedKmh|meters * 1800 / graph.maxSpeedKmh|' "$copy/$file"
  (cd "$copy" && mvn -q -B -DskipTests package) || stop "the slowed copy does not build"
  cp "$copy/target/pfx.jar" "$work/slowed.jar"
  # Run in the copy, which is no git repository, so the result does not claim to be this commit's.
  (cd "$copy" && java -jar target/pfx.jar verify --graph "$root/data/adelaide.graph" \
    --out "$root/$out/check/slowed-verify.json") || stop "the slowed copy gives wrong answers"
}
root=$PWD

noise() {
  local run
  for run in 1 2 3 4 5; do
    one "astar-$run" "$work/pfx.jar" 16 ${route_options[@]+"${route_options[@]}"} --rates "$fixed_rate" --must-pass
    sleep "$short_pause"
  done
}

health() {
  if [ "${DRY_RUN:-}" = 1 ]; then # at the real rates and limit, long enough to judge the client by
    local seconds=10 warmup=(--warmup-seconds 10)
  fi
  one health-1 "$work/pfx.jar" 16 --ask health --rates 1000,2000,4000
  sleep "$short_pause"
}

climb() {
  local run k names=(astar dijkstra) name
  for run in 1 2 3; do
    for k in 0 1; do
      name=${names[$(((k + run - 1) % 2))]} # each run starts one later
      one "$name-$run" "$work/pfx.jar" 16 ${route_options[@]+"${route_options[@]}"} --ask "$name" \
        --climb "$climb" --again "$again"
      sleep "$long_pause"
    done
  done
}

queue() {
  local run k sizes=(4 16 64) size rates
  rates=$(summarise queue-rates "$out") || stop "there are no rates to try"
  for run in 1 2 3; do
    for k in 0 1 2; do
      size=${sizes[$(((k + run - 1) % 3))]}
      one "queue$size-$run" "$work/pfx.jar" "$size" ${route_options[@]+"${route_options[@]}"} --rates "$rates"
      sleep "$long_pause"
    done
  done
}

check() {
  local run k builds=(base same slowed) build jar
  for run in 1 2 3; do
    for k in 0 1 2; do
      build=${builds[$(((k + run - 1) % 3))]}
      jar=$work/pfx.jar
      [ "$build" != slowed ] || jar=$work/slowed.jar
      one "$build-$run" "$jar" 16 ${route_options[@]+"${route_options[@]}"} --rates "$fixed_rate"
      sleep "$short_pause"
    done
  done
}

again=$fixed_rate
part="getting ready"
mkdir -p "$out" "$logs"
todo=""
for part in $all_parts; do
  case "$asked" in *" $part "*) ;; *) continue ;; esac
  if [ "$(summarise state "$part" "$out" "$commit")" = missing ]; then
    todo+="$part "
  else
    echo "skipping $part: finished at this commit ($out/$part.json)"
  fi
done

if [ -n "$todo" ]; then
  # Needed first, and cheap to find out before the wait.
  case "$todo" in *check*) needs=noise ;; *) needs="" ;; esac
  case "$todo" in *climb*) needs="noise health" ;; *queue*) needs="$needs climb" ;; esac
  for need in $needs; do
    case "$todo" in *"$need "*) continue ;; esac
    [ "$(summarise state "$need" "$out" "$commit")" != missing ] || { part=${todo% }; stop "run $need first"; }
  done

  mvn -q -B -DskipTests clean package
  cp target/pfx.jar "$work/pfx.jar"
  java -jar "$work/pfx.jar" load-pairs --seed 1 --out "$work/pairs.json"
  java -jar "$work/pfx.jar" route --file "$work/pairs.json" --out "$work/answers.json" >/dev/null
  for part in $todo; do
    if [ -e "$out/$part" ]; then # from a run that stopped, or another commit
      mkdir -p "$logs/earlier"
      mv "$out/$part" "$logs/earlier/$part-$(date +%Y%m%dT%H%M%S)"
    fi
    mkdir -p "$out/$part"
    conditions >"$out/$part/conditions.txt"
  done
  case "$todo" in *check*) part=check; build_slowed ;; esac
  echo "Letting the machine settle for ${settle}s..."
  sleep "$settle"
  for part in $todo; do
    "$part"
    say summarise part "$part" "$out" "$commit" ||
      [ "$(summarise state "$part" "$out" "$commit")" = bad ] || stop "its runs could not be summed up"
  done
fi

bad=""
for part in $all_parts; do
  case "$asked" in *" $part "*) [ "$(summarise state "$part" "$out" "$commit")" = ok ] || bad+="$part " ;; esac
done
echo
if [ -n "$bad" ] && [ "${DRY_RUN:-}" != 1 ]; then
  echo "FINISHED, but not as it should be: ${bad}(see $out). Reopen Claude and say so. Running it again will not repeat it."
  exit 1
fi
echo "DONE. Reopen Claude and say the runs have finished."
