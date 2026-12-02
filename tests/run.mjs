#!/usr/bin/env node
/* PocketKeys regression runner — no npm dependencies (Node >= 22 for the built-in WebSocket).
   Serves the app folder, opens it in headless Chrome at the phone's landscape size (891x411),
   injects tests/selftest.js and prints the results.

   Usage:
     node tests/run.mjs                      # test ./index.html
     node tests/run.mjs --html path.html     # test another build (e.g. the v2.4 baseline) for before/after numbers
     node tests/run.mjs --json out.json      # also write the raw results
   Exit code 0 = all passed. Real-device checks (USB MIDI, haptics, speaker sound) are NOT covered here. */
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const args = process.argv.slice(2), arg = k => { const i = args.indexOf(k); return i >= 0 ? args[i + 1] : null; };
const HTML = path.resolve(arg('--html') || path.join(ROOT, 'index.html'));
const CHROME = process.env.CHROME || ['/Applications/Google Chrome.app/Contents/MacOS/Google Chrome', '/usr/bin/google-chrome', '/usr/bin/chromium', 'C:/Program Files/Google/Chrome/Application/chrome.exe'].find(p => fs.existsSync(p));
if (!CHROME) { console.error('Chrome not found; set CHROME=/path/to/chrome'); process.exit(2); }

const TYPES = { '.html':'text/html', '.json':'application/json', '.mp3':'audio/mpeg', '.woff2':'font/woff2', '.js':'text/javascript' };
const server = http.createServer((req, res) => {
  const u = decodeURIComponent(req.url.split('?')[0]);
  const f = u === '/' ? HTML : path.join(ROOT, path.normalize(u).replace(/^([/\\])+/, ''));
  if (!f.startsWith(ROOT) && f !== HTML) { res.writeHead(403); return res.end(); }
  fs.readFile(f, (e, b) => { if (e) { res.writeHead(404); return res.end(); } res.writeHead(200, { 'Content-Type':TYPES[path.extname(f)] || 'application/octet-stream', 'Cache-Control':'no-store' }); res.end(b); });
});
await new Promise(r => server.listen(0, '127.0.0.1', r));
const url = `http://127.0.0.1:${server.address().port}/`;

const prof = fs.mkdtempSync(path.join(os.tmpdir(), 'pk-test-'));
const port = 9300 + Math.floor(Math.random() * 500);
const chrome = spawn(CHROME, ['--headless=new', `--remote-debugging-port=${port}`, `--user-data-dir=${prof}`, '--autoplay-policy=no-user-gesture-required',
  '--no-first-run', '--no-default-browser-check', '--window-size=891,411', 'about:blank'], { stdio:'ignore' });
const cleanup = () => { try { chrome.kill(); } catch (e) {} server.close(); try { fs.rmSync(prof, { recursive:true, force:true }); } catch (e) {} };

let target;
for (let i = 0; i < 80 && !target; i++) { await new Promise(r => setTimeout(r, 150)); try { target = (await (await fetch(`http://127.0.0.1:${port}/json/list`)).json()).find(t => t.type === 'page'); } catch (e) {} }
if (!target) { console.error('could not reach Chrome DevTools'); cleanup(); process.exit(2); }

const sock = new WebSocket(target.webSocketDebuggerUrl); let id = 0; const pending = new Map(), errors = [], warns = [];
sock.onmessage = ev => { const m = JSON.parse(ev.data);
  if (m.id && pending.has(m.id)) { pending.get(m.id)(m); pending.delete(m.id); }
  else if (m.method === 'Runtime.exceptionThrown') errors.push(m.params.exceptionDetails.exception?.description || m.params.exceptionDetails.text);
  else if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'error') errors.push(m.params.args.map(a => a.value ?? a.description).join(' '));
  else if (m.method === 'Runtime.consoleAPICalled' && m.params.type === 'warning') warns.push(m.params.args.map(a => a.value ?? a.description).join(' ')); };
await new Promise(r => { sock.onopen = r; });
const cdp = (method, params = {}) => new Promise(r => { const i = ++id; pending.set(i, r); sock.send(JSON.stringify({ id:i, method, params })); });

await cdp('Runtime.enable'); await cdp('Page.enable');
await cdp('Emulation.setDeviceMetricsOverride', { width:891, height:411, deviceScaleFactor:2, mobile:false });
await cdp('Page.navigate', { url });
for (let i = 0; i < 100; i++) { const r = await cdp('Runtime.evaluate', { expression:'document.readyState + "|" + !!document.getElementById("bootGo")', returnByValue:true }); if (r.result?.result?.value === 'complete|true') break; await new Promise(r => setTimeout(r, 100)); }

const src = fs.readFileSync(path.join(ROOT, 'tests', 'selftest.js'), 'utf8');
const t0 = Date.now();
const r = await cdp('Runtime.evaluate', { expression:src, awaitPromise:true, returnByValue:true, userGesture:true, timeout:120000 });
const out = r.result?.result?.value;
if (!out) { console.error('selftest crashed:', JSON.stringify(r.result?.exceptionDetails || r, null, 1).slice(0, 1500)); cleanup(); process.exit(1); }

console.log(`\nPocketKeys selftest — ${path.relative(process.cwd(), HTML) || HTML}  (${((Date.now() - t0) / 1000).toFixed(1)}s)`);
for (const x of out.results) console.log(`  ${x.ok ? 'PASS' : 'FAIL'}  ${x.name}${x.info ? '  — ' + x.info : ''}`);
const pageErrors = errors.filter(e => !/favicon/.test(e));
console.log(`  ${pageErrors.length ? 'FAIL' : 'PASS'}  no uncaught page errors${pageErrors.length ? '  — ' + pageErrors.slice(0, 3).join(' | ') : ''}`);
console.log('\n  metrics:', JSON.stringify(out.metrics));
if (arg('--json')) fs.writeFileSync(arg('--json'), JSON.stringify({ html:HTML, ...out, pageErrors, warns }, null, 1));
const failed = out.results.filter(x => !x.ok).length + (pageErrors.length ? 1 : 0);
console.log(`\n  ${failed ? failed + ' FAILED' : 'ALL PASSED'} (${out.results.length + 1} checks)\n`);
sock.close(); cleanup(); process.exit(failed ? 1 : 0);
