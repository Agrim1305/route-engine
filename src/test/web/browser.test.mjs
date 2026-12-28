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
async function open(url, {width = 1200, height = 800, touch = false, watched = false} = {}) {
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
  if (watched) await send('Page.addScriptToEvaluateOnNewDocument', {source: `(${watchNames})()`});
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
  assert.match(text, /Ignores traffic, traffic lights and turn bans, so real trips take longer and some turns may not be allowed\./);
  assert.deepEqual(page.asked.slice(-2).map(({algorithm, path}) => [algorithm, path]), [['astar', 'true'], ['dijkstra', 'false']]);
  assert.ok(page.urls.every(url => url.startsWith(origin) || url === `${address}/route`), `${page.urls}`);
  assert.equal(await page.run('document.cookie + localStorage.length + sessionStorage.length'), '00');
  assert.equal(await page.run("document.fonts.check('16px Inter') && [...document.fonts].every(f => f.status === 'loaded')"), true);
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
    window.frames_.at(-1).push({text, x: e / devicePixelRatio, y: f / devicePixelRatio, angle: Math.atan2(b, a),
      width: this.measureText(text).width, size: parseFloat(this.font.match(/([\d.]+)px/)[1]), ink: this.fillStyle, solid: this.globalAlpha});
    return fillText.call(this, text, ...at);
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
/** WCAG's contrast between a name's colour, #rrggbb, and the dark edge drawn round it. */
const contrast = (ink, edge = '#0a0f1c') => {
  const light = colour => [1, 3, 5].map(i => parseInt(colour.slice(i, i + 2), 16) / 255)
    .map(v => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4)).reduce((sum, v, i) => sum + v * [0.2126, 0.7152, 0.0722][i], 0);
  return (light(ink) + 0.05) / (light(edge) + 0.05);
};

const screens = [{what: 'computer', width: 1440, height: 900, touch: false, most: 25, least: 14},
  {what: 'phone', width: 390, height: 844, touch: true, most: 12, least: 13},
  {what: 'phone on its side', width: 844, height: 390, touch: true, most: 12, least: 13}];
const TOWNS = ['Adelaide', 'Gawler', 'Glenelg', 'Morphett Vale', 'Mount Barker', 'Salisbury', 'Strathalbyn', 'Willunga'];
const frames = page => page.run('frames_.splice(0, frames_.length - 1).concat([structuredClone(frames_.at(-1))])');

/** Checks every frame since the last check, and gives the names in the newest. */
async function checkNames(page, {what, most, least}, stage, route = []) {
  const panels = await page.run(`[...document.querySelectorAll('.card, .buttons button, footer')].map(e => e.getBoundingClientRect())
    .map(({left, top, right, bottom}) => [[left, top], [right, top], [right, bottom], [left, bottom]])`);
  const all = await frames(page);
  for (const names of all) {
    const at = `${what}, ${stage}: ${names.map(({text}) => text)}`;
    assert.ok(names.length <= most, `${names.length} names on a ${at}`);
    const shapes = names.map(corners);
    names.forEach(({text, size, ink}, i) => {
      assert.ok(size >= least, `${text} is ${size} px on a ${at}`);
      assert.ok(contrast(ink) >= 7, `${text} is faint on a ${at}`);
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

test('names', {concurrency: true}, async t => {
  await Promise.all(screens.map(kind => t.test(`names on a ${kind.what} are few, readable and clear at every zoom, and do not flicker`, async () => {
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

    const {x, y} = last.find(({text}) => text === 'Adelaide');
    for (const [stage, by] of [['main suburbs', 2.5], ['suburbs', 2.6], ['inner suburbs', 2], ['streets', 2.8], ['closest', 4]]) {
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
      });
      together(moves, stage);
      last = (await step(stage, settled)).at(-1);
    }
  })));
});

/** While zooming, a name that goes does not come back. */
function once(all, stage) {
  const gone = new Set();
  let before = [];
  for (const names of all) {
    const now = names.map(({text}) => text);
    for (const text of now) assert.ok(!gone.has(text), `${text} flickered at ${stage}`);
    for (const text of before) if (!now.includes(text)) gone.add(text);
    before = now;
  }
}

/** While dragging, every name moves just as the map does, and none goes and comes back in the same place. */
function together(all, stage) {
  const gone = new Set();
  let [dx, dy] = [0, 0]; // how far the map has moved
  const key = ({text, x, y}) => `${text} ${Math.round((x - dx) / 4)} ${Math.round((y - dy) / 4)}`;
  let before = [];
  for (const names of all) {
    const moves = names.flatMap(name => before.filter(({text}) => text === name.text).map(was => [name.x - was.x, name.y - was.y, name.text]));
    for (const [x, y, text] of moves) near([x, y], moves[0].slice(0, 2), 0.01, `${text} jumped at ${stage}`);
    const were = before.map(name => [name.text, key(name)]);
    if (moves.length) [dx, dy] = [dx + moves[0][0], dy + moves[0][1]];
    const now = new Set(names.map(key));
    for (const each of now) assert.ok(!gone.has(each), `${each} flickered at ${stage}`);
    for (const [text, each] of were) if (!names.some(name => name.text === text)) gone.add(each);
    before = names;
  }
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
    await page.until('Both find the same fastest time.');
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
  const page = await stubbed(found(), {...screens[0], watched: true});
  await settled();
  const before = (await frames(page)).at(-1);
  const at = Object.fromEntries(before.map(({text, x, y}) => [text, [x, y]]));
  const show = async (a, b) => {
    await page.places(a, b);
    await page.until('Both find the same fastest time.');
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
  await page.run("document.getElementById('again').click()");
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
