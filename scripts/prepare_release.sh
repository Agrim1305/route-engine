#!/usr/bin/env bash
# Checks the map data and puts it in target/release, ready for a GitHub Release. It publishes nothing: it prints the
# command that does. The same tag is in .github/workflows/ci.yml and web/index.html.
set -euo pipefail
cd "$(dirname "$0")/.."
tag=map-data-2026-12-17
(cd data && shasum -a 256 -c ../release/SHA256SUMS)
./pfx build-graph --edges data/adelaide.edges.tsv --out target/rebuilt.graph > /dev/null
cmp target/rebuilt.graph data/adelaide.graph # the road list really does give this graph
rm -rf target/release # only now: pfx may have rebuilt itself, which empties target
mkdir -p target/release
cp data/adelaide.graph data/adelaide.edges.tsv release/SHA256SUMS release/MAP-DATA-LICENCE.txt target/release/
ls -l target/release
echo "Ready. To publish it for everyone to see:"
echo "gh release create $tag target/release/* --repo Agrim1305/route-engine --target main --title 'Map data, 17 December 2026' --notes-file release/MAP-DATA-LICENCE.txt"
