// The real image, with 512 MB and 1 processor. Needs Docker, Chrome, target/pfx.jar and data/adelaide.graph, which is
// not in Git, so this is run by hand. It takes about 5 minutes: the daily limit is reached at 5 searches a second.
//   node --test --test-timeout=600000 src/test/go-live/container.test.mjs
// MEASURE=results/container.json also saves memory, start time and size. They are not Cloud Run's figures.
import assert from 'node:assert/strict';
import {execFile, execFileSync} from 'node:child_process';
import {randomBytes} from 'node:crypto';
import {readFileSync, writeFileSync} from 'node:fs';
import {cpus} from 'node:os';
import {after, before, describe, test} from 'node:test';
import {setTimeout as sleep} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';
import {promisify} from 'node:util';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const run = promisify(execFile);
const docker = (...args) => execFileSync('docker', args, {cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe']}).trim();
const IMAGE = 'pfx-service:test';
const PAGE = 'https://agrim1305.github.io';
const {routes} = JSON.parse(readFileSync(`${root}golden/adelaide.json`));
const started = [];
const measured = {};

const healthy = async url => {
  for (const deadline = performance.now() + 20000; performance.now() < deadline; await sleep(10)) {
    try { if ((await fetch(`${url}/health`)).ok) return; } catch { /* not yet */ }
  }
  assert.fail('never started');
};
const start = async (...args) => {
  const id = docker('run', '--detach', '--memory', '512m', '--cpus', '1', '--publish', '127.0.0.1::8080', IMAGE, ...args);
  started.push(id);
  const url = `http://${docker('port', id, '8080').split('\n')[0]}`;
  await healthy(url);
  return {id, url, log: () => docker('logs', id).split('\n'), inside: command => docker('exec', id, 'sh', '-c', command)};
};
/** Asks for a route as this visitor, and gives "200" or the refusal, such as "429 visitor_limit". */
const ask = async (url, visitor, {body = new URLSearchParams({from: routes[0].from, to: routes[0].to}), origin = PAGE, method = 'POST', path = '/route'} = {}) => {
  const reply = await fetch(url + path, {method, headers: {Origin: origin, 'X-Forwarded-For': visitor}, body: method === 'POST' ? body : undefined});
  const json = await reply.json();
  return reply.ok ? '200' : `${reply.status} ${json.error.code}`;
};
const memory = ({inside}) => ({
  containerPeakMb: Math.round(inside('cat /sys/fs/cgroup/memory.peak') / 1e4) / 100,
  programPeakMb: Math.round(inside("awk '/VmHWM/ {print $2}' /proc/1/status") * 1.024 / 10) / 100,
});

before(async () => {
  docker('build', '--quiet', '--provenance=false', '--tag', IMAGE, '.');
  if (!process.env.MEASURE) return;
  const starts = [];
  for (let i = 0; i < 10; i++) { // one at a time, with nothing else of ours running
    const begun = performance.now();
    const {id, log} = await start();
    const seen = performance.now() - begun;
    const inside = new Date(JSON.parse(log()[0]).time) - new Date(docker('inspect', '--format', '{{.State.StartedAt}}', id));
    starts.push({untilItAnswersMs: Math.round(seen), untilItListensMs: inside});
    if (i === 9) measured.afterStarting = memory({inside: command => docker('exec', id, 'sh', '-c', command)});
    docker('rm', '--force', id);
  }
  measured.starts = starts;
  for (const name of ['untilItAnswersMs', 'untilItListensMs']) {
    const sorted = starts.map(each => each[name]).sort((a, b) => a - b);
    measured[name] = {median: (sorted[4] + sorted[5]) / 2, slowest: sorted[9]};
  }
});
after(() => {
  if (started.length) docker('rm', '--force', ...started);
  if (process.env.MEASURE) writeFileSync(process.env.MEASURE, `${JSON.stringify({...JSON.parse(process.env.ABOUT ?? '{}'), docker: docker('version', '--format', '{{.Server.Version}} {{.Server.Arch}}'), computer: cpus()[0].model, ...measured}, null, 2)}\n`);
});

describe('the container', {concurrency: true}, () => {
  test('gives the 20 golden routes, refuses another site, and is not root', async () => {
    const box = await start();
    const {stdout} = await run('node', ['scripts/check_service.mjs', box.url, PAGE], {cwd: root});
    assert.match(stdout, /All right: 20 golden routes and one refusal/);
    assert.equal(box.inside('id -u'), '10001');
    assert.equal(box.inside("awk '/^Uid/ {print $2, $3}' /proc/1/status"), '10001 10001', 'nor is the program');
    assert.equal(box.inside('ls /app'), 'adelaide.graph\npfx.jar');
    assert.equal(box.inside('touch /app/x 2>&1 || echo refused').split('\n').at(-1), 'refused');
  });

  test('refuses bad requests, holds the limit for a visitor, and logs no coordinate or address', async () => {
    const box = await start();
    const visitors = ['203.0.113.7', '203.0.113.8', '203.0.113.9', '2001:db8:77::1'];
    const secret = '-34.9123456,138.6123456';
    assert.equal(await ask(box.url, visitors[0], {body: `from=${secret}&to=${secret}&${'x'.repeat(1000)}`}), '413 too_large');
    for (const body of ['', '%', `from=${secret}`, `from=${secret}&to=%zz`, 'from=-34.9123456,938.6123456&to=1,1', randomBytes(60), randomBytes(900)]) {
      assert.equal(await ask(box.url, visitors[0], {body}), '400 bad_request');
    }
    assert.equal(await ask(box.url, visitors[1], {origin: 'https://example.com'}), '403 wrong_origin');
    assert.match(await ask(box.url, visitors[1], {method: 'GET', path: `/route?from=${secret}&to=${secret}`}), /^405 /);
    assert.equal(await ask(box.url, visitors[1], {method: 'GET', path: '/metrics'}), '404 not_found');
    const ten = await Promise.all(Array.from({length: 14}, () => ask(box.url, visitors[2])));
    const got = ten.filter(each => each === '200').length;
    assert.ok(got >= 10 && got <= 11, `${ten}`); // one more if the first ten took a second
    assert.ok(ten.every(each => each === '200' || each === '429 visitor_limit'), `${ten}`);
    assert.equal(await ask(box.url, `198.51.100.1, ${visitors[2]}`), '429 visitor_limit', 'a forged address in front does not help');
    assert.equal(await ask(box.url, visitors[3]), '200', 'someone else is let in');
    await sleep(200);
    const lines = box.log();
    assert.ok(lines.length > 20);
    for (const line of lines) {
      for (const hidden of ['34.9', '138.6', '938.6', '203.0.113', '198.51', '2001:db8', '172.', '192.168']) {
        assert.ok(!line.includes(hidden) || line.includes('"event":"start"'), line);
      }
    }
  });

  test('lets sixteen in at once from everyone together', async () => {
    const box = await start();
    const all = await Promise.all(Array.from({length: 40}, (_, i) => ask(box.url, `198.51.100.${i}`)));
    const got = all.filter(each => each === '200').length;
    assert.ok(got >= 16 && got <= 26, `${got} of 40`); // and 5 more for each second they took
    assert.ok(all.every(each => each === '200' || each === '429 rate_limit'), `${all}`);
  });

  test('stops at 1,500 searches in a day', async () => {
    const box = await start();
    const counts = {};
    for (let i = 0; i < 1600 && !counts['429 daily_limit']; i++) {
      const due = sleep(200);
      const {from, to} = routes[i % 20];
      const reply = await ask(box.url, `10.0.${i >> 8}.${i & 255}`, {body: new URLSearchParams({from, to, algorithm: i % 2 ? 'dijkstra' : 'astar', path: 'true'})});
      counts[reply] = (counts[reply] ?? 0) + 1;
      await due;
    }
    assert.equal(counts['200'], 1500, JSON.stringify(counts));
    assert.equal(counts['429 daily_limit'], 1);
    assert.equal(docker('inspect', '--format', '{{.State.OOMKilled}} {{.State.Running}}', box.id), 'false true');
    measured.after1500Searches = memory(box);
    const stopping = performance.now();
    docker('stop', box.id);
    measured.stopMs = Math.round(performance.now() - stopping);
    assert.match(box.log().at(-1), /"allRequestsFinished":true/);
  });

  test('the built page gets a route from it, in Chrome', async () => {
    const port = 18473;
    const box = await start('--public', `http://localhost:${port}`);
    const {stdout} = await run('node', ['--test', '--test-reporter=tap', '--test-timeout=90000', '--test-name-pattern=built for GitHub Pages', 'src/test/web/browser.test.mjs'],
      {cwd: root, env: {...process.env, NODE_TEST_CONTEXT: undefined, ROUTE_SERVICE: box.url, PAGE_PORT: port}});
    assert.match(stdout, /# pass 1\n# fail 0/);
    assert.equal(box.log().filter(line => line.includes('"path":"/route"')).length >= 2, true, 'the container was asked');
  });
});
