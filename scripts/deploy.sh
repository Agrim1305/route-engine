#!/usr/bin/env bash
# Puts a new version of the route service live, but only if it passes its checks: DECISIONS.md, entry 47.
#   scripts/deploy.sh IMAGE        an image that is already in Artifact Registry
#   scripts/deploy.sh --clean-up   only takes this run's test address away
# Needs Node, and gcloud signed in with its project set. It never sets the service's scaling, so it cannot switch it on.
set -euo pipefail
cd "$(dirname "$0")/.."
service=route-engine
region=australia-southeast2
page=https://agrim1305.github.io
tag=check-${GITHUB_RUN_ID:-by-hand} # the new version's test address starts with this
project=${CLOUDSDK_CORE_PROJECT:-$(gcloud config get-value project)}
where=(--region "$region" --project "$project" --quiet)

stop() { echo "ERROR: $1" >&2; exit 1; }

# look off | tags | serving | address | version: one fact about the service as it is now
look() {
  gcloud run services describe "$service" "${where[@]}" --format=json | node -e '
    const service = JSON.parse(require("fs").readFileSync(0)), [what, tag] = process.argv.slice(1);
    const notes = service.metadata.annotations ?? {}, now = service.status?.traffic ?? [], asked = service.spec.traffic ?? [];
    const mine = now.find(each => each.tag === tag);
    console.log({
      off: () => notes["run.googleapis.com/scalingMode"] === "manual" && !Number(notes["run.googleapis.com/manualInstanceCount"]),
      tags: () => [...asked, ...now].map(each => each.tag).filter(Boolean).join(" "),
      serving: () => now.filter(each => each.percent).map(each => `${each.revisionName}=${each.percent}`).join(" "),
      address: () => mine?.url ?? "",
      version: () => mine?.revisionName ?? "",
    }[what]());' "$1" "$tag"
}

# A version with a test address keeps running when the service is switched off, so the address must always go.
clean_up() {
  trap '' INT TERM HUP
  local remove=(gcloud run services update-traffic "$service" "--remove-tags=$tag" --region "$region" --project "$project") tags try
  for try in 1 2 3 4; do
    if tags=$(look tags); then
      if [[ " $tags " != *" $tag "* ]]; then
        echo "The test address is gone."
        return 0
      fi
      [ "$try" = 4 ] || "${remove[@]}" --quiet || true # look again: what matters is whether it is gone
    fi
    sleep "$try"
  done
  echo "ERROR: the test address $tag may still be there, and switching the service off would not stop it. Run this:" >&2
  echo "${remove[*]}" >&2
  return 1
}

if [ "${1:-}" = --clean-up ]; then
  clean_up
  exit
fi
image=${1:?which image? Usage: scripts/deploy.sh IMAGE}

off=$(look off)
[ "$off" = false ] || stop "the service is switched off, so nothing was deployed. To switch it on first, see docs/GO-LIVE.md."
# ponytail: a look, not a lock: two started by hand in the same few seconds would both pass. GitHub's own runs queue.
tags=$(look tags)
[[ " $tags" != *" check-"* ]] || stop "another deploy is running, or one was cut off ($tags). If none is running: gcloud run services update-traffic $service --clear-tags --region $region --project $project"
before=$(look serving)
echo "Serving visitors now: $before"

finish() {
  local status=$?
  clean_up || status=1
  exit "$status"
}
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

gcloud run deploy "$service" "${where[@]}" --image "$image" --no-traffic --tag "$tag" \
  --service-account "route-engine-run@$project.iam.gserviceaccount.com" \
  --cpu 1 --memory 512Mi --concurrency 80 --timeout 30 --max 1 --max-instances 1 # --max leaves out versions with only a tag
address=$(look address)
version=$(look version)
[ -n "$address" ] && [ -n "$version" ] || stop "the new version has no test address. Visitors stay on $before."

echo "Checking $version, which has no visitors yet"
node scripts/check_service.mjs "$address" "$page" || stop "$version failed its checks. Visitors stay on $before."

off=$(look off)
[ "$off" = false ] || stop "the service was switched off during the checks. It stays off, with $before."
gcloud run services update-traffic "$service" "${where[@]}" "--to-revisions=$version=100"
serving=$(look serving)
[ "$serving" = "$version=100" ] || stop "visitors should all be on $version but are on: $serving"
echo "Visitors are now on $version. To go back: gcloud run services update-traffic $service --region $region --project $project --to-revisions=${before%% *}"
