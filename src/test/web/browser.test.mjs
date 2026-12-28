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
    program.kill();
    await ended;
    program.stderr.destroy(); // Chrome may have started its updater, which would hold this open and keep us here
    rmSync(profile, {recursive: true, force: true, maxRetries: 5, retryDelay: 200});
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

/** Serves web/ with the service's address changed, and gives the page's origin. */
async function site(service) {
  const port = await listen(createServer((request, reply) => {
    const file = join(root, 'web', request.url === '/' ? 'index.html' : request.url);
    if (!existsSync(file)) return reply.writeHead(404).end();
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
async function open(url, {width = 1200, height = 800, touch = false} = {}) {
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
    await send('Input.dispatchKeyEvent', {type: 'keyDown', key, code: key, text, windowsVirtualKeyCode: {Enter: 13, Tab: 9, ' ': 32}[key], ...more});
    await send('Input.dispatchKeyEvent', {type: 'keyUp', key, code: key, ...more});
  };
  page.fingers = (type, ...points) => send('Input.dispatchTouchEvent', {type, touchPoints: points.map(([x, y], i) => ({x, y, id: i}))});
  page.tap = async (x, y) => {
    await page.fingers('touchStart', [x, y]);
    await page.fingers('touchEnd');
  };
  /** The places [latitude, longitude] at two spots on the screen, found by asking for a route between them. */
  page.places = async (a, b, pick = touch ? page.tap : page.click) => {
    await page.run("document.getElementById('again').hidden || document.getElementById('again').click()");
    const before = page.asked.length;
    await pick(...a);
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
  await send('Page.enable');
  await send('Page.navigate', {url});
  await page.until('Pick a start');
  await eventually(() => page.urls.some(each => each.endsWith('/names.json')), 'loaded the names');
  await sleep(300); // for the last of the map to arrive and be drawn
  return page;
}

const eventually = async (check, what) => {
  for (const deadline = performance.now() + 8000; !check(); await sleep(20)) {
    assert.ok(performance.now() < deadline, `never ${what}`);
  }
};
const near = (actual, wanted, within, what) => actual.forEach((value, i) => assert.ok(Math.abs(value - wanted[i]) <= within,
  `${what}: ${actual} is not ${wanted}`));
const stubbed = async (answer, options) => {
  const port = await listen(standIn(answer));
  return open(await site(() => `http://127.0.0.1:${port}`), options);
};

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
  const [[top, left], [bottom, right]] = await page.places([500, 200], [700, 600]);
  await page.until('No road near that point. Try closer to a street.');
  const spot = (lat, lon) => [500 + (lon - left) / (right - left) * 200, 200 + (lat - top) / (bottom - top) * 400];
  const city = spot(-34.92, 138.6);
  for (let i = 0; i < 4; i++) await page.mouse('mouseWheel', ...city, {deltaX: 0, deltaY: -400, button: 'none'});
  const [from, to] = await page.places(city, [city[0], city[1] + 60]);
  near(from, [-34.92, 138.6], 0.002, 'zooming keeps the place under the mouse where it is');
  assert.ok(from[0] - to[0] < 0.02, 'zoomed in');
  const text = await page.until('Both find the same fastest time.');
  assert.match(text, /\d+ min \d+\.\d km/);
  assert.match(text, /Ignores traffic, traffic lights and turn delays, so real trips take longer\./);
  assert.deepEqual(page.asked.slice(-2).map(({algorithm, path}) => [algorithm, path]), [['astar', 'true'], ['dijkstra', 'false']]);
  assert.ok(page.urls.every(url => url.startsWith(origin) || url === `${address}/route`), `${page.urls}`);
  assert.equal(await page.run('document.cookie + localStorage.length + sessionStorage.length'), '00');
  assert.equal(await page.run("document.fonts.check('16px Hand') && [...document.fonts].every(f => f.status === 'loaded')"), true);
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
  await page.run("document.getElementById('again').click()");
  await page.click(20, 300); // the sea
  await page.until('That is outside the map. Pick a point in Greater Adelaide.');
});

test('says "same fastest time" only when it is, and keeps the route if the comparison fails', async () => {
  let second = found({millis: 1352001});
  const page = await stubbed(form => (form.algorithm === 'astar' ? found()(form) : second(form)));
  await page.places([600, 300], [700, 400]);
  assert.ok(!(await page.until('checked 50,886.')).includes('same'));
  second = refuse(429, 'visitor_limit');
  await page.places([600, 300], [700, 400]);
  await page.until('checked 9,468 junctions.');
  await sleep(200);
  assert.ok(!/50,886|a lot of routes/.test(await page.text()));
});

test('the example works by keyboard alone', async () => {
  const page = await stubbed(found());
  const focused = () => page.run('document.activeElement.id');
  for (let i = 0; i < 6 && await focused() !== 'example'; i++) await page.key('Tab');
  assert.equal(await focused(), 'example');
  await page.key('Enter');
  const text = await page.until('Both find the same fastest time.');
  assert.match(text, /23 min 32\.5 km/);
  near([...point(page.asked[0].from), ...point(page.asked[0].to)], [-34.92852, 138.6007, -35.06661, 138.85882], 1e-5, 'the example');
  assert.equal(await focused(), 'again', 'the focus is not lost with the button');
  await page.key('Enter');
  await page.until('Try an example');
  assert.equal(await focused(), 'map');
});

test('arrows, + and - and Enter work the map', async () => {
  const page = await stubbed(refuse(404, 'no_route'));
  const [middle, east] = await page.places([600, 400], [700, 400]);
  const pixel = (east[1] - middle[1]) / 100;
  const press = async (...keys) => { // then pick the middle twice, which is what Enter does
    await page.run("document.getElementById('again').click()"); // this also moves the focus to the map
    assert.equal(await page.run('document.activeElement.id'), 'map');
    const before = page.asked.length;
    for (const key of [...keys, 'Enter', 'Enter']) await page.key(key);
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
  await page.run("document.getElementById('again').click()");
  await page.mouse('mousePressed', 600, 300);
  for (const x of [620, 660, 700]) await page.mouse('mouseMoved', x, 300 + (x - 600) / 2, {buttons: 1});
  await page.mouse('mouseReleased', 700, 350);
  assert.match(await page.text(), /Pick a start/);
  const pixel = (before[1][1] - before[0][1]) / 100;
  near([(await page.places([700, 350], [600, 300]))[0][1]], [before[0][1]], 7 * pixel, 'the place came along');
});

test('two fingers zoom and move the map, and a tap picks', async () => {
  const page = await stubbed(refuse(404, 'no_route'), {width: 390, height: 844, touch: true});
  const [a, b] = [[150, 250], [250, 350]];
  const before = await page.places(a, b);
  const apart = ([p, q]) => q[1] - p[1];
  const middle = ([p, q]) => [(p[0] + q[0]) / 2, (p[1] + q[1]) / 2];
  const pinch = async (from, to) => {
    await page.run("document.getElementById('again').click()");
    await page.fingers('touchStart', ...from);
    for (let i = 1; i <= 8; i++) {
      await page.fingers('touchMove', ...from.map(([x, y], f) => [x + (to[f][0] - x) * i / 8, y + (to[f][1] - y) * i / 8]));
    }
    await page.fingers('touchEnd');
    assert.match(await page.text(), /Pick a start/, 'a pinch picks nothing');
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
  await page.until('Both find the same fastest time.');
});

test('gives up on a server that never answers, and leaves the map working', async () => {
  const silent = createServer(() => {}); // takes the request and says nothing
  const port = await listen(silent);
  const page = await open(await site(() => `http://127.0.0.1:${port}`));
  await page.places([600, 300], [700, 400]);
  await page.until('Starting the server…');
  await page.until('The route server is not answering. The map still works; try again later.', 32000);
  await page.run("document.getElementById('again').click()");
  await page.until('Pick a start on the map.');
});
