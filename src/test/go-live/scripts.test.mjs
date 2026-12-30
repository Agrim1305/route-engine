// The scripts that put the map online, tried with a stand-in for Google and one for the route service.
// Needs bash and Docker. Nothing here has been near the real Google.
import assert from 'node:assert/strict';
import {spawn} from 'node:child_process';
import {copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync} from 'node:fs';
import {createServer} from 'node:http';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import {after, describe, test} from 'node:test';
import {fileURLToPath} from 'node:url';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const read = path => readFileSync(join(root, path), 'utf8');
const PAGE = 'https://agrim1305.github.io';
const cleanUp = [];
after(() => cleanUp.reverse().forEach(each => each()));

const folder = () => {
  const path = mkdtempSync(join(tmpdir(), 'go-live-'));
  cleanUp.push(() => rmSync(path, {recursive: true, force: true}));
  return path;
};

/** Runs a program to its end, and gives its status and everything it said. */
function run(command, args, {env = {}, input = '', cwd = root, started} = {}) {
  return new Promise((resolve, reject) => {
    const program = spawn(command, args, {cwd, env: {...process.env, GITHUB_RUN_ID: '', ...env}});
    let said = '';
    for (const stream of [program.stdout, program.stderr]) stream.on('data', part => { said += part; started?.(program, said); });
    program.on('error', reject).on('close', status => resolve({status, said}));
    program.stdin.on('error', () => {}).end(input);
  });
}

/** A stand-in Google that begins with this state. `now()` gives the state it has reached. */
function google(state) {
  const fake = folder();
  for (const name of ['gcloud', 'curl']) symlinkSync(join(root, 'src/test/go-live/fake-google.mjs'), join(fake, name));
  writeFileSync(join(fake, 'state.json'), JSON.stringify({made: {}, budgets: [], ...state}));
  return {env: {FAKE: fake, PATH: `${fake}:${process.env.PATH}`, PAUSE: '0', CLOUDSDK_CORE_PROJECT: 'test-project'},
    now: () => ({...JSON.parse(readFileSync(join(fake, 'state.json'))),
      log: readFileSync(join(fake, 'log'), 'utf8').trim().split('\n').map(line => JSON.parse(line))})};
}

describe('deploy.sh', {concurrency: true}, () => {
  const {routes} = JSON.parse(read('golden/adelaide.json'));
  /** A stand-in route service, with one golden route wrong or open to any page. */
  const service = ({wrong = -1, open = false, silent = false} = {}) => new Promise(resolve => {
    const server = createServer(async (request, reply) => {
      let body = '';
      for await (const part of request) body += part;
      if (silent) return void setTimeout(() => reply.destroy(), 2000);
      const {origin} = request.headers;
      const allowed = open || origin === PAGE;
      const index = routes.findIndex(({from, to}) => String(new URLSearchParams({from, to})) === body);
      reply.writeHead(allowed ? 200 : 403, {'Access-Control-Allow-Origin': open ? '*' : PAGE});
      reply.end(JSON.stringify(allowed ? {millis: Math.round(routes[index].expectedSeconds * 1000) + (index === wrong ? 1 : 0)} : {error: {code: 'wrong_origin'}}));
    }).listen(0, '127.0.0.1', () => resolve(`http://127.0.0.1:${server.address().port}`));
    cleanUp.push(() => { server.closeAllConnections(); server.close(); });
  });
  const live = () => ({metadata: {annotations: {}}, spec: {traffic: [{revisionName: 'v1', percent: 100}]}, status: {traffic: [{revisionName: 'v1', percent: 100}]}});
  const deploy = async ({state = {}, answers, ...options} = {}) => {
    const fake = google({service: live(), ...state});
    const result = await run('scripts/deploy.sh', ['example/image@sha256:1'], {...options, env: {...fake.env, FAKE_ADDRESS: await service(answers)}});
    const {service: now, log} = fake.now();
    return {...result, log: log.map(each => each.join(' ')), serving: now.status.traffic.filter(each => each.percent).map(each => each.revisionName),
      tags: [...now.spec.traffic, ...now.status.traffic].map(each => each.tag).filter(Boolean)};
  };
  const stayed = ({status, serving, tags, said}, reason) => {
    assert.notEqual(status, 0, said);
    assert.match(said, reason);
    assert.deepEqual(serving, ['v1'], said);
    assert.deepEqual(tags, [], 'the test address is gone');
  };

  test('a good version gets the visitors and loses its test address', async () => {
    const {status, said, serving, tags, log} = await deploy();
    assert.equal(status, 0, said);
    assert.deepEqual([serving, tags], [['v2'], []]);
    assert.equal(said.match(/^ok /gm).length, 21);
    const [deployed, moved] = [log.findIndex(each => each.startsWith('gcloud run deploy')), log.findIndex(each => each.includes('--to-revisions=v2=100'))];
    assert.ok(deployed >= 0 && deployed < moved);
    assert.match(log[deployed], / --no-traffic --tag check-by-hand /);
    assert.match(log[deployed], / --max 1 --max-instances 1/);
    assert.ok(!log.some(each => each.includes('--scaling')), 'never touches the off switch');
  });
  test('one golden route a millisecond out keeps the old version', async () => stayed(await deploy({answers: {wrong: 19}}), /v2 failed its checks. Visitors stay on v1=100/));
  test('a version that answers any page keeps the old one', async () => stayed(await deploy({answers: {open: true}}), /WRONG a page on another site: status 200/));
  test('a version that does not start keeps the old one', async () => stayed(await deploy({state: {fail: 'deploy'}}), /did not start/));
  test('a switch that Google refuses keeps the old version', async () => stayed(await deploy({state: {fail: 'switch'}}), /Google says no/));
  test('switched off during the checks: it stays off', async () => stayed(await deploy({state: {fail: 'switchedOffDuring'}}), /switched off during the checks/));
  for (const signal of ['SIGINT', 'SIGTERM']) {
    test(`stopped by ${signal} during the checks`, async () => {
      let sent = false;
      stayed(await deploy({started: (program, said) => {
        if (!sent && said.includes('ok ')) sent = program.kill(signal);
      }}), /The test address is gone/);
      assert.ok(sent);
    });
  }
  test('killed outright: the clean-up step GitHub runs next takes the address away', async () => {
    const fake = google({service: live()});
    const env = {...fake.env, GITHUB_RUN_ID: '77', FAKE_ADDRESS: await service({silent: true})};
    await run('scripts/deploy.sh', ['image'], {env, started: (program, said) => said.includes('Checking') && program.kill('SIGKILL')});
    assert.ok(JSON.stringify(fake.now().service).includes('check-77'), 'left behind');
    const {status, said} = await run('scripts/deploy.sh', ['--clean-up'], {env});
    assert.equal(status, 0, said);
    assert.ok(!JSON.stringify(fake.now().service).includes('check-77'));
  });
  test('an address that will not go ends in an error and the command to run', async () => {
    const {status, said} = await deploy({state: {fail: 'remove'}});
    assert.equal(status, 1);
    assert.ok(said.trimEnd().endsWith('gcloud run services update-traffic route-engine --remove-tags=check-by-hand --region australia-southeast2 --project test-project'), said);
  });
  test('a service that is switched off is left alone', async () => {
    const off = live();
    off.metadata.annotations = {'run.googleapis.com/scalingMode': 'manual', 'run.googleapis.com/manualInstanceCount': '0'};
    const result = await deploy({state: {service: off}});
    stayed(result, /switched off, so nothing was deployed/);
    assert.ok(result.log.every(each => each.includes(' describe ')), 'only looked');
  });
  test('a second deploy at the same time stops, and leaves the first one its address', async () => {
    const busy = live();
    busy.status.traffic.push({revisionName: 'v9', tag: 'check-123', url: 'x'});
    const {status, said, tags} = await deploy({state: {service: busy}});
    assert.equal(status, 1);
    assert.match(said, /another deploy is running/);
    assert.deepEqual(tags, ['check-123']);
  });
});

describe('google_setup.sh', {concurrency: true}, () => {
  const setUp = (fake, input = 'test-project\n\n') => run('scripts/google_setup.sh', ['test-project'], {env: fake.env, input});
  const changes = ({log}) => log.filter(([program, ...args]) => (program === 'curl' ? args.includes('POST')
    : /\b(create|create-oidc|update-oidc|update|enable|deploy|add-iam-policy-binding|set-cleanup-policies)\b/.test(args.slice(0, 5).join(' '))));

  test('makes everything once, the public step last, and is safe to run again', async () => {
    const fake = google();
    const first = await setUp(fake);
    assert.equal(first.status, 0, first.said);
    for (const each of ['test-project', 'australia-southeast2', 'GCP_PROVIDER  projects/123456789/']) assert.ok(first.said.includes(each), first.said);
    const once = fake.now();
    const lines = once.log.map(each => each.join(' '));
    const at = text => lines.findIndex(each => each.includes(text));
    assert.ok(once.public);
    assert.match(changes(once).at(-1).join(' '), /--max 1 --no-invoker-iam-check$/, 'public last');
    assert.ok(at('--add-exclusion') < at('run deploy') && at('"spendCap"') < at('run deploy'));
    assert.match(lines[at('run deploy')], /--max 1 --max-instances 1 --no-allow-unauthenticated/);
    const condition = lines[at('create-oidc')];
    for (const each of ["repository_id == '1500487947'", "ref == 'refs/heads/main'", "event_name == 'push'", "environment == 'cloud-run'"]) assert.ok(condition.includes(each), condition);
    assert.deepEqual(once.budgets.map(({amount, budgetFilter, spendCap}) => [amount.specifiedAmount.units, budgetFilter.creditTypesTreatment, !!spendCap]),
      [['5', 'EXCLUDE_ALL_CREDITS', false], ['10', 'EXCLUDE_ALL_CREDITS', true]]);

    const second = await setUp(fake);
    assert.equal(second.status, 0, second.said);
    const twice = fake.now();
    assert.deepEqual([twice.budgets, twice.made, twice.service], [once.budgets, once.made, once.service], 'nothing made twice');
  });
  test('makes nothing unless the project is typed back', async () => {
    for (const input of ['no\n', '\n', '']) {
      const fake = google();
      const {status} = await setUp(fake, input);
      assert.notEqual(status, 0);
      assert.deepEqual(changes(fake.now()), []);
    }
  });
  for (const [name, state, reason] of [
    ['Google refuses the cap', {refuseCap: true}, /not for this account[^]*Google refused it, above/],
    ['the cap never says Configured', {capState: 'STATE_UNSPECIFIED'}, /it says: STATE_UNSPECIFIED/],
    ['the status of the cap cannot be read', {unreadable: true}, /it says: its status could not be read/],
    ['the cap has already been reached', {capState: 'ENFORCED'}, /it says: ENFORCED/],
    ['a cap made by hand is too high', {budgets: [{amount: {specifiedAmount: {units: '50'}}, spendCap: {outputState: 'CONFIGURED'},
      budgetFilter: {projects: ['projects/test-project'], services: ['services/152E-C115-5142']}}]}, /over A\$10: it is A\$50/],
  ]) {
    test(`stops before anything is public if ${name}`, async () => {
      const fake = google(state);
      const {status, said} = await setUp(fake);
      assert.equal(status, 1, said);
      assert.match(said, reason);
      assert.match(said, /To set it by hand:/);
      const now = fake.now();
      assert.deepEqual([now.public, now.service], [undefined, undefined]);
    });
  }
  test('finds a cap made by hand', async () => {
    const fake = google({refuseCap: true, budgets: [{amount: {specifiedAmount: {units: '10'}}, spendCap: {outputState: 'CONFIGURED'},
      budgetFilter: {projects: ['projects/123456789'], services: ['services/152E-C115-5142']}}]});
    const {status, said} = await setUp(fake);
    assert.equal(status, 0, said);
    assert.equal(fake.now().budgets.length, 2, 'only the email budget was added');
  });
  test('stops if the bill is not in Australian dollars', async () => {
    const fake = google({currency: 'USD'});
    const {status, said} = await setUp(fake);
    assert.equal(status, 1);
    assert.match(said, /not AUD/);
    assert.deepEqual(changes(fake.now()), []);
  });
});

test('a wrong graph stops the image build', async () => {
  const place = folder();
  for (const name of ['release', 'target', 'data']) mkdirSync(join(place, name));
  for (const name of ['Dockerfile', '.dockerignore', 'release/SHA256SUMS']) copyFileSync(join(root, name), join(place, name));
  copyFileSync(join(root, 'src/test/resources/fixture/cbd.edges.tsv'), join(place, 'data/adelaide.graph'));
  writeFileSync(join(place, 'target/pfx.jar'), '');
  const {status, said} = await run('docker', ['build', '--progress=plain', '.'], {cwd: place});
  assert.notEqual(status, 0);
  assert.match(said, /adelaide\.graph: FAILED/);
});

test('the Pages build puts the address in both places and refuses a bad one', async () => {
  const build = address => run('node', ['scripts/build_pages.mjs', address]);
  for (const bad of ['', 'http://example.com', 'https://example.com/', 'https://example.com; script-src *', 'https://"x.com', 'https://X.com']) {
    assert.equal((await build(bad)).status, 1, bad);
  }
  assert.equal((await build('https://route-engine-example.a.run.app')).status, 0);
  const page = read('target/pages/index.html');
  assert.ok(page.includes("connect-src 'self' https://route-engine-example.a.run.app;"));
  assert.ok(page.includes('<meta name="route-service" content="https://route-engine-example.a.run.app">'));
  assert.equal(page.replaceAll('https://route-engine-example.a.run.app', 'http://127.0.0.1:8080'), read('web/index.html'), 'nothing else changed');
});

test('the map data has one name everywhere, and one checksum', () => {
  const tag = read('scripts/prepare_release.sh').match(/^tag=(.+)$/m)[1];
  for (const file of ['web/index.html', 'web/map-data-licence.txt', '.github/workflows/ci.yml']) assert.ok(read(file).includes(tag), file);
  assert.ok(read('release/SHA256SUMS').includes(`${JSON.parse(read('golden/adelaide.json')).graphSha256}  adelaide.graph`));
});
