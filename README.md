# route-engine

A routing service for Greater Adelaide's driving roads, with a CLI (`pfx`) for checking a change
before release. In progress: step 1 (map data and graph) of 7. See
[DECISIONS.md](DECISIONS.md), [MEASUREMENTS.md](MEASUREMENTS.md) and [FAILURES.md](FAILURES.md).

## Build the graph

```bash
python3 -I scripts/prepare_data.py
```

```bash
./pfx build-graph
```

Needs Java 21 or newer, Maven and Python 3.

## Map data

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under
the [Open Database Licence (ODbL) 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Graphs built
from it, including the test extract in `src/test/resources/fixture/`, are derived databases under the
same licence.
