// The page in headless Chrome, at a different address from the service, as they will be live.
// Needs Chrome (or its path in CHROME) and target/pfx.jar.
import assert from 'node:assert/strict';
import {execFileSync, spawn} from 'node:child_process';
import {existsSync, mkdtempSync, readFileSync, rmSync} from 'node:fs';
import {createServer} from 'node:http';
import {tmpdir} from 'node:os';
import {extname, join} from 'node:path';
import {createInterface} from 'node:readline';
import {after, before, test} from 'node:test';
import {setTimeout as sleep} from 'node:timers/promises';
import {fileURLToPath} from 'node:url';

const root = fileURLToPath(new URL('../../../', import.meta.url));
const CHROME = [process.env.CHROME, '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome']
  .find(path => path && existsSync(path));
const TYPES = {'.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json',
  '.svg': 'image/svg+xml', '.woff2': 'font/woff2'};
const cleanUp = [];
let chrome;

const listen = (server, port = 0) => new Promise((resolve, reject) => {
  server.on('error', reject).listen(port, '127.0.0.1', () => resolve(server.address().port));
  cleanUp.push(() => { server.closeAllConnections(); server.close(); });
});

before(async () => {
  assert.ok(CHROME, 'Chrome was not found: put its path in CHROME');
  const profile = mkdtempSync(join(tmpdir(), 'chrome-'));
  const program = spawn(CHROME, ['--headless=new', '--remote-debugging-port=0', '--no-first-run', '--no-sandbox',
    `--user-data-dir=${profile}`, 'about:blank'], {stdio: ['ignore', 'ignore', 'pipe']});
  cleanUp.push(async () => {
    const ended = new Promise(resolve => program.on('exit', resolve));
    if (chrome) { // asked to close, it closes its helpers and finishes writing
      const socket = new WebSocket((await (await fetch(`http://${chrome}/json/version`)).json()).webSocketDebuggerUrl);
      socket.onopen = () => socket.send('{"id": 1, "method": "Browser.close"}');
    } else {
      program.kill();
    }
    const stuck = setTimeout(() => program.kill('SIGKILL'), 10000);
    await ended;
    clearTimeout(stuck);
    program.stderr.destroy(); // Chrome may have started its updater, which would hold this open and keep us here
    // Its helpers may end a little later. They were all started with the folder's name.
    const helpers = () => execFileSync('ps', ['-A', '-ww', '-o', 'pid=,command='], {encoding: 'utf8'}).split('\n')
      .filter(line => line.includes(profile)).map(line => parseInt(line, 10));
    for (const deadline = performance.now() + 5000; helpers().length && performance.now() < deadline;) await sleep(50);
    for (const pid of helpers()) {
      try { process.kill(pid, 'SIGKILL'); } catch { /* it has just ended */ }
    }
    try {
      rmSync(profile, {recursive: true, force: true, maxRetries: 5, retryDelay: 200});
    } catch (problem) {
      console.warn(`Warning: Chrome's temporary folder was not deleted: ${problem.message}`);
    }
  });
  for await (const line of createInterface({input: program.stderr})) {
    const found = line.match(/ws:\/\/\S+/);
    if (found) {
      chrome = new URL(found[0]).host;
      return;
    }
  }
});
after(async () => {
  for (const each of cleanUp.reverse()) await each();
});

/** Serves web/ with the service's address changed, and gives the page's origin. Without the saved example, the page opens on the whole map. */
async function site(service, example = false) {
  const port = await listen(createServer((request, reply) => {
    const file = join(root, 'web', request.url === '/' ? 'index.html' : request.url);
    if (!existsSync(file) || !example && file.endsWith('example.json')) return reply.writeHead(404).end();
    let body = readFileSync(file);
    if (file.endsWith('.html')) body = String(body).replaceAll('http://127.0.0.1:8080', service());
    return reply.writeHead(200, {'Content-Type': TYPES[extname(file)] ?? 'application/octet-stream'}).end(body);
  }));
  return `http://localhost:${port}`;
}

/** A stand-in for the service. `answer(form)` gives [status, body]. */
const standIn = answer => createServer(async (request, reply) => {
  let body = '';
  for await (const part of request) body += part;
  const [status, json] = answer(Object.fromEntries(new URLSearchParams(body)));
  reply.writeHead(status, {'Content-Type': 'application/json', 'Access-Control-Allow-Origin': '*'}).end(JSON.stringify(json));
});
const refuse = (status, code) => () => [status, {error: {code, message: 'for programs'}}];
const point = text => text.split(',').map(Number);
const found = (more = {}) => form => [200, {millis: 1352000, seconds: 1352, meters: 32461,
  nodesExamined: form.algorithm === 'astar' ? 9468 : 50886, path: [point(form.from), point(form.to)], ...more}];

/** Opens the page in a tab of its own, with what it takes to use and watch it. */
async function open(url, {example = false, width = 1200, height = 800, touch = false, watched = false, dark = false, calm = false} = {}) {
  const tab = await (await fetch(`http://${chrome}/json/new?about:blank`, {method: 'PUT'})).json();
  const socket = new WebSocket(tab.webSocketDebuggerUrl);
  await new Promise(resolve => { socket.onopen = resolve; });
  const waiting = new Map();
  const page = {asked: [], urls: [], problems: []};
  let id = 0;
  socket.onmessage = ({data}) => {
    const {id: answered, result, error, method, params} = JSON.parse(data);
    if (answered) waiting.get(answered)(error ? Promise.reject(new Error(error.message)) : result);
    if (method === 'Network.requestWillBeSent') {
      page.urls.push(params.request.url);
      if (params.request.method === 'POST') page.asked.push(Object.fromEntries(new URLSearchParams(params.request.postData)));
    }
    if (method === 'Runtime.exceptionThrown') page.problems.push(params.exceptionDetails.exception?.description);
    if (method === 'Log.entryAdded' && params.entry.source === 'security') page.problems.push(params.entry.text);
  };
  const send = (method, params = {}) => new Promise(resolve => {
    waiting.set(++id, resolve);
    socket.send(JSON.stringify({id, method, params}));
  });
  page.run = async expression => {
    const {result, exceptionDetails} = await send('Runtime.evaluate', {expression, awaitPromise: true, returnByValue: true});
    assert.ok(!exceptionDetails, exceptionDetails?.exception?.description);
    return result.value;
  };
  page.text = () => page.run("document.querySelector('main')?.innerText ?? ''"); // nothing yet while the page arrives
  page.until = async (wanted, ms = 8000) => {
    const deadline = performance.now() + ms;
    let text;
    while (!(text = await page.text()).includes(wanted)) {
      assert.ok(performance.now() < deadline, `never said "${wanted}" but: ${text}`);
      await sleep(30);
    }
    return text;
  };
  page.mouse = (type, x, y, more = {}) => send('Input.dispatchMouseEvent', {type, x, y, button: 'left', clickCount: 1, ...more});
  page.click = async (x, y) => {
    await page.mouse('mousePressed', x, y);
    await page.mouse('mouseReleased', x, y);
  };
  page.key = async (key, more = {}) => {
    const text = key === 'Enter' ? '\r' : key.length === 1 ? key : undefined;
    await send('Input.dispatchKeyEvent', {type: 'keyDown', key, code: key, text, windowsVirtualKeyCode: {Enter: 13, Tab: 9, ' ': 32, Escape: 27, ArrowDown: 40, ArrowUp: 38}[key], ...more});
    await send('Input.dispatchKeyEvent', {type: 'keyUp', key, code: key, ...more});
  };
  page.fingers = (type, ...points) => send('Input.dispatchTouchEvent', {type, touchPoints: points.map(([x, y], i) => ({x, y, id: i}))});
  page.tap = async (x, y) => {
    await page.fingers('touchStart', [x, y]);
    await page.fingers('touchEnd');
  };
  page.drag = async (from, to, steps = 8) => {
    const at = i => from.map((value, k) => value + (to[k] - value) * i / steps);
    await (touch ? page.fingers('touchStart', from) : page.mouse('mousePressed', ...from));
    for (let i = 1; i <= steps; i++) await (touch ? page.fingers('touchMove', at(i)) : page.mouse('mouseMoved', ...at(i), {buttons: 1}));
    await (touch ? page.fingers('touchEnd') : page.mouse('mouseReleased', ...to));
  };
  page.type = text => send('Input.insertText', {text});
  page.press = id => page.run(`document.getElementById('${id}').click()`);
  page.ends = () => page.run("['from', 'to'].map(id => document.getElementById(id).value)");
  /** The places [latitude, longitude] at two spots on the screen, found by asking for a route between them. */
  page.places = async (a, b, pick = touch ? page.tap : page.click) => {
    if ((await page.ends())[1]) { // a new start goes somewhere clear of the last ends, and is dragged into place
      let clear;
      for (const [dx, dy] of [[45, 0], [-45, 0], [0, 45], [0, -45]]) {
        clear = [a[0] + dx, a[1] + dy];
        await pick(...clear);
        if (!(await page.ends())[1]) break;
      }
      assert.equal((await page.ends())[1], '', 'started again');
      await page.drag(clear, a);
    } else {
      await pick(...a);
    }
    const before = page.asked.length;
    await pick(...b);
    await eventually(() => page.asked.length > before, 'asked for a route');
    return [point(page.asked[before].from), point(page.asked[before].to)];
  };
  await send('Runtime.enable');
  await send('Log.enable');
  await send('Network.enable');
  await send('Emulation.setDeviceMetricsOverride', {width, height, deviceScaleFactor: 1, mobile: touch});
  await send('Emulation.setTouchEmulationEnabled', {enabled: touch, maxTouchPoints: 5});
  await send('Emulation.setFocusEmulationEnabled', {enabled: true});
  await send('Emulation.setEmulatedMedia', {features: [{name: 'prefers-color-scheme', value: dark ? 'dark' : 'light'},
    {name: 'prefers-reduced-motion', value: calm ? 'reduce' : 'no-preference'}]});
  await send('Page.enable');
  if (watched) await send('Page.addScriptToEvaluateOnNewDocument', {source: `(${watchNames})()`});
  await send('Page.navigate', {url});
  await page.until(example ? 'Saved example' : 'Or try one of these');
  await eventually(() => page.urls.some(each => each.endsWith('/names.json')), 'loaded the names');
  await sleep(300); // for the last of the map to arrive and be drawn
  return page;
}

const eventually = async (check, what) => {
  for (const deadline = performance.now() + 8000; !check(); await sleep(20)) {
    assert.ok(performance.now() < deadline, `never ${what}`);
  }
};
/** Waits for two drawn frames, so that what was last done to the page is on the screen. */
const twoFrames = page => page.run('new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => done())))');
/** Waits until something in the page has been the same for ten drawn frames, and fails if it still changes after ten seconds. */
const still = async (page, what, name) => assert.ok(await page.run(`new Promise(done => {
  const begun = performance.now();
  let was, same = 0;
  requestAnimationFrame(function next() {
    const now = JSON.stringify(${what});
    same = now === was ? same + 1 : 0;
    was = now;
    if (now && same >= 10) done(true);
    else if (performance.now() - begun > 10000) done(false);
    else requestAnimationFrame(next);
  });
})`), `${name} was still moving after 10 seconds`);
const near = (actual, wanted, within, what) => actual.forEach((value, i) => assert.ok(Math.abs(value - wanted[i]) <= within,
  `${what}: ${actual} is not ${wanted}`));
const stubbed = async (answer, options) => {
  const port = await listen(standIn(answer));
  return open(await site(() => `http://127.0.0.1:${port}`, options?.example), options);
};
const SAME = 'Both searches found the same fastest time.';

test('two clicks give a route from the real service', async () => {
  const graph = join(root, 'target/web-test.graph');
  const jar = ['-jar', join(root, 'target/pfx.jar')];
  execFileSync('java', [...jar, 'build-graph', '--edges', join(root, 'src/test/resources/fixture/cbd.edges.tsv'), '--out', graph]);
  let address = '';
  const origin = await site(() => address);
  const service = spawn('java', [...jar, 'serve', '--graph', graph, '--port', '0', '--public', origin], {stdio: ['ignore', 'pipe', 'inherit']});
  cleanUp.push(() => service.kill());
  const lines = createInterface({input: service.stdout})[Symbol.asyncIterator]();
  address = `http://127.0.0.1:${JSON.parse((await lines.next()).value).port}`;

  const page = await open(origin);
  const [[top, left], [bottom, right]] = await page.places([700, 200], [900, 600]);
  await page.until('No road near that point. Try closer to a street.');
  const spot = (lat, lon) => [700 + (lon - left) / (right - left) * 200, 200 + (lat - top) / (bottom - top) * 400];
  const city = spot(-34.92, 138.6);
  for (let i = 0; i < 4; i++) await page.mouse('mouseWheel', ...city, {deltaX: 0, deltaY: -400, button: 'none'});
  const [from, to] = await page.places(city, [city[0], city[1] + 60]);
  near(from, [-34.92, 138.6], 0.002, 'zooming keeps the place under the mouse where it is');
  assert.ok(from[0] - to[0] < 0.02, 'zoomed in');
  const text = await page.until(SAME);
  assert.match(text, /\d+\s+min\s+\d+\.\d km/);
  assert.match(text, /Doesn't know about traffic, lights or turn bans, so allow extra time and obey the signs\./);
  assert.deepEqual(page.asked.slice(-2).map(({algorithm, path}) => [algorithm, path]), [['astar', 'true'], ['dijkstra', 'false']]);
  assert.ok(page.urls.every(url => url.startsWith(origin) || url === `${address}/route`), `${page.urls}`);
  assert.equal(await page.run('document.cookie + localStorage.length + sessionStorage.length'), '00');
  assert.equal(await page.run("document.fonts.check('16px Overpass') && [...document.fonts].every(f => f.status === 'loaded')"), true);
  assert.deepEqual(page.problems, []);
});

test('the page built for GitHub Pages works in its folder, saved example first', async () => {
  // ROUTE_SERVICE tries it with a service that is already running for the page at http://localhost:PAGE_PORT.
  let address = process.env.ROUTE_SERVICE;
  const port = await listen(createServer((request, reply) => {
    const file = join(root, 'target/pages', request.url.replace(/^\/route-engine\//, '').replace(/^$/, 'index.html'));
    if (!request.url.startsWith('/route-engine/') || !existsSync(file)) return reply.writeHead(404).end();
    return reply.writeHead(200, {'Content-Type': TYPES[extname(file)] ?? 'application/octet-stream'}).end(readFileSync(file));
  }), Number(process.env.PAGE_PORT ?? 0));
  const origin = `http://localhost:${port}`;
  if (!address) {
    const jar = ['-jar', join(root, 'target/pfx.jar')];
    const graph = join(root, 'target/pages-test.graph');
    execFileSync('java', [...jar, 'build-graph', '--edges', join(root, 'src/test/resources/fixture/cbd.edges.tsv'), '--out', graph]);
    const service = spawn('java', [...jar, 'serve', '--graph', graph, '--port', '0', '--public', origin], {stdio: ['ignore', 'pipe', 'inherit']});
    cleanUp.push(() => service.kill());
    address = `http://127.0.0.1:${JSON.parse((await createInterface({input: service.stdout})[Symbol.asyncIterator]().next()).value).port}`;
  }
  execFileSync('node', [join(root, 'scripts/build_pages.mjs'), address]);

  const page = await open(`${origin}/route-engine/`, {example: true});
  const [a, b] = [[800, 250], [1000, 550]];
  const [[top, left], [bottom, right]] = await page.places(a, b);
  const city = [a[0] + (138.6 - left) / (right - left) * (b[0] - a[0]), a[1] + (-34.92 - top) / (bottom - top) * (b[1] - a[1])];
  for (let i = 0; i < 3; i++) await page.mouse('mouseWheel', ...city, {deltaX: 0, deltaY: -400, button: 'none'});
  await sleep(500); // for any answer about the first two places
  await page.places(city, [city[0], city[1] + 60]);
  await page.until(SAME);
  assert.ok(page.urls.every(url => url.startsWith(`${origin}/route-engine/`) || url === `${address}/route`), `${page.urls}`);
  assert.deepEqual(page.problems, []);
});

test('each refusal has its message', async () => {
  let answer;
  const page = await stubbed(form => answer(form));
  for (const [status, code, message] of [
    [404, 'no_road_nearby', 'No road near that point. Try closer to a street.'],
    [404, 'no_route', 'There is no way to drive between those two points.'],
    [503, 'busy', 'Busy right now. Try again in a moment.'],
    [429, 'visitor_limit', 'That was a lot of routes. Try again in a few seconds.'],
    [429, 'rate_limit', 'The map is popular right now. Try again in a few seconds.'],
    [429, 'daily_limit', "Today's routes are used up. They come back at midnight, Adelaide time."],
    [500, 'internal', 'Something went wrong finding that route. Try again.']]) {
    answer = refuse(status, code);
    await page.places([600, 300], [700, 400]);
    await page.until(message);
  }
  await page.click(20, 700); // the sea
  await page.until('That is outside the map. Pick a point in Greater Adelaide.');
});

test('says "same fastest time" only when it is, and keeps the route if the comparison fails', async () => {
  let second = found({millis: 1352001});
  const page = await stubbed(form => (form.algorithm === 'astar' ? found()(form) : second(form)));
  await page.places([600, 300], [700, 400]);
  const text = await page.until('50,886');
  assert.ok(text.includes('The two searches disagree') && !/same fastest/.test(text), text);
  second = refuse(429, 'visitor_limit');
  await page.places([600, 300], [700, 400]);
  await page.until("Dijkstra's reply did not arrive");
  assert.match(await page.text(), /23\s+min[^]*9,468/);
  assert.ok(!/50,886|a lot of routes|same fastest/.test(await page.text()));
});

test('an example trip works by keyboard alone', async () => {
  const page = await stubbed(found());
  const focused = () => page.run('document.activeElement.id || document.activeElement.innerText');
  const tabTo = async wanted => {
    for (let i = 0; i < 12 && await focused() !== wanted; i++) await page.key('Tab');
    assert.equal(await focused(), wanted);
  };
  await tabTo('Victoria Square to Mount Barker');
  await page.key('Enter');
  const text = await page.until(SAME);
  assert.match(text, /23\s+min\s+32\.5 km/);
  near([...point(page.asked[0].from), ...point(page.asked[0].to)], [-34.92861, 138.59987, -35.06413, 138.85864], 1e-5, 'the example');
  assert.equal(await focused(), 'map', 'the focus is not lost with the button');
  await tabTo('follow');
  await page.key('Enter');
  assert.equal(await focused(), 'pause');
  await page.key('Escape');
  assert.equal(await focused(), 'follow');
});

test('arrows, + and - and Enter work the map', async () => {
  const page = await stubbed(refuse(404, 'no_route'), {watched: true});
  const [middle, east] = await page.places([600, 400], [700, 400]);
  const pixel = (east[1] - middle[1]) / 100;
  const press = async (...keys) => { // then pick the middle twice, which is what Enter does
    await page.run("document.getElementById('map').focus()");
    const before = page.asked.length;
    for (const key of [...keys, 'Enter', 'Enter']) {
      await page.key(key);
      if ('+=-'.includes(key)) await still(page, 'frames_.length', 'the map'); // the zoom glides, and then nothing more is drawn
    }
    await eventually(() => page.asked.length > before, 'asked for a route');
    assert.equal(page.asked[before].from, page.asked[before].to);
    return point(page.asked[before].from);
  };
  near(await press(), middle, 1e-5, 'Enter');
  near(await press('ArrowRight'), [middle[0], middle[1] + 80 * pixel], 1e-5, 'right');
  near(await press('ArrowLeft'), middle, 1e-5, 'and back');
  const up = await press('ArrowUp');
  assert.ok(up[0] > middle[0] + 0.05 && Math.abs(up[1] - middle[1]) < 1e-5, 'up is north');
  near(await press('ArrowDown'), middle, 1e-5, 'down');
  near(await press('+', '=', 'ArrowRight'), [middle[0], middle[1] + 80 * pixel / 2.25], 1e-5, 'moves less when closer');
  near(await press('ArrowLeft', '-', '-', 'ArrowRight'), [middle[0], middle[1] + 80 * pixel], 1e-4, 'and - undoes +');
  await page.key('ArrowLeft', {modifiers: 2});
  near(await press(), [middle[0], middle[1] + 80 * pixel], 1e-4, 'Control and an arrow are left to the browser');
});

test('a mouse drags the map without picking a place', async () => {
  const page = await stubbed(refuse(404, 'no_route'));
  const before = await page.places([600, 300], [700, 400]);
  const [ends, asked] = [await page.ends(), page.asked.length];
  await page.mouse('mousePressed', 640, 350); // away from both ends
  for (const x of [660, 700, 740]) await page.mouse('mouseMoved', x, 350 + (x - 640) / 2, {buttons: 1});
  await page.mouse('mouseReleased', 740, 400);
  assert.deepEqual([await page.ends(), page.asked.length], [ends, asked]);
  const pixel = (before[1][1] - before[0][1]) / 100;
  near([(await page.places([700, 350], [800, 300]))[0][1]], [before[0][1]], 7 * pixel, 'the place came along');
});

test('two fingers zoom and move the map, and a tap picks', async () => {
  const page = await stubbed(refuse(404, 'no_route'), {width: 390, height: 844, touch: true});
  const [a, b] = [[150, 250], [250, 350]];
  const before = await page.places(a, b);
  const apart = ([p, q]) => q[1] - p[1];
  const middle = ([p, q]) => [(p[0] + q[0]) / 2, (p[1] + q[1]) / 2];
  const pinch = async (from, to) => {
    const [ends, asked] = [await page.ends(), page.asked.length];
    await page.fingers('touchStart', ...from);
    for (let i = 1; i <= 8; i++) {
      await page.fingers('touchMove', ...from.map(([x, y], f) => [x + (to[f][0] - x) * i / 8, y + (to[f][1] - y) * i / 8]));
    }
    await page.fingers('touchEnd');
    assert.deepEqual([await page.ends(), page.asked.length], [ends, asked], 'a pinch picks nothing');
  };
  await pinch([[175, 300], [225, 300]], [[125, 300], [275, 300]]); // three times as far apart, about the same middle
  const closer = await page.places(a, b);
  assert.ok(Math.abs(apart(before) / apart(closer) - 3) < 0.05, `zoomed by ${apart(before) / apart(closer)}`);
  near(middle(closer), middle(before), 0.002, 'about the fingers');
  await pinch([[150, 300], [250, 300]], [[190, 340], [290, 340]]); // together, 40 right and 40 down
  const moved = await page.places([a[0] + 40, a[1] + 40], [b[0] + 40, b[1] + 40]);
  assert.ok(Math.abs(apart(closer) / apart(moved) - 1) < 0.02, 'no zoom');
  near(middle(moved), middle(closer), 0.002, 'the map came along');
  await pinch([[100, 300], [300, 300]], [[175, 300], [225, 300]]);
  assert.ok(apart(await page.places(a, b)) > apart(moved) * 2.5, 'and back out');
  const sizes = await page.run(`[...document.querySelectorAll('button')].filter(b => b.offsetWidth).map(b => Math.min(b.offsetWidth, b.offsetHeight))`);
  assert.ok(sizes.length >= 3 && sizes.every(size => size >= 44), `${sizes}`);
});

test('waits for a server that is starting', async () => {
  const spare = createServer();
  const port = await listen(spare);
  await new Promise(resolve => { spare.close(resolve); });
  const page = await open(await site(() => `http://127.0.0.1:${port}`));
  await page.places([600, 300], [700, 400]);
  await page.until('Starting the server…');
  await listen(standIn(found()), port);
  await page.until(SAME);
});

test('gives up on a server that never answers, and leaves the map working', async () => {
  const silent = createServer(() => {}); // takes the request and says nothing
  const port = await listen(silent);
  const page = await open(await site(() => `http://127.0.0.1:${port}`));
  await page.places([600, 300], [700, 400]);
  await page.until('Starting the server…');
  await page.until('The route server is not answering. The map still works; try again later.', 32000);
  await page.click(800, 500);
  await page.until('Now choose where to go.');
});

/** Runs in the page before anything else: keeps the names written on the canvas in each frame, just as they were written. */
function watchNames() {
  window.frames_ = [];
  const {fillRect, fillText} = CanvasRenderingContext2D.prototype;
  CanvasRenderingContext2D.prototype.fillRect = function (...box) { // each frame begins by painting the land
    window.frames_.push([]);
    return fillRect.apply(this, box);
  };
  CanvasRenderingContext2D.prototype.fillText = function (text, ...at) {
    const {a, b, e, f} = this.getTransform();
    window.frames_.at(-1).push({text, when: document.timeline.currentTime, x: e / devicePixelRatio, y: f / devicePixelRatio, angle: Math.atan2(b, a),
      width: this.measureText(text).width, size: parseFloat(this.font.match(/([\d.]+)px/)[1]), ink: this.fillStyle, halo: this.strokeStyle, solid: this.globalAlpha});
    return fillText.call(this, text, ...at);
  };
  // The ends of the route and the car, and with ROUTE_ set each line drawn in its colours, as they were drawn last.
  const {arc, roundRect, beginPath, moveTo, lineTo, stroke} = CanvasRenderingContext2D.prototype;
  window.pins_ = {};
  CanvasRenderingContext2D.prototype.arc = function (x, y, ...more) {
    window.pins_.start = [x, y];
    return arc.call(this, x, y, ...more);
  };
  CanvasRenderingContext2D.prototype.roundRect = function (x, y, w, h, ...more) {
    window.pins_.end = [x + w / 2, y + h / 2];
    return roundRect.call(this, x, y, w, h, ...more);
  };
  const {closePath} = CanvasRenderingContext2D.prototype; // only the car's outline is closed
  CanvasRenderingContext2D.prototype.closePath = function () {
    const {e, f} = this.getTransform();
    window.pins_.car = [e / devicePixelRatio, f / devicePixelRatio];
    return closePath.call(this);
  };
  let line;
  CanvasRenderingContext2D.prototype.beginPath = function () {
    line = [];
    return beginPath.call(this);
  };
  for (const [name, original] of Object.entries({moveTo, lineTo})) {
    CanvasRenderingContext2D.prototype[name] = function (x, y) {
      if (window.ROUTE_) line.push([x, y]);
      return original.call(this, x, y);
    };
  }
  CanvasRenderingContext2D.prototype.stroke = function () {
    if (line?.length && window.ROUTE_?.[this.strokeStyle]) window.lines_[window.ROUTE_[this.strokeStyle]] = line;
    return stroke.call(this);
  };
}

/** The corners of a name, letters only, and whether two such shapes meet: they do unless a side of one parts them. */
const corners = ({x, y, angle, width, size}) => [[-1, -1], [1, -1], [1, 1], [-1, 1]].map(([i, j]) => {
  const [along, across] = [i * width / 2, j * size / 2];
  return [x + along * Math.cos(angle) - across * Math.sin(angle), y + along * Math.sin(angle) + across * Math.cos(angle)];
});
const meet = (some, others) => [some, others].every(shape => shape.every(([x, y], i) => {
  const [nx, ny] = shape[(i + 1) % shape.length];
  const along = points => points.map(([px, py]) => (px - x) * (ny - y) - (py - y) * (nx - x));
  const [a, b] = [along(some), along(others)];
  return Math.min(...a) < Math.max(...b) && Math.min(...b) < Math.max(...a);
}));
/** WCAG's contrast between two colours, #rrggbb, such as a name's and the edge drawn round it. */
const contrast = (...pair) => {
  const light = colour => [1, 3, 5].map(i => parseInt(colour.slice(i, i + 2), 16) / 255)
    .map(v => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)).reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
  const [dark, bright] = pair.map(light).sort((a, b) => a - b);
  return (bright + 0.05) / (dark + 0.05);
};

const screens = [{what: 'computer', width: 1440, height: 900, touch: false, most: 25, least: 14},
  {what: 'phone', width: 390, height: 844, touch: true, most: 12, least: 13},
  {what: 'phone on its side', width: 844, height: 390, touch: true, most: 12, least: 13}];
const TOWNS = ['Adelaide', 'Gawler', 'Glenelg', 'Morphett Vale', 'Mount Barker', 'Salisbury', 'Strathalbyn', 'Willunga'];
const frames = page => page.run('frames_.splice(0, frames_.length - 1).concat([structuredClone(frames_.at(-1))])');

/** Checks every frame since the last check, and gives the names in the newest. */
async function checkNames(page, {what, most, least}, stage, route = []) {
  const panels = await page.run(`[...document.querySelectorAll('.glass, #view, footer')].filter(e => getComputedStyle(e).visibility !== 'hidden').map(e => e.getBoundingClientRect())
    .map(({left, top, right, bottom}) => [[left, top], [right, top], [right, bottom], [left, bottom]])`);
  const all = await frames(page);
  for (const names of all) {
    const at = `${what}, ${stage}: ${names.map(({text}) => text)}`;
    assert.ok(names.length <= most, `${names.length} names on a ${at}`);
    const shapes = names.map(corners);
    names.forEach(({text, size, ink, halo}, i) => {
      assert.ok(size >= least, `${text} is ${size} px on a ${at}`);
      assert.ok(contrast(ink, halo) >= 7, `${text} is faint on a ${at}`);
      for (let j = 0; j < i; j++) assert.ok(!meet(shapes[i], shapes[j]), `${text} overlaps ${names[j].text} on a ${at}`);
      for (const other of [...panels, ...route]) assert.ok(!meet(shapes[i], other), `${text} is under something on a ${at}`);
    });
  }
  return all;
}

const wheel = async (page, [x, y], by, steps = 8) => {
  for (let i = 0; i < steps; i++) {
    await page.mouse('mouseWheel', x, y, {deltaX: 0, deltaY: -Math.log(by) / steps / 0.0025, button: 'none'});
    await sleep(25);
  }
};
const settled = () => sleep(800); // new names wait for the zoom to stop, and then take a moment to come in

// One at a time: on CI, tabs open together were drawn so slowly that a zoom took many seconds.
for (const kind of [...screens.map((each, i) => ({...each, dark: i === 1})), {...screens[0], dark: true}]) {
  test(`names on a ${kind.what} ${kind.dark ? 'at night' : 'by day'} are few, readable and clear at every zoom, and do not flicker`, async () => {
    const page = await stubbed(found(), {...kind, watched: true});
    const step = async (stage, act) => {
      await act();
      return checkNames(page, kind, stage);
    };
    let last = (await step('the whole map', settled)).at(-1);
    const texts = names => names.map(({text}) => text);
    assert.ok(texts(last).filter(text => text !== 'Gulf St Vincent').every(text => TOWNS.includes(text)), texts(last).join());
    if (kind.what === 'computer') assert.deepEqual(texts(last).toSorted(), [...TOWNS, 'Gulf St Vincent'].toSorted());
    assert.ok(!page.urls.some(url => url.endsWith('-names.bin')), 'street names are not loaded before they are needed');

    let {x, y} = last.find(({text}) => text === 'Adelaide');
    if (kind.touch) await page.tap(x + 110, y); // a start: the list of trips, which covers half a phone, goes
    for (const [stage, by] of [['main suburbs', 2.5], ['suburbs', 2.6], ['inner suburbs', 2], ['streets', 2.8], ['closest', 4]]) {
      // The old page's phone view ended round the market. Held anywhere else, the sheet now leaves other streets.
      if (kind.what === 'phone' && stage === 'closest') ({x, y} = last.find(({text}) => text === 'Central Market'));
      once(await step(`${stage}, zooming in`, () => wheel(page, [x, y], by)), stage);
      last = (await step(stage, settled)).at(-1);
      assert.ok(last.length >= 3, `only ${texts(last)} at ${stage}`);
      if (process.env.COUNTS) console.log(kind.what, stage, last.length, texts(last).join());
    }
    assert.ok(page.urls.some(url => url.endsWith('/street-names.bin')));
    assert.ok(last.some(({angle}) => Math.abs(angle) > 0.01), 'names are written along the streets');

    for (const [stage, out] of [['streets', 4], ['suburbs', 4]]) {
      once(await step(`${stage}, zooming out`, () => wheel(page, [x, y], 1 / out)), stage);
      await step(stage, settled);
      const [cx, cy] = [kind.width / 2, kind.height / 3];
      const moves = await step(`${stage}, dragging`, async () => {
        await page.mouse('mousePressed', cx, cy);
        for (let i = 1; i <= 40; i++) {
          await page.mouse('mouseMoved', cx - i * 4, cy + i * 2, {buttons: 1});
          await sleep(16);
        }
        await page.mouse('mouseReleased', cx - 160, cy + 80);
        await twoFrames(page);
      });
      together(moves, stage);
      last = (await step(stage, settled)).at(-1);
    }
  });
}

/** While zooming, a name that goes does not come back within a second. By the page's own clock, as CI can take seconds over a zoom. */
function once(all, stage) {
  const seen = new Map();
  let before = new Set();
  for (const names of all) {
    const now = new Set(names.map(({text}) => text));
    for (const {text, when} of names) {
      const away = when - seen.get(text);
      assert.ok(before.has(text) || !(away < 1000), `${text} flickered at ${stage}, away for ${away} ms`);
      seen.set(text, when);
    }
    before = now;
  }
}

/** While dragging, every name moves just as the map does, and none flickers. */
function together(all, stage) {
  let [dx, dy] = [0, 0]; // how far the map has moved
  let before = [];
  for (const names of all) {
    const moves = names.flatMap(name => before.filter(({text}) => text === name.text).map(was => [name.x - was.x, name.y - was.y, name.text]));
    for (const [x, y, text] of moves) near([x, y], moves[0].slice(0, 2), 0.01, `${text} jumped at ${stage}`);
    if (moves.length) [dx, dy] = [dx + moves[0][0], dy + moves[0][1]];
    before = names;
  }
  once(all, stage);
  assert.ok(Math.abs(dx + 160) < 9 && Math.abs(dy - 80) < 9, `the names came along: ${dx}, ${dy}`);
}

test('with a route, names near its ends stay clear of it and the others go', async () => {
  for (const kind of screens.slice(0, 2)) {
    const page = await stubbed(found(), {...kind, watched: true});
    await settled();
    const {x, y} = (await frames(page)).at(-1).find(({text}) => text === 'Adelaide');
    await wheel(page, [x, y], 7);
    await settled();
    const before = (await frames(page)).at(-1);
    const [a, b] = [[x, y - 60], [x + 120, y + 60]];
    await page.places(a, b);
    await page.until(SAME);
    await sleep(1500); // the route draws itself and the names settle
    await frames(page);
    await page.mouse('mouseMoved', 5, 5, {button: 'none'});
    await page.run("dispatchEvent(new Event('resize'))"); // asks for one more frame
    await sleep(200);
    const [nx, ny] = [-(b[1] - a[1]), b[0] - a[0]].map(v => v / Math.hypot(b[0] - a[0], b[1] - a[1]) * 3);
    const line = [[a[0] + nx, a[1] + ny], [b[0] + nx, b[1] + ny], [b[0] - nx, b[1] - ny], [a[0] - nx, a[1] - ny]];
    const names = (await checkNames(page, kind, 'a route', [line])).at(-1);
    assert.ok(names.length >= 1, 'some names stay');
    for (const name of names.filter(({text}) => !TOWNS.includes(text))) {
      assert.ok([a, b].some(end => Math.hypot(name.x - end[0], name.y - end[1]) < 300), `${name.text} is far from both ends`);
      const was = before.find(({text}) => text === name.text);
      if (was && [a, b].every(end => Math.hypot(was.x - end[0], was.y - end[1]) > 40) && !name.angle && !was.angle) {
        near([name.x, name.y], [was.x, was.y], 0.01, `${name.text} moved off its place`);
      }
    }
  }
});

test('with a route, the main towns stay where they were unless they would touch it', async () => {
  let page = await stubbed(found(), {...screens[0], watched: true});
  await settled();
  const before = (await frames(page)).at(-1);
  const at = Object.fromEntries(before.map(({text, x, y}) => [text, [x, y]]));
  const show = async (a, b) => {
    await page.places(a, b);
    await page.until(SAME);
    await sleep(2200); // the route draws itself, and a name that moved has had its rest
    await frames(page);
    await page.run("dispatchEvent(new Event('resize'))"); // asks for one more frame
    await sleep(200);
    return (await checkNames(page, screens[0], 'a route past towns')).at(-1);
  };
  const [adelaide, barker, salisbury] = [at.Adelaide, at['Mount Barker'], at.Salisbury];
  const names = await show(adelaide, barker);
  assert.deepEqual(names.map(({text}) => text).sort(), TOWNS, 'every town, and nothing else this far out');
  for (const {text, x, y} of names) {
    if (text !== 'Adelaide' && text !== 'Mount Barker') near([x, y], at[text], 0.01, `${text} moved`);
  }
  // Straight through Salisbury, whose name has nowhere to go, from well above it to well below.
  const past = await show([salisbury[0], salisbury[1] - 60], [salisbury[0], salisbury[1] + 60]);
  assert.deepEqual(past.map(({text}) => text).sort(), TOWNS.filter(text => text !== 'Salisbury'));

  // Among the streets too, where Adelaide's own name otherwise gives way to theirs.
  page = await stubbed(found(), {...screens[0], watched: true}); // with no route yet
  const held = adelaide.map(Math.floor); // the wheel turns about a whole pixel
  await wheel(page, held, 40, 16);
  await settled();
  assert.ok(!(await frames(page)).at(-1).some(({text}) => text === 'Adelaide'), 'the streets are named instead');
  const [x, y] = adelaide.map((v, i) => held[i] + (v - held[i]) * 40);
  const beside = await show([x + 150, y - 200], [x + 250, y + 150]);
  const city = beside.find(({text}) => text === 'Adelaide');
  assert.ok(city, `Adelaide is named beside a route in the CBD, not only ${beside.map(({text}) => text)}`);
  near([city.x, city.y], [x, y], 0.1, 'Adelaide is off its place');
  const over = await show([x - 150, y], [x + 150, y]);
  assert.ok(!over.some(({text}) => text === 'Adelaide'), 'but not under one');
});

// ---- The saved example, search, dragged ends and following the drive ----

const example = JSON.parse(readFileSync(join(root, 'web/example.json')));
const inPage = (page, id, what = 'innerText') => page.run(`document.getElementById('${id}').${what}`);
/** The metres driven, from the bar under the road's name, and the page's clock. */
const driven = page => page.run(`new Promise(done => requestAnimationFrame(now =>
  done([document.querySelector('#bar i').style.transform.match(/\\(([^)]+)/)[1] * ${example.smart.meters}, now])))`);
/** Checks that the car goes on while something is done. */
const goesOn = async (page, what, act) => {
  const [from] = await driven(page);
  await act();
  await sleep(150);
  const [to] = await driven(page);
  assert.ok(to > from + 20, `the car went from ${from} m to ${to} m while ${what}`);
};
const pins = page => page.run('({...pins_})');

test('the saved example shows at once without asking the service, and a change of an end asks it', async () => {
  const page = await stubbed(found(), {...screens[0], example: true});
  const text = await page.text();
  for (const wanted of ['Saved example', '32.5 km', SAME, '24.2 km', 'South Eastern Freeway', 'Follow the drive', "How it's tested", 'Code']) {
    assert.ok(text.includes(wanted), `${wanted} is not in ${text}`);
  }
  assert.deepEqual(await page.ends(), ['Victoria Square', 'Mount Barker']);
  assert.equal(page.asked.length, 0);
  await sleep(1200); // the map has flown to it
  assert.ok(!page.urls.some(url => url.endsWith('-names.bin')), 'nor are any road or street names loaded');
  await wheel(page, [900, 200], 2);
  await eventually(() => page.urls.some(url => url.endsWith('/road-names.bin')), 'loaded the names of main roads on zooming in');
  await page.press('swap');
  await page.until(SAME);
  assert.deepEqual(page.asked.map(({algorithm, path}) => [algorithm, path]), [['astar', 'true'], ['dijkstra', 'false']]);
  assert.deepEqual(await page.ends(), ['Mount Barker', 'Victoria Square']);
  assert.ok(!(await page.text()).includes('Saved example'));
  assert.deepEqual(page.problems, []);
});

test('search by keyboard: typos, repeated street names, no match, and what is typed stays here', async () => {
  const page = await stubbed(found());
  const listed = () => page.run("[...document.querySelectorAll('#list:not([hidden]) li')].map(li => [...li.children].map(e => e.innerText))");
  const search = async text => {
    await page.run("document.getElementById('from').focus(); document.getElementById('from').select()");
    await page.type(text);
    await sleep(150);
  };
  assert.ok(!page.urls.some(url => url.endsWith('street-names.bin')), 'the street names wait');
  await search('Glenlg'); // a letter short
  await eventually(() => page.urls.some(url => url.endsWith('street-names.bin')), 'loaded the street names');
  await sleep(300);
  assert.equal((await listed())[0][0], 'Glenelg');
  await search('zzqx');
  assert.match(await page.text(), /No match\..*House numbers, most shops and some small streets are not included\./);
  assert.deepEqual(await listed(), []);
  await search('High Street');
  const same = (await listed()).filter(([name]) => name === 'High Street').map(([, about]) => about);
  assert.ok(same.length > 1 && new Set(same).size === same.length && same.every(about => /near \S/.test(about)), `each beside its suburb: ${same}`);

  await search('Victoria Square');
  const chosen = () => page.run("document.querySelector('#list [aria-selected=true]').id + document.activeElement.getAttribute('aria-activedescendant')");
  await page.key('ArrowDown');
  assert.equal(await chosen(), 'option1option1');
  await page.key('ArrowUp');
  assert.equal(await chosen(), 'option0option0');
  await page.key('Enter');
  assert.equal(await page.run('document.activeElement.id'), 'to', 'on to the other end');
  await page.type('Mount Barker');
  await sleep(150);
  await page.key('Enter');
  await page.until(SAME);
  assert.deepEqual(await page.ends(), ['Victoria Square', 'Mount Barker']);
  assert.equal(page.asked.length, 2);

  await search('Willunga');
  await page.key('Escape');
  assert.deepEqual(await page.ends(), ['Victoria Square', 'Mount Barker'], 'Escape changes nothing');
  assert.deepEqual(await listed(), []);
  assert.equal(page.asked.length, 2);
  assert.ok(page.asked.every(form => Object.keys(form).join() === 'from,to,algorithm,path'));
  assert.ok(!page.urls.some(url => /glenlg|zzqx|high|willunga/i.test(url)), 'what was typed was sent nowhere');
});

test('a dragged end asks once, on release', async () => {
  for (const touch of [false, true]) {
    const page = await stubbed(found(), {example: true, touch, watched: true});
    await still(page, 'pins_.end', 'the pin');
    const {end: [x, y]} = await pins(page);
    const [start, move, over] = touch ? ['touchStart', 'touchMove', 'touchEnd'] : ['mousePressed', 'mouseMoved', 'mouseReleased'];
    const at = (type, px, py) => (touch ? page.fingers(type, ...(type === over ? [] : [[px, py]])) : page.mouse(type, px, py, {buttons: 1}));
    await at(start, x + 3, y + 3);
    for (let i = 1; i <= 10; i++) {
      await at(move, x - 9 * i, y - 6 * i);
      await sleep(30);
    }
    await twoFrames(page);
    near((await pins(page)).end, [x - 90, y - 60], 1, 'it stays with the pointer');
    assert.equal(page.asked.length, 0, 'nothing is asked during the drag');
    await at(over, x - 90, y - 60);
    await page.until(SAME);
    await sleep(300);
    assert.deepEqual(page.asked.map(({algorithm}) => algorithm), ['astar', 'dijkstra']);
    near(point(page.asked[0].from), example.smart.path[0], 1e-5, 'the other end stays');
    assert.ok(Math.abs(point(page.asked[0].to)[0] - example.smart.path.at(-1)[0]) > 0.01, 'this one moved');
  }
});

test('following: start, every speed, pause, resume and stop, with the distance left and no minutes', async () => {
  const page = await stubbed(found(), {example: true, watched: true});
  await page.press('follow');
  await sleep(300);
  for (const speed of [4, 2, 1, 0.5, 0.25, 0.1]) {
    await page.press('speed');
    await page.run(`document.querySelector('#speeds [value="${speed}"]').click()`);
    assert.equal(await inPage(page, 'speed'), `${speed}x`);
    const [[from, begun], , [to, ended]] = [await driven(page), await sleep(600), await driven(page)];
    const rate = (to - from) / (ended - begun) * 1000 / 300;
    assert.ok(rate > speed * 0.7 && rate < speed * 1.2, `${speed}x went at ${rate}x`);
  }
  assert.match(await inPage(page, 'left'), /^\d+\.\d km to go$/);
  assert.ok(!/min/.test(await inPage(page, 'drive')), 'no minutes');
  assert.match(await inPage(page, 'road'), /Street|Road|Terrace|Square/);
  await page.press('pause');
  assert.equal(await inPage(page, 'pause', "getAttribute('aria-label')"), 'Play');
  const [[was], , [still]] = [await driven(page), await sleep(400), await driven(page)];
  assert.equal(still, was, 'paused');
  await page.press('pause');
  await goesOn(page, 'resumed', () => sleep(1500));
  await page.press('stop');
  assert.equal(await page.run("document.body.classList.contains('driving')"), false);
  await page.until('Follow the drive');
  assert.equal(page.asked.length, 0);
  assert.deepEqual(page.problems, []);
});

test('following: the car drives on while the map is zoomed, dragged and shown whole', async () => {
  for (const kind of screens.slice(0, 2)) {
    const page = await stubbed(found(), {...kind, example: true, watched: true});
    const middle = async what => {
      await still(page, 'pins_.car && Math.round(pins_.car[0] * 10)', 'the car, across the screen,');
      near([(await pins(page)).car[0]], [kind.width / 2], 3, what);
    };
    const says = () => inPage(page, 'view');
    await page.press('follow');
    await sleep(2000);
    await middle('the car is in the middle');
    await goesOn(page, 'turning the wheel', () => wheel(page, [300, 300], 0.7));
    await sleep(500);
    await middle('and stays there after the wheel');
    await goesOn(page, 'pressing the zoom buttons', async () => {
      await page.press('out');
      await page.press('in');
    });
    if (kind.touch) {
      await goesOn(page, 'pinching', async () => {
        await page.fingers('touchStart', [100, 300], [200, 300]);
        for (let i = 1; i <= 8; i++) await page.fingers('touchMove', [100 - i * 5, 300], [200 + i * 5, 300]);
        await page.fingers('touchEnd');
      });
    }
    await sleep(500);
    await middle('and after the buttons');
    assert.equal(await says(), 'See the whole route', 'zooming does not let go of the car');

    await goesOn(page, 'dragging the map', () => page.drag([200, 200], [320, 260]));
    assert.equal(await says(), 'Back to the car');
    const {end: was} = await pins(page);
    await goesOn(page, 'dragging it more', () => page.drag([200, 200], [320, 260]));
    near((await pins(page)).end, [was[0] + 120, was[1] + 60], 0.1, 'the map goes with the pointer, not the car');
    await goesOn(page, 'going back to the car', async () => {
      await page.press('view');
      await sleep(2000);
    });
    await middle('back at the car');
    assert.equal(await says(), 'See the whole route');

    await goesOn(page, 'the whole route shows', async () => {
      await page.press('view');
      await sleep(1100);
    });
    await still(page, 'pins_.end', 'the map');
    const {done, route, car} = await drawn(page);
    const [start, end] = [done[0], route.at(-1)];
    for (const [x, y] of [start, end, car]) assert.ok(x > 0 && x < kind.width && y > 0 && y < kind.height, `all in view: ${[start, end, car]}`);
    near([Math.atan2(end[1] - start[1], end[0] - start[0])], [Math.atan2(0.138, 0.2582 * 0.8199)], 0.02, 'north is up');
  }
});

test('the speed menu works by mouse, touch and keyboard, and Escape closes it without ending the drive', async () => {
  for (const touch of [false, true]) {
    const page = await stubbed(found(), {example: true, touch});
    const press = async pick => {
      const [x, y] = await page.run(`(({left, top, width, height}) => [left + width / 2, top + height / 2])(document.querySelector('${pick}').getBoundingClientRect())`);
      await (touch ? page.tap(x, y) : page.click(x, y));
      await sleep(100);
    };
    const open = async () => !await inPage(page, 'speeds', 'hidden');
    const driving = () => page.run("document.body.classList.contains('driving')");
    await press('#follow');
    await sleep(300);
    await press('#speed');
    assert.ok(await open());
    await press('#speeds [value="0.5"]');
    assert.deepEqual([await open(), await inPage(page, 'speed')], [false, '0.5x']);
    await press('#speed');
    await press('#map');
    assert.ok(!await open(), 'a press elsewhere closes it');
    if (touch) continue;
    await page.run("document.getElementById('speed').focus()");
    await page.key('Enter');
    assert.ok(await open());
    await page.key('ArrowUp');
    await page.key('Enter');
    assert.deepEqual([await open(), await inPage(page, 'speed')], [false, '1x']);
    await page.key('Enter');
    await page.key('Escape');
    assert.deepEqual([await open(), await driving()], [false, true]);
    await page.key('Escape');
    assert.equal(await driving(), false);
  }
});

/** What was drawn last: the pins, the car and each part of the route. */
const drawn = async page => {
  await page.run(`window.lines_ = {}; window.ROUTE_ = {'#e0350f': 'route', '#ff6a47': 'route', '#a7aea9': 'done', '#5b6560': 'done'};
    dispatchEvent(new Event('resize')); new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => done())))`);
  return page.run('({...pins_, ...structuredClone(lines_)})');
};

/** The angle the map is turned by, once every place on the drawn route is within a pixel of the service's, and the other way about.
 *  The two ends, drawn as pins, say how the map lies. */
async function drawnRight(page) {
  const {start, end, done = [], route} = await drawn(page);
  const flat = example.smart.path.map(([lat, lon]) => [lon * Math.cos(34.93 * Math.PI / 180), -lat]);
  const [first, last] = [flat[0], flat.at(-1)];
  const [ux, uy, vx, vy] = [last[0] - first[0], last[1] - first[1], end[0] - start[0], end[1] - start[1]];
  const long = ux * ux + uy * uy;
  const [re, im] = [(vx * ux + vy * uy) / long, (vy * ux - vx * uy) / long];
  const wanted = flat.map(([x, y]) => [start[0] + re * (x - first[0]) - im * (y - first[1]), start[1] + im * (x - first[0]) + re * (y - first[1])]);
  const line = [...done, ...route];
  const off = ([x, y], other) => Math.min(...other.slice(1).map(([bx, by], i) => {
    const [ax, ay] = other[i];
    const part = Math.max(0, Math.min(1, ((x - ax) * (bx - ax) + (y - ay) * (by - ay)) / ((bx - ax) ** 2 + (by - ay) ** 2 || 1)));
    return Math.hypot(x - ax - part * (bx - ax), y - ay - part * (by - ay));
  }));
  const [strays, missed] = [Math.max(...line.map(each => off(each, wanted))), Math.max(...wanted.map(each => off(each, line)))];
  assert.ok(line.length > 20 && strays < 1 && missed < 1, `${line.length} places, ${strays} and ${missed} pixels off`);
  return Math.atan2(im, re);
}

test("the route drawn is the service's, with north up and with the map turned", async () => {
  const page = await stubbed(found(), {example: true, watched: true});
  await sleep(1200);
  near([await drawnRight(page)], [0], 0.001, 'north is up');
  await page.press('follow');
  await sleep(4000);
  await page.press('pause');
  await sleep(500);
  const turn = await drawnRight(page);
  assert.ok(Math.abs(turn) > 0.3, `the map is turned: ${turn}`);
});

test('with reduced motion the map and the panel jump, and north stays up', async () => {
  const page = await stubbed(found(), {example: true, watched: true, calm: true, width: 390, height: 844, touch: true});
  near([await drawnRight(page)], [0], 0.001, 'north is up');
  await page.press('follow');
  await page.run('new Promise(done => requestAnimationFrame(() => requestAnimationFrame(done)))');
  near([(await pins(page)).car[0]], [195], 1, 'at the car at once');
  await sleep(2500);
  near([await drawnRight(page)], [0], 0.001, 'north is still up');
  const moving = await page.run(`[...document.querySelectorAll('*')].filter(e => getComputedStyle(e).transitionDuration.split(', ').some(t => parseFloat(t) > 0.01)).map(e => e.id || e.tagName)`);
  assert.deepEqual(moving, [], 'nothing glides');
});

test('day by default and night when asked, with text that is easy to read in both', async () => {
  for (const dark of [false, true]) {
    const page = await stubbed(found(), {example: true, dark});
    await twoFrames(page);
    const painted = await page.run("[...document.getElementById('map').getContext('2d').getImageData(1150, 780, 1, 1).data]");
    assert.equal(painted[0] < 128, dark, `the map is ${painted}`);
    const check = async stage => {
      const texts = await page.run(`(() => {
        const rgba = text => { const [r, g, b, a = 1] = text.match(/[\\d.]+/g).map(Number); return [r, g, b, a]; };
        const over = ([r, g, b, a], under) => [r, g, b].map((v, i) => v * a + under[i] * (1 - a));
        const seen = [...document.querySelectorAll('body *')].filter(e => e.checkVisibility({visibilityProperty: true}) && !e.closest('.unseen, svg')
          && (e.tagName === 'INPUT' || [...e.childNodes].some(n => n.nodeType === 3 && n.data.trim())));
        return seen.flatMap(e => ${JSON.stringify(dark ? [[22, 26, 25], [15, 45, 56], [29, 51, 36]] : [[243, 244, 240], [181, 218, 230], [203, 228, 190]])}.map(map => {
          const backs = [];
          for (let up = e; up; up = up.parentElement) if (up.tagName !== 'BODY' && up.tagName !== 'HTML') backs.unshift(rgba(getComputedStyle(up).backgroundColor));
          const hint = e.tagName === 'INPUT' && !e.value;
          return [e.id || e.innerText || e.tagName, rgba(getComputedStyle(e, hint ? '::placeholder' : null).color), backs.reduce((under, back) => over(back, under), map)];
        }));
      })()`);
      const hex = rgb => `#${rgb.slice(0, 3).map(v => Math.round(v).toString(16).padStart(2, '0')).join('')}`;
      assert.ok(texts.length > 15, `only ${texts.length} texts`);
      for (const [what, ink, back] of texts) assert.ok(contrast(hex(ink), hex(back)) >= 4.5, `${what} is faint ${stage}, ${dark ? 'night' : 'day'}: ${hex(ink)} on ${hex(back)}`);
    };
    await check('with a route');
    await page.press('follow');
    await page.press('speed');
    await sleep(400);
    await check('while following');
    await page.press('stop');
    await page.run("document.getElementById('from').focus()");
    await page.type('High Street');
    await eventually(() => page.urls.some(url => url.endsWith('street-names.bin')), 'loaded the street names');
    await sleep(500);
    await check('while searching');
  }
});

for (const width of [360, 390, 700, 1440]) {
  test(`nothing scrolls sideways or is cut off at ${width} wide`, async () => {
    const page = await stubbed(found(), {example: true, width, height: 800, touch: width < 1000});
    const check = async stage => {
      await page.run('Promise.allSettled(document.getAnimations().map(each => each.finished)).then(() => 0)'); // the panel may be on its way out
      const wrong = await page.run(`[...document.querySelectorAll('body, body *')].filter(e => e.checkVisibility({visibilityProperty: true}) && !e.closest('svg, .unseen'))
        .filter(e => { const {left, right} = e.getBoundingClientRect(); return left < -0.5 || right > innerWidth + 0.5 || e.scrollWidth > e.clientWidth + 1 && /auto|scroll/.test(getComputedStyle(e).overflowX); })
        .map(e => e.id || e.tagName)`);
      assert.deepEqual(wrong, [], `${stage} at ${width}`);
      assert.equal(await page.run('document.documentElement.scrollWidth'), width, stage);
      const links = await page.run("[...document.querySelectorAll('footer')].map(e => e.getBoundingClientRect().height > 0)");
      assert.deepEqual(links, [true], 'the map credit shows');
    };
    await check('with a route');
    await page.press('grip');
    await sleep(400);
    await check('with the panel open');
    await page.press('follow');
    await page.press('speed');
    await sleep(400);
    await check('while following');
    await page.press('stop');
    await page.run("document.getElementById('from').focus()");
    await page.type('High Street');
    await sleep(800);
    await check('while searching');
  });
}

test('the sheet on a phone opens and folds by dragging, and its links can be reached', async () => {
  const page = await stubbed(found(), {example: true, width: 390, height: 844, touch: true});
  const grip = () => page.run("(({left, top, width, height}) => [left + width / 2, top + height / 2])(document.getElementById('grip').getBoundingClientRect())");
  const open = () => inPage(page, 'grip', "getAttribute('aria-expanded')");
  await sleep(500);
  assert.equal(await open(), 'false');
  let [x, y] = await grip();
  await page.drag([x, y], [x, y - 250]);
  await sleep(600);
  assert.equal(await open(), 'true');
  await page.run("document.querySelector('nav a').scrollIntoView()");
  const reached = await page.run("[...document.querySelectorAll('nav a')].map(a => { const {left, top, width, height} = a.getBoundingClientRect(); return document.elementFromPoint(left + width / 2, top + height / 2) === a; })");
  assert.deepEqual(reached, [true, true, true]);
  await page.run("document.getElementById('panel').scrollTop = 0");
  [x, y] = await grip();
  await page.drag([x, y], [x, y + 250]);
  await sleep(600);
  assert.equal(await open(), 'false');
});

test('the cross shows only once the arrow keys have moved the map', async () => {
  const page = await stubbed(found());
  const cross = () => page.run("getComputedStyle(document.getElementById('aim')).display !== 'none'");
  const field = async (id, text) => {
    await page.run(`document.getElementById('${id}').focus()`);
    await page.type(text);
    await sleep(600);
    await page.key('Enter');
  };
  await field('from', 'Glenelg');
  await field('to', 'Salisbury');
  await page.until(SAME);
  assert.deepEqual([await page.run('document.activeElement.id'), await cross()], ['map', false], 'not after choosing with Enter');
  for (const [what, act] of [['the mouse', () => page.click(5, 5)], ['the wheel', () => wheel(page, [700, 400], 1.1, 1)],
    ['the search', () => page.run("document.getElementById('from').focus()")]]) {
    await page.run("document.getElementById('map').focus()");
    await page.key('ArrowLeft');
    assert.ok(await cross(), `before ${what}`);
    await act();
    assert.ok(!await cross(), `not after ${what}`);
  }
});
