// Asks a running service for the 20 golden routes, one a second to stay inside its limits, and checks that a page on
// another site is refused. Ends with status 1 if anything is wrong.
// node scripts/check_service.mjs http://127.0.0.1:8080 https://agrim1305.github.io
import {readFileSync} from 'node:fs';
import {setTimeout as sleep} from 'node:timers/promises';

const [service, page] = process.argv.slice(2);
const {routes} = JSON.parse(readFileSync(new URL('../golden/adelaide.json', import.meta.url)));
const ask = async (origin, {from, to}) => {
  const reply = await fetch(`${service}/route`, {method: 'POST', headers: {Origin: origin},
    body: new URLSearchParams({from, to}), signal: AbortSignal.timeout(60000)}); // the first may wait for it to start
  const text = await reply.text();
  let json = {};
  try { json = JSON.parse(text); } catch { /* not from our service: the status says enough */ }
  return {status: reply.status, allowed: reply.headers.get('Access-Control-Allow-Origin'), json};
};

let wrong = 0;
const check = (right, what) => {
  if (!right) wrong++;
  console.log(`${right ? 'ok   ' : 'WRONG'} ${what}`);
};
try {
  if (routes.length !== 20) throw new Error(`golden/adelaide.json has ${routes.length} routes, not 20`);
  for (const route of routes) {
    const {status, json, allowed} = await ask(page, route);
    const wanted = Math.round(route.expectedSeconds * 1000); // to the millisecond: it is the same graph
    check(status === 200 && json.millis === wanted && allowed === page,
      `${route.name}: status ${status}, ${json.millis} ms of driving, expected ${wanted}`);
    await sleep(1000);
  }
  const {status, json, allowed} = await ask('https://example.com', routes[0]);
  check(status === 403 && json.error?.code === 'wrong_origin' && allowed !== 'https://example.com' && allowed !== '*',
    `a page on another site: status ${status}, expected 403`);
} catch (problem) {
  check(false, `no answer: ${problem.message}${problem.cause ? ` (${problem.cause.message})` : ''}`);
}
console.log(wrong ? `${wrong} wrong` : 'All right: 20 golden routes and one refusal');
process.exitCode = wrong ? 1 : 0;
