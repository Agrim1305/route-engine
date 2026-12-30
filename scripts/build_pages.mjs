// Copies web/ to target/pages with the live service's address in place of the local one.
// node scripts/build_pages.mjs https://route-engine-example.a.run.app
import {cpSync, readFileSync, rmSync, writeFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';

const LOCAL = 'http://127.0.0.1:8080';
const places = [`connect-src 'self' ${LOCAL};`, `<meta name="route-service" content="${LOCAL}">`];
const service = process.argv[2] ?? '';
const fail = problem => { console.error(problem); process.exit(1); };
if (!/^(https:\/\/[a-z0-9-]+(\.[a-z0-9-]+)+|http:\/\/127\.0\.0\.1:\d+)$/.test(service)) { // it goes into the page as it is
  fail(`The service's address must be like https://example.a.run.app, with nothing after it, not "${service}"`);
}
const from = fileURLToPath(new URL('../web', import.meta.url));
const to = fileURLToPath(new URL('../target/pages', import.meta.url));
let page = readFileSync(`${from}/index.html`, 'utf8');
if (page.split(LOCAL).length !== 3 || !places.every(place => page.includes(place))) {
  fail(`web/index.html must have ${LOCAL} exactly twice: in the content security policy and in the route-service tag`);
}
page = page.replaceAll(LOCAL, service);
rmSync(to, {recursive: true, force: true});
cpSync(from, to, {recursive: true});
writeFileSync(`${to}/index.html`, page);
console.log(`target/pages is ready and asks ${service} for routes`);
