# route-engine

A routing service for Greater Adelaide's driving roads, with a CLI (`pfx`) for checking a change
before release. In progress: step 2 (routing) of 7. See
[DECISIONS.md](DECISIONS.md), [MEASUREMENTS.md](MEASUREMENTS.md) and [FAILURES.md](FAILURES.md).

## Build the graph

```bash
python3 -I scripts/prepare_data.py
```

```bash
./pfx build-graph
```

Needs Java 21 or newer, Maven and Python 3.

## Route

```bash
./pfx route --file golden/spot-check.json
```

The file lists `{name, from: [lat, lng], to: [lat, lng]}` pairs.

## Known limits

- About half the road segments have no usable speed limit in the map and use a default speed for
  their road class: 361,576 <!-- claim: results/graph-build-v2.json /dataPrep/directedSegmentsDefaultSpeed --> of 723,772 <!-- claim: results/graph-build-v2.json /dataPrep/directedSegments --> directed segments.
- No turn restrictions, traffic lights, turn delays or traffic.
- Roads are cut off at the edge of the covered box.
- A coordinate snaps to the nearest mapped point on a road, not the nearest position along it. On a
  long straight stretch the route can start some way off, and a coordinate on the road itself is
  refused if no mapped point is within 1 km.
- Single machine. Local measurements are on JDK 25; CI builds and tests on Java 21.

## Map data

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), available under
the [Open Database Licence (ODbL) 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Graphs built
from it, including the test extract in `src/test/resources/fixture/`, are derived databases under the
same licence.
