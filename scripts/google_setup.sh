#!/usr/bin/env bash
# Sets up Google for the route service: docs/GO-LIVE.md says when, and what you should see.
#   scripts/google_setup.sh PROJECT_ID
# Run it as the project's owner, best in Google's Cloud Shell, which has gcloud and Node. It is safe to run again: it
# keeps what is already there. Nothing is public until the spend cap reads back as "Configured".
# Tested only with a stand-in for Google (src/test/go-live), never yet with a real account.
set -euo pipefail
cd "$(dirname "$0")/.."
project=${1:?which project? Usage: scripts/google_setup.sh PROJECT_ID}
region=australia-southeast2
service=route-engine
repository=1500487947 # Agrim1305/route-engine and its owner, by the numbers GitHub never gives to anyone else
owner=176279846
run=152E-C115-5142 # Google's number for Cloud Run on a bill
budgets=https://billingbudgets.googleapis.com/v1
runner=route-engine-run@$project.iam.gserviceaccount.com
deployer=route-engine-deploy@$project.iam.gserviceaccount.com
export CLOUDSDK_CORE_PROJECT=$project CLOUDSDK_CORE_DISABLE_PROMPTS=1

step() { printf '\n== %s\n' "$1"; }
stop() { printf '\nSTOPPED: %s\n' "$1" >&2; exit 1; }
there() { "$@" > /dev/null 2>&1; } # if this is wrong because of some other fault, making the thing fails and says so
again() { # a new account can take a while to be known everywhere
  local try
  for try in 1 2 3 4 5 6; do
    if "$@" > /dev/null; then return; fi
    sleep "${PAUSE:-10}"
  done
  stop "this kept failing: $*"
}
json() { node -e "const it = JSON.parse(require('fs').readFileSync(0)), more = process.argv.slice(1); console.log($1)" "${@:2}"; }
ask_budgets() { # METHOD PATH [BODY]; the sign-in goes by a file handle, so that it is not in the list of running programs
  curl --silent --show-error --fail-with-body --request "$1" "$budgets/$2" --config <(printf 'header = "Authorization: Bearer %s"\n' "$(gcloud auth print-access-token)") \
    --header "x-goog-user-project: $project" --header 'Content-Type: application/json' ${3:+--data "$3"}
}

# ---- Only looking
number=$(gcloud projects describe "$project" --format='value(projectNumber)') || stop "cannot see the project $project. Is the ID right, and are you signed in?"
bill=$(gcloud billing projects describe "$project" --format=json | json 'it.billingEnabled ? it.billingAccountName : ""') || stop "cannot see the project's billing"
[ -n "$bill" ] || stop "the project has no billing account. Link one first: docs/GO-LIVE.md."
currency=$(gcloud billing accounts describe "${bill#billingAccounts/}" --format='value(currencyCode)')
[ "$currency" = AUD ] || stop "the billing account is in '$currency', not AUD, so A\$5 and A\$10 would be other amounts. Nothing was made."

cat <<TEXT
Project:  $project
Region:   $region (Melbourne)

This will make, or keep if they are there already:
  1. the Google services it needs, switched on
  2. a rule that keeps the request log, with visitors' addresses, from being stored
  3. a budget of A\$5 a month that sends email, and a spend cap of A\$10 a month on Cloud Run
  4. a private store for the program's images, keeping the newest five
  5. two accounts for programs: one that runs the service and may do nothing else, and one that GitHub deploys with
  6. a sign-in for GitHub: only for the deploy job, on the main branch, of repository number $repository
  7. the service, showing Google's sample page, private, and at most one copy
  8. an email alert and a dashboard
  9. last, and only if the spend cap reads "Configured": the service made public
TEXT
read -r -p "To go on, type the project's ID: " typed
[ "$typed" = "$project" ] || stop "that was not $project. Nothing was made."
me=$(gcloud config get-value account 2> /dev/null)
read -r -p "Email for alerts [$me]: " email
email=${email:-$me}
[[ "$email" =~ ^[^[:space:],=]+@[^[:space:],=]+$ ]] || stop "'$email' is not an email address. Nothing was made."

step "1. Google's services"
gcloud services enable run.googleapis.com artifactregistry.googleapis.com iam.googleapis.com iamcredentials.googleapis.com \
  sts.googleapis.com cloudresourcemanager.googleapis.com logging.googleapis.com monitoring.googleapis.com \
  cloudbilling.googleapis.com billingbudgets.googleapis.com

step "2. Keep the request log from being stored"
rule="name=no-request-log,filter=log_id(\"run.googleapis.com/requests\")"
if [ "$(gcloud logging sinks describe _Default --format=json | json '(it.exclusions ?? []).some(each => each.name === "no-request-log")')" = true ]; then
  gcloud logging sinks update _Default --update-exclusion="$rule"
else
  gcloud logging sinks update _Default --add-exclusion="$rule"
fi

step "3. Budget email at A\$5, spend cap at A\$10"
scope="\"projects\": [\"projects/$number\"], \"calendarPeriod\": \"MONTH\", \"creditTypesTreatment\": \"EXCLUDE_ALL_CREDITS\""
email_budget="{\"displayName\": \"route-engine email at A\$5\", \"budgetFilter\": {$scope},
  \"amount\": {\"specifiedAmount\": {\"currencyCode\": \"AUD\", \"units\": \"5\"}},
  \"thresholdRules\": [{\"thresholdPercent\": 0.5}, {\"thresholdPercent\": 0.9}, {\"thresholdPercent\": 1.0}],
  \"notificationsRule\": {\"enableProjectLevelRecipients\": true}}"
cap_budget="{\"displayName\": \"route-engine cap at A\$10\", \"budgetFilter\": {$scope, \"services\": [\"services/$run\"]},
  \"amount\": {\"specifiedAmount\": {\"currencyCode\": \"AUD\", \"units\": \"10\"}},
  \"thresholdRules\": [{\"thresholdPercent\": 0.5}, {\"thresholdPercent\": 0.8}, {\"thresholdPercent\": 1.0}],
  \"notificationsRule\": {\"enableProjectLevelRecipients\": true}, \"spendCap\": {\"inputState\": \"CONFIGURED\"}}"

# This project's budgets, whoever made them: "email", or the cap's state, or "none".
find_budget() {
  ask_budgets GET "$bill/budgets?pageSize=100" | json '(() => {
    const [what, run, ...names] = more;
    const ours = (it.budgets ?? []).filter(({budgetFilter: {projects} = {}}) => projects?.length === 1 && names.includes(projects[0]));
    const units = ({amount}) => Number(amount?.specifiedAmount?.units);
    if (what === "email") return ours.some(each => !each.spendCap && !each.budgetFilter.services?.length && units(each) <= 5
      && each.budgetFilter.creditTypesTreatment === "EXCLUDE_ALL_CREDITS") ? "email" : "none";
    const cap = ours.find(each => each.spendCap && each.budgetFilter.services?.join() === `services/${run}`);
    if (!cap) return "none";
    if (!(units(cap) <= 10)) return `over A$10: it is A$${units(cap)}`;
    return cap.spendCap.reconciling ? "changing" : cap.spendCap.outputState ?? "unknown";
  })()' "$1" "$run" "projects/$number" "projects/$project"
}
make_budget() {
  local reply
  reply=$(ask_budgets POST "$bill/budgets" "$1") || { echo "Google's answer: $reply" >&2; return 1; }
}
cap_state() {
  local state
  if state=$(find_budget cap); then echo "$state"; else echo "its status could not be read"; fi
}
cap_by_hand() {
  cat >&2 <<TEXT

The spend cap could not be confirmed (it says: $1). This run has made nothing public.
If the service was public already, it still is. To switch it off: gcloud run services update $service --region $region --scaling=0
To set it by hand:
  1. Open https://console.cloud.google.com/billing and choose your billing account, then "Budgets & alerts".
  2. If the list has "route-engine cap at A\$10", look at its spend cap status. If it says "Configured", go to step 7.
  3. Otherwise choose "Create new budget", then "Spend cap enforcement", and not "Alerts only".
  4. Name it "route-engine cap at A\$10". Choose only the project $project and only the service "Cloud Run".
  5. Set the amount to 10 and finish.
  6. Look at the new budget in the list. Its spend cap status must say "Configured".
  7. Run this script again. It looks for the cap itself, and goes on only if it finds it.
If Google will not let this account have a cap, stop here and do not share the page: docs/GO-LIVE.md says what to do.
TEXT
  exit 1
}
found=$(find_budget email) || stop "cannot read the budgets. If the services were only just switched on, wait five minutes and run this again."
[ "$found" = email ] || make_budget "$email_budget" || stop "the budget email was not made"
[ "$(find_budget email)" = email ] || stop "the budget email was made but cannot be found again"
echo "Budget email: there. Google sends it to you as the owner, at A\$2.50, A\$4.50 and A\$5."
state=$(cap_state)
if [ "$state" = none ]; then
  make_budget "$cap_budget" || cap_by_hand "Google refused it, above"
fi
for try in 1 2 3 4 5 6 7 8 9 10 11 12; do
  state=$(cap_state)
  [ "$state" != CONFIGURED ] || break
  sleep "${PAUSE:-10}"
done
[ "$state" = CONFIGURED ] || cap_by_hand "$state"
echo "Spend cap: Configured"

step "4. A store for the images"
there gcloud artifacts repositories describe $service --location $region ||
  gcloud artifacts repositories create $service --location $region --repository-format docker --description "The route service's images"
gcloud artifacts repositories set-cleanup-policies $service --location $region --policy scripts/google/keep-five.json --no-dry-run

step "5. Accounts for programs"
there gcloud iam service-accounts describe "$runner" ||
  gcloud iam service-accounts create route-engine-run --display-name "Runs the route service, with no permissions"
there gcloud iam service-accounts describe "$deployer" ||
  gcloud iam service-accounts create route-engine-deploy --display-name "GitHub deploys the route service with this"
again gcloud projects add-iam-policy-binding "$project" --member "serviceAccount:$deployer" --role roles/run.developer --condition None
again gcloud artifacts repositories add-iam-policy-binding $service --location $region --member "serviceAccount:$deployer" --role roles/artifactregistry.writer
again gcloud iam service-accounts add-iam-policy-binding "$runner" --member "serviceAccount:$deployer" --role roles/iam.serviceAccountUser

step "6. GitHub's sign-in, with no stored key"
there gcloud iam workload-identity-pools describe github --location global ||
  gcloud iam workload-identity-pools create github --location global --display-name GitHub
# The environment keeps out every other job on main, such as the one that publishes the page: GitHub makes that one hold
# the same permission. Only a push counts, since some other events also run with main's name.
rules=(--location global --workload-identity-pool github --issuer-uri https://token.actions.githubusercontent.com
  --attribute-mapping "google.subject=assertion.sub,attribute.repository_id=assertion.repository_id"
  --attribute-condition "assertion.repository_id == '$repository' && assertion.repository_owner_id == '$owner' && assertion.ref == 'refs/heads/main' && assertion.event_name == 'push' && assertion.environment == 'cloud-run'")
if there gcloud iam workload-identity-pools providers describe route-engine --location global --workload-identity-pool github; then
  gcloud iam workload-identity-pools providers update-oidc route-engine "${rules[@]}"
else
  gcloud iam workload-identity-pools providers create-oidc route-engine "${rules[@]}"
fi
again gcloud iam service-accounts add-iam-policy-binding "$deployer" --role roles/iam.workloadIdentityUser \
  --member "principalSet://iam.googleapis.com/projects/$number/locations/global/workloadIdentityPools/github/attribute.repository_id/$repository"

step "7. The service"
if there gcloud run services describe $service --region $region; then
  echo "It is there already, so what it runs is left alone."
else
  gcloud run deploy $service --region $region --image us-docker.pkg.dev/cloudrun/container/hello --service-account "$runner" \
    --cpu 1 --memory 512Mi --max 1 --max-instances 1 --no-allow-unauthenticated
fi

step "8. The alert and the dashboard"
named() { json 'it.find(each => each.displayName === more[0])?.name ?? ""' "$1"; }
channel=$(gcloud beta monitoring channels list --format=json | json 'it.find(each => each.type === "email" && each.labels?.email_address === more[0])?.name ?? ""' "$email")
[ -n "$channel" ] || channel=$(gcloud beta monitoring channels create --type email --display-name "Route service alerts" --channel-labels "email_address=$email" --format 'value(name)')
alert=$(json it.displayName < scripts/google/alert.json)
[ -n "$(gcloud monitoring policies list --format=json | named "$alert")" ] ||
  gcloud monitoring policies create --policy-from-file scripts/google/alert.json --notification-channels "$channel"
[ -n "$(gcloud monitoring dashboards list --format=json | named "Route service")" ] ||
  gcloud monitoring dashboards create --config-from-file scripts/google/dashboard.json

step "9. Make the service public"
state=$(cap_state)
[ "$state" = CONFIGURED ] || cap_by_hand "$state"
gcloud run services update $service --region $region --max 1 --no-invoker-iam-check

cat <<TEXT

Done. The sample page is at: $(gcloud run services describe $service --region $region --format 'value(status.url)')
In GitHub (Settings, Secrets and variables, Actions, Variables) add these two. They are names, not secrets:
  GCP_PROJECT   $project
  GCP_PROVIDER  projects/$number/locations/global/workloadIdentityPools/github/providers/route-engine
TEXT
