#!/usr/bin/env node
// Stands in for the gcloud and curl commands, so that the scripts can be tried with no Google account. It is no proof
// that the real Google behaves like this. It keeps its state in $FAKE/state.json and what it was told in $FAKE/log.
import {appendFileSync, readFileSync, writeFileSync} from 'node:fs';
import {basename} from 'node:path';

const file = `${process.env.FAKE}/state.json`;
const before = readFileSync(file, 'utf8');
const state = JSON.parse(before);
const args = process.argv.slice(2);
const line = args.join(' ');
const value = flag => args.find(each => each.startsWith(`${flag}=`))?.slice(flag.length + 1) ?? (args.includes(flag) ? args[args.indexOf(flag) + 1] : undefined);
const has = (...words) => words.every((word, i) => args[i] === word);
const done = (text = '', status = 0) => {
  const now = JSON.stringify(state);
  if (now !== before) writeFileSync(file, now); // two may run at once, but only one of them changes anything
  if (text) console.log(text);
  process.exit(status);
};
appendFileSync(`${process.env.FAKE}/log`, `${JSON.stringify([basename(process.argv[1]), ...args])}\n`);

if (basename(process.argv[1]) === 'curl') {
  const body = value('--data');
  if (!body) {
    if (state.unreadable && state.budgets.some(each => each.spendCap)) done('{"error": {"message": "try later"}}', 22);
    done(JSON.stringify({budgets: state.budgets}));
  }
  const budget = JSON.parse(body);
  if (budget.spendCap && state.refuseCap) done('{"error": {"message": "not for this account"}}', 22);
  if (budget.spendCap) budget.spendCap.outputState = state.capState ?? 'CONFIGURED';
  state.budgets.push(budget);
  done('{}');
}

if (has('config', 'get-value')) done(args[2] === 'account' ? 'owner@example.com' : 'test-project');
if (has('auth', 'print-access-token')) done('not-a-real-token');
if (has('projects', 'describe')) done('123456789');
if (has('billing', 'projects')) done(JSON.stringify({billingEnabled: true, billingAccountName: 'billingAccounts/FAKE'}));
if (has('billing', 'accounts')) done(state.currency ?? 'AUD');
if (has('logging', 'sinks', 'describe')) done(JSON.stringify({exclusions: state.excluded ? [{name: 'no-request-log'}] : undefined}));
if (has('logging', 'sinks', 'update')) {
  if (line.includes('--add-exclusion') === !!state.excluded) done('ERROR: wrong way to change an exclusion', 1);
  state.excluded = true;
  done();
}

if (has('run')) {
  const service = state.service;
  if (args.includes('describe')) {
    if (!service) done('', 1);
    done(value('--format') === 'json' ? JSON.stringify(service) : 'https://route-engine.example');
  }
  if (has('run', 'deploy')) {
    if (!service) {
      if (args.includes('--no-traffic')) done('ERROR: --no-traffic not supported when creating a new service.', 1);
      state.service = {metadata: {annotations: {}}, spec: {traffic: []}, status: {traffic: [{revisionName: 'v1', percent: 100}]}};
      done();
    }
    const target = {revisionName: 'v2', tag: value('--tag'), url: process.env.FAKE_ADDRESS};
    service.spec.traffic.push(target);
    if (state.fail === 'deploy') done('ERROR: the new version did not start', 1);
    service.status.traffic.push(target);
    if (state.fail === 'switchedOffDuring') Object.assign(service.metadata.annotations, {'run.googleapis.com/scalingMode': 'manual', 'run.googleapis.com/manualInstanceCount': '0'});
    done();
  }
  if (args.includes('update-traffic')) {
    const gone = value('--remove-tags');
    const to = value('--to-revisions');
    if (gone && state.fail === 'remove' || to && state.fail === 'switch') done('ERROR: Google says no', 1);
    for (const half of [service.spec, service.status]) {
      if (gone) half.traffic = half.traffic.filter(each => each.tag !== gone || each.percent).map(each => (each.tag === gone ? {...each, tag: undefined} : each));
      if (to) half.traffic = [...half.traffic.map(each => ({...each, percent: undefined})).filter(each => each.tag), {revisionName: to.split('=')[0], percent: 100}];
    }
    done();
  }
  if (has('run', 'services', 'update')) {
    state.public = args.includes('--no-invoker-iam-check');
    done();
  }
}

// Everything else is a thing that is there or not, known by its kind and name.
const verb = args.findIndex(each => ['create', 'create-oidc', 'update-oidc', 'describe', 'list'].includes(each));
if (verb > 0) {
  const kind = args.slice(0, verb).filter(each => each !== 'beta').join(' ');
  const made = state.made[kind] ??= [];
  if (args[verb] === 'list') done(JSON.stringify(made));
  if (kind.startsWith('monitoring')) {
    const from = value('--policy-from-file') ?? value('--config-from-file');
    made.push(from ? {name: `${kind}/1`, ...JSON.parse(readFileSync(from))} : {name: `${kind}/1`, type: value('--type'), labels: {email_address: value('--channel-labels').split('=')[1]}});
    done(`${kind}/1`);
  }
  const name = args[verb + 1].split('@')[0];
  const there = made.includes(name);
  if (args[verb].startsWith('create')) {
    if (there) done(`ERROR: ${name} already exists`, 1);
    made.push(name);
    done();
  }
  done('', there ? 0 : 1);
}
done();
