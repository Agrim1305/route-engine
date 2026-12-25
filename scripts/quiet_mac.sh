# Sourced by the benchmark scripts: what a Mac must be like before anything is timed on it.

open_apps() {
  lsappinfo list | awk '
    /^ *[0-9]+\) "/ { name = $0; sub(/^ *[0-9]+\) "/, "", name); sub(/".*/, "", name) }
    /type="Foreground"/ { print name }' | sort
}

# Stops the script unless the Mac is ready, and keeps it awake until the script ends.
require_quiet_mac() {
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
}

conditions() {
  date -u '+started %Y-%m-%dT%H:%M:%SZ'
  pmset -g batt | head -1
  pmset -g | grep lowpowermode || true
  echo "open apps: $(open_apps | paste -sd, -)"
}
