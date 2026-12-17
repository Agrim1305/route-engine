# Failures

Everything that broke: how it was noticed, the root cause, the fix, and the commit.
Failures caused by the author (human or AI) are recorded the same way. Newest last.

## 1. First Overpass download died with HTTP 502 (2026-12-17)
- **Noticed:** the first real download exited 1 with `urllib.error.HTTPError: HTTP Error 502: Bad Gateway`.
- **Root cause:** author's mistake (Claude). The script retried only 429 and 504 and treated every
  other status as fatal, so a passing gateway error ended the run.
- **Fix:** retry 429, 502, 503, 504 and network errors. `DownloadTest` runs the script against a
  local server that returns a 502 first; it failed before the fix and passes after.
- **Commit:** `a656fa5`

## 2. Download gave up: HTTP 502 on every attempt (2026-12-17)
- **Noticed:** after fix 1 the download retried five times, then stopped with
  "Overpass failed 5 times".
- **Investigation:** the server's status page said it was "currently at capacity" with its queue
  full. Tiny test queries succeeded but took 35 to 42 s, with or without the `[date:]` pin, so the
  pin was not the cause (checked for small queries only).
- **Root cause:** the server was overloaded (outside our control), and the author's script
  (Claude) split an area into tiles only on 504 or a query timeout, never on repeated 502s.
- **Fix:** split after three 502s or 504s, and double the wait between retries as the server asks.
  A new case in `DownloadTest` failed before the fix and passes after.
- **Commit:** `ae9d7b3`
- **Afterwards:** the next run got the whole area on its third attempt, so no split was needed.
  The split after repeated 502s has only run against the test's local server, not the real one.
