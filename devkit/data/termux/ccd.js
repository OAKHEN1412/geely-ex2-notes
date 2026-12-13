// ccd.js — Claude Code ค้างไว้ใน Termux สำหรับสั่งเสียง (OAKHEN) · ตัดเวลาเริ่ม claude ~2-3 วิ/ครั้ง
// claude -p --input-format stream-json --output-format stream-json (ตัวเดียว คุยต่อเนื่อง) + HTTP 127.0.0.1:PORT
//   POST /ask  (header x-ccd: secret, body = ข้อความผู้ใช้)  → JSON แบบเดียวกับ `claude -p --output-format json` (+ ccd:true)
//   GET  /ping → {ok, alive, turns}
// รีไซเคิล claude: เงียบ IDLE_MS / ครบ MAX_TURNS / timeout / ตาย → ปิดแล้วเปิดตัวใหม่รอไว้ทันที (อุ่นอยู่เสมอ)
// ตั้งค่า ~/ex2/ccd.conf (JSON จาก OAKHEN): {port, secret, args[], env{}, timeoutS, idleMs, maxTurns}
// สร้างจาก devkit/data/termux/ccd.js → CcdJs.java ด้วย tools/gen_ccdjs.py (อย่าแก้ CcdJs.java ตรง ๆ)
'use strict';
const http = require('http');
const fs = require('fs');
const { spawn } = require('child_process');

const HOME = process.env.HOME;
const CONF = JSON.parse(fs.readFileSync(HOME + '/ex2/ccd.conf', 'utf8'));
const PORT = CONF.port || 8790;
const IDLE_MS = CONF.idleMs || 600000;
const MAX_TURNS = CONF.maxTurns || 12;
const TIMEOUT_MS = (CONF.timeoutS || 24) * 1000;

function log(s) { process.stdout.write(new Date().toISOString().slice(11, 23) + ' ' + s + '\n'); }

let child = null, buf = '', turns = 0, pending = null, idleTimer = null, queue = [];

function spawnChild() {
  buf = ''; turns = 0;
  const env = Object.assign({}, process.env, CONF.env || {});
  const c = spawn('claude', CONF.args, { cwd: HOME + '/ex2', env, detached: true, stdio: ['pipe', 'pipe', 'pipe'] });
  child = c;
  const t0 = Date.now();
  log('spawn pid=' + c.pid);
  c.stdout.on('data', d => {
    if (c !== child) return;
    buf += d.toString('utf8');
    let i;
    while ((i = buf.indexOf('\n')) >= 0) {
      const line = buf.slice(0, i); buf = buf.slice(i + 1);
      if (!line.trim()) continue;
      let j; try { j = JSON.parse(line); } catch (e) { continue; }
      if (j.type === 'system' && j.subtype === 'init' && turns === 0) log('init ' + (Date.now() - t0) + 'ms');
      if (j.type === 'result') finish(null, j);
    }
  });
  c.stderr.on('data', d => { if (c === child) log('stderr ' + d.toString('utf8').slice(0, 300).replace(/\n/g, ' ')); });
  c.on('exit', (code, sig) => {
    log('exit pid=' + c.pid + ' code=' + code + ' sig=' + sig);
    if (c !== child) return;
    child = null;
    if (pending) finish('claude ปิดตัวเอง (exit ' + code + ')', null);
    setTimeout(() => { if (!child) spawnChild(); }, 1000);
  });
  c.stdin.on('error', () => {});
}

function kill(c) {
  if (!c) return;
  try { process.kill(-c.pid, 'SIGTERM'); } catch (e) { try { c.kill('SIGTERM'); } catch (e2) {} }
  setTimeout(() => { try { process.kill(-c.pid, 'SIGKILL'); } catch (e) {} }, 3000);
}

function recycle(why) {
  log('recycle: ' + why + ' (turns=' + turns + ')');
  const old = child; child = null;
  kill(old);
  spawnChild();
}

function armIdle() {
  clearTimeout(idleTimer);
  idleTimer = setTimeout(() => { if (!pending && turns > 0) recycle('idle'); }, IDLE_MS);
}

function finish(err, j) {
  const p = pending; if (!p) return;
  pending = null;
  clearTimeout(p.timer);
  turns++;
  const body = err ? { is_error: true, result: err, ccd: true } : Object.assign(j, { ccd: true });
  log('done ' + (Date.now() - p.t0) + 'ms err=' + (err || j.is_error || false));
  try { p.res.writeHead(200, { 'content-type': 'application/json' }); p.res.end(JSON.stringify(body)); } catch (e) {}
  if (err) recycle(err);
  else if (turns >= MAX_TURNS) recycle('max turns');
  armIdle();
  next();
}

function next() {
  if (pending || !queue.length) return;
  const q = queue.shift();
  if (!child) spawnChild();
  pending = { res: q.res, t0: Date.now() };
  pending.timer = setTimeout(() => finish('Claude Code ช้าเกินไป', null), TIMEOUT_MS);
  const msg = { type: 'user', message: { role: 'user', content: q.text } };
  try { child.stdin.write(JSON.stringify(msg) + '\n'); } catch (e) { finish('เขียนถึง claude ไม่ได้', null); }
}

const server = http.createServer((req, res) => {
  if (req.url === '/ping') {
    res.writeHead(200, { 'content-type': 'application/json' });
    return res.end(JSON.stringify({ ok: true, alive: !!child, turns, busy: !!pending, ver: CONF.ver || '' }));
  }
  if (req.method !== 'POST' || req.url !== '/ask' || req.headers['x-ccd'] !== CONF.secret) { res.writeHead(403); return res.end(); }
  let body = '';
  req.on('data', d => { body += d; if (body.length > 20000) req.destroy(); });
  req.on('end', () => {
    const text = body.trim();
    if (!text) { res.writeHead(400); return res.end(); }
    queue.push({ text, res });
    next();
  });
});
server.on('error', e => { log('listen error ' + e.message); process.exit(1); });
server.listen(PORT, '127.0.0.1', () => { log('listening ' + PORT); spawnChild(); });
process.on('SIGTERM', () => { kill(child); process.exit(0); });
