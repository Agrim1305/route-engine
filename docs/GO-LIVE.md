# Going live

The map is not online yet. The map data Release was published on 30 December 2026 ([step 5](#5-publish-the-map-data)). These are the steps to put it there, watch what it costs and switch it off.

**[Not tested]** marks a step that has never been tried on the real Google or GitHub. The scripts were tried with a stand-in, and their options
were checked against Google's own `gcloud` program, version 596.0.2, without signing in. So expect a surprise or two, and stop if you see something
this page does not describe.

**The order:** Google setup, map data Release, first deploy, Pages, then the checks. Each needs the one before it:
the first deploy downloads the map data from the Release, and the page has to know the address of a service that works.

**Never put a password, card number or key in this repository or in a chat.** No step here needs one.

## What it could cost, first

- **Normal use: about A$0.01 a month** for 1,000 visits, worked out from Google's prices and not yet seen on a bill ([DECISIONS.md](../DECISIONS.md), entry 46).
- **During the 90-day trial,** use comes out of Google's US$300 credit, and Google does not bill you unless you upgrade.
- **Google may ask for a one-time prepayment** before the billing account becomes active. It asked for A$50 on 31 December 2026. Its message says the money is refundable if the account is closed.
- **The spend cap is not instant.** Google says so, and says that anything over it is billed as normal.
- **About A$100 is the planned worst case. It is not guaranteed.** A faster attack or a slower cap would cost more.
- **Nobody knows yet if a trial account can have a spend cap.** Google's pages do not say. You find out in step 4, before anything is public.

## 1. Before you open a Google account

The 90 days begin when you sign up, so do all of this first.

1. Read and merge the pull request that added this page. The `deploy` and `pages` jobs show as "Skipped" on `main`. That is right: they have no settings yet.
2. Check that the `test` job is green on `main`.
3. In GitHub, open **Settings, Environments, New environment** and name it `cloud-run`. Under **Deployment branches and tags** choose **Selected branches and tags** and add
   `main`. This is a second lock: Google also checks the branch itself. **[Not tested]**
4. Choose a week when you have a few free evenings and your phone with you.
5. Have a bank card ready for Google's own sign-up page. Google may show a small temporary hold on it.

**Cost so far:** nothing.

## 2. The account and the project

**[Not tested]** All of this section is in the browser, on Google's own pages.

1. Go to <https://cloud.google.com/free> and start the free trial. Choose **Australia** and **Australian dollars**. The currency cannot be changed later, and the setup
   script stops if it is not AUD.
   - **You should see:** a banner with the credit and the days left.
   - **Write down the date 85 days from now,** and put it in your calendar. [The last day](#9-the-last-day-of-the-trial) says what to do then.
2. Turn on 2-step verification for the account. Whoever gets into it can spend your money.
3. At the top of the console, open the project list and choose **New project**. Name it `route-engine`. Google may add numbers to make the **project ID**. You need the ID, not the name.
   - **You should see:** the project's page, with its ID.
4. Open **Billing** in the menu and check that the project is linked to your billing account.
   - **If Google asks for a prepayment,** the billing account is not active until you pay it: see [the costs](#what-it-could-cost-first).

**Cost:** the prepayment, if Google asks for one. An empty project is free.

## 3. Run the setup script

**[Not tested]** on a real account. It was tested with a stand-in, including running it twice.

1. In the console, press the **Activate Cloud Shell** button at the top right. It is a small Linux computer in the browser with Google's tools on it, so you install nothing.
2. Get the code:

   ```bash
   git clone https://github.com/Agrim1305/route-engine.git
   ```

   ```bash
   cd route-engine
   ```

3. Run the script with your own project ID in place of `YOUR-PROJECT-ID`:

   ```text
   scripts/google_setup.sh YOUR-PROJECT-ID
   ```

4. It shows the project, the region and everything it will make, **and makes nothing until you type the project ID back.** Then it asks where alerts should go.

| Step | What it does | What you should see | Cost |
|---|---|---|---|
| 1 | Switches on the Google services it needs | A minute's wait | None |
| 2 | Stops Google storing the request log, which has visitors' addresses | `Updated` | None |
| 3 | A budget email at A$5, and a spend cap at A$10 | `Spend cap: Configured` | None |
| 4 | A private store for the program's images, keeping five | `Created repository` | Inside the free 0.5 GB |
| 5 | Two accounts for programs. One runs the service and may do nothing else; GitHub deploys with the other | `Created service account`, twice | None |
| 6 | Lets GitHub sign in without a stored key: only the deploy job, only on `main`, only this repository's permanent number | `Created workload identity pool` and `provider` | None |
| 7 | The service, showing Google's sample page, private, at most one copy | A new revision | None while nobody visits |
| 8 | An alert email for more than 10 server errors in 5 minutes, and a dashboard | `Created alert policy` | Free until at least 1 September 2027 |
| 9 | Makes the service public, only if the cap still says "Configured" | `Done`, an address and two settings | See above |

**It is safe to run again.** It keeps what is there and never replaces the program the service is running. If it stops early because something new "does not exist" yet, wait five minutes and
run it again.

**The A$5 email may come before you owe anything.** The budget counts what your use would cost *before* the trial credit and the free tier are taken off. Otherwise the credit would
hide the spending, and the email would probably stay silent for the whole trial. So an email means "something is being used", not "you owe A$5". To see what you owe, open **Billing, Reports**.
Google also sends emails at 50% and 90% of it, and when the cap reaches 50%, 80% and 100%.

## 4. The spend cap

The script asks for the cap, then reads its status back. **If it does not say "Configured", the script stops before anything is public** and prints these steps:

1. Open <https://console.cloud.google.com/billing>, choose your billing account, then **Budgets & alerts**.
2. If the list has "route-engine cap at A$10" and its spend cap status says **Configured**, go to 6.
3. Otherwise choose **Create new budget**, then **Spend cap enforcement**. Not "Alerts only": that kind cannot be turned into a cap later.
4. Choose only your project and only the service **Cloud Run**. Set the amount to 10.
5. **You should see** the budget in the list with the status **Configured**.
6. Run the script again. It finds the cap by itself.

**If Google will not let a trial account have a cap,** stop here. Nothing is public, so nobody can run up a cost. You can leave it, or upgrade to a paid account, which keeps the unused
credit until day 90. After an upgrade Google can bill your card, so get the cap to "Configured" before you go on.

**What the cap does:** when Cloud Run's use reaches about A$10 in a month, at list prices, Google blocks the service until the next month. The map stays up and says the server is not
answering. If you lift the cap yourself, it does not act again that month.

## 5. Publish the map data

**Done:** the [Release](https://github.com/Agrim1305/route-engine/releases/tag/map-data-2026-12-17) was published on 30 December 2026, so go on to step 6. The first deploy downloads the graph from it.

This is how it was made. On a Mac, in the project's folder:

```bash
scripts/prepare_release.sh
```

It checks both files, rebuilds the graph from the road list to show that they match, and prints one `gh release create` command, which makes the files public.

- **What is there:** a Release called "Map data, 17 December 2026" with four files.
- **Cost:** nothing.

## 6. The first deploy

**[Not tested]**

1. In GitHub, open **Settings, Secrets and variables, Actions, Variables** and add the two variables that the setup script printed at its end: `GCP_PROJECT` and `GCP_PROVIDER`. They are names, not
   secrets. The project's ID and number will be visible in this public repository's build logs.
2. Open **Actions**, the newest `ci` run on `main`, then **Re-run all jobs**.
3. `deploy` now runs after `test`. It builds the image, puts it up as a new version with no visitors, checks the 20 golden routes and that a page on another site is refused, and only then moves
   visitors to it.
   - **You should see:** 21 lines beginning `ok`, then `Visitors are now on route-engine-…` and `The test address is gone.`
   - **If a check fails:** the job is red and the old version stays.
   - **If it ends by saying the test address may still be there,** run the command it prints. A version with a test address keeps running even when the service is switched off.

**Only one deploy runs at a time,** and a later one waits for it. If you merge several changes quickly, only the newest waiting one runs. **If the service is switched off,** a deploy stops and leaves it off.

**Cost:** not measured. The trial credit covers it.

## 7. The page

**[Not tested]**

1. Get the service's address, in Cloud Shell:

   ```bash
   gcloud run services describe route-engine --region australia-southeast2 --format 'value(status.url)'
   ```

2. In GitHub, open **Settings, Pages** and set **Source** to **GitHub Actions**.
3. Add a third variable, `ROUTE_SERVICE_URL`: the address from 1, starting with `https://` and with no `/` at the end.
4. Re-run all jobs again, as in the last section.
   - **You should see:** a green `pages` job, and the map at <https://agrim1305.github.io/route-engine/>. It opens on a saved example. Pick two places: a route appears.

**Do not share the link yet.**

**Cost:** GitHub Pages is free for a public repository.

## 8. Checks before you share the link

**[Not tested]** any of them on the real thing. Do them all. If one fails, [switch it off](#switch-it-off) and find out why.

Put your own address in place of `ADDRESS`, such as `https://route-engine-….run.app`.

1. **The spend cap says "Configured".** Open **Billing, Budgets & alerts** and read it yourself.
2. **A forged `X-Forwarded-For` does not dodge the limit.** This sends 15 requests at once, each claiming to come from somewhere else:

   ```text
   for i in $(seq 15); do curl -s -o /dev/null -w '%{http_code}\n' -H 'Origin: https://agrim1305.github.io' -H "X-Forwarded-For: 203.0.113.$i" --data 'from=-34.9285,138.6007&to=-34.9409,138.5364' ADDRESS/route & done; wait
   ```

   **You should see** 10 or 11 lines of `200` and the rest `429`. Wait ten seconds before you try anything else: the whole service has a limit too. **If all 15 are `200`, do not share the link:** visitors can dodge their limit.
3. **No coordinates or addresses in Google's logs.** Send a place you would recognise:

   ```text
   curl -s -H 'Origin: https://agrim1305.github.io' --data 'from=-34.9123456,138.6123456&to=-34.9409,138.5364' ADDRESS/route
   ```

   Use the page for a minute as well. Wait ten minutes, then look in two places:
   - **Logging, Logs Explorer:** set the time to the last hour, clear the query and search for `34.9123456`, then for `138.6123456`, then for your own network address (search the web for "what is my IP"). **You should
     see** nothing for any of them. Then search for `"event":"start"`, which should be there: it shows that the search works.
   - **Trace, Trace Explorer:** Google also samples some requests here, and that cannot be turned off. Open a few and look at every label for the same three things. The page never puts coordinates in an
     address, so they should not be here. **Whether a trace holds the visitor's network address is not known:** the page I read does not say. If it does, decide before sharing.
4. **The off switch works.** [Switch it off](#switch-it-off), then ask the page for a route. **You should see** the map, with a message that the server is not answering. Then switch it on again.
5. **The page works on your phone,** on mobile data and not your Wi-Fi: search for a place, tap the map, drag an end and follow the drive.
6. **Plain HTTP moves to HTTPS.** Open your address with `http://` and look at the address bar.
7. **The dashboard shows your visits.** Open **Monitoring, Dashboards, Route service**.

Still open after these: how late the cap acts, and whether the alert email arrives. Entry 46 in [DECISIONS.md](../DECISIONS.md) has a way to test the cap on a separate project.

## Switch it off

**[Not tested]** on the real service. In Cloud Shell:

```bash
gcloud run services update route-engine --region australia-southeast2 --scaling=0
```

The map stays up and says the server is not answering. Requests already being answered finish. No deploy turns it back on. If a deploy was running, check that its job
says `The test address is gone.`

**While it is off, later changes to `main` show a red `deploy` job.** That is the deploy stopping, as it should. To make the job skip instead, remove the `GCP_PROJECT` variable
in GitHub, under **Settings, Secrets and variables, Actions, Variables**. Add it back when you switch the service on again. The `pages` job waits for `deploy`, so the page is not updated either way.

To switch it on again:

```bash
gcloud run services update route-engine --region australia-southeast2 --scaling=auto
```

To take the page down too: **Settings, Pages, Unpublish site** in GitHub.

## Go back to an earlier version

**[Not tested]** Every deploy prints the exact command at its end. To choose a version yourself, list them:

```bash
gcloud run revisions list --service route-engine --region australia-southeast2
```

Then send everyone to one of them:

```text
gcloud run services update-traffic route-engine --region australia-southeast2 --to-revisions=THE-VERSION=100
```

- **Undo the change on `main` as well.** The next merge deploys whatever `main` has.
- **Only the newest five images are kept,** so go back no further than that.
- **Do not go back to the first version:** it is Google's sample page.

## 9. The last day of the trial

The trial ends 90 days after you signed up, or when the credit runs out. Decide by day 85.

- **To stop:** [switch it off](#switch-it-off) and unpublish the page. When the trial ends Google stops everything and closes the billing account. There is then a 30-day grace period, in which upgrading *might* bring
  things back, and after it everything is deleted for good. Your code, the Release and the graph are in GitHub and on your Mac, so nothing is lost.
- **To keep it running:** upgrade to a paid account before the last day. **From then on Google can bill your card.** On the same day, check that the spend cap still says "Configured" and that the
  A$5 budget is still there. If either is not, switch the service off until it is.
- **If you do nothing,** the service stops by itself and the page says the server is not answering.

## Google's and GitHub's pages behind this

All read on 30 December 2026. They change, so look again if something does not match.

| What | Page |
|---|---|
| A script can set a spend cap, and read its status | [Budget API](https://docs.cloud.google.com/billing/docs/reference/budget/rest/v1/billingAccounts.budgets), [spend caps](https://docs.cloud.google.com/billing/docs/how-to/budgets-spend-caps) |
| Cloud Run samples requests into Cloud Trace, and that cannot be configured | [Tracing in Cloud Run](https://docs.cloud.google.com/run/docs/trace) |
| A version with only a test address does not count towards the service's limit of copies | [Maximum instances](https://docs.cloud.google.com/run/docs/configuring/max-instances) |
| Switching off with `--scaling=0`, and what it does not cover | [Manual scaling](https://docs.cloud.google.com/run/docs/configuring/services/manual-scaling) |
| How the trial ends | [Free trial](https://docs.cloud.google.com/free/docs/free-cloud-features) |
| What GitHub proves to Google about a job | [OpenID Connect reference](https://docs.github.com/en/actions/reference/security/oidc) |
| What happens to a cancelled job | [Workflow cancellation](https://docs.github.com/en/actions/reference/workflows-and-actions/workflow-cancellation) |
