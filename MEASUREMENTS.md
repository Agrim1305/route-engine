# Measurements

For every measurement: the prediction (written down first), the result, and what was surprising.

Results come from commands in this repo and are saved as JSON under `results/`, together with the
command, machine, JDK, power source, date and commit. A figure followed by a `claim:` comment (hidden
when rendered) is checked against that JSON by `ClaimsTest` at the precision shown.

## Step 1: graph size and load

### Prediction

Agrim, 2026-12-17, blind: written and committed before any road data was requested.

| Measure | Chains merged | Every shape point kept |
|---|---|---|
| Nodes after cleanup | ~90,000 | ~400,000 |
| Directed edges | ~250,000 | ~900,000 |
| Graph file size | ~8 MB | ~12 MB |
| Load time, excluding JVM start-up | ~0.3 s (one figure given) | |
| Heap used | ~60 MB (one figure given) | |

### Result

Not measured yet.
