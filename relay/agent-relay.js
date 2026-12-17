'use strict';
/*
 * ETA 远程 Agent 控制中继 —— 零依赖 Node 服务。
 *
 * 安全设计：
 * - 所有接口需 X-Auth-Token（与手机 App、控制端共用同一 token，timingSafeEqual 比较）。
 * - 只转发 AES-256-GCM 密文（payload 字段），服务端零知识：看不到命令/结果明文。
 * - 不提供任何 HTML / JS / 静态资源 / 其它 API：非白名单路径一律 404。
 * - 仅 HTTPS 部署（CNB 动态域名自带 TLS）。
 *
 * 接口（与 phone-relay 兼容的队列语义）：
 *   POST /agent/cmd        入队 {"id","payload"(加密)}         -> {"id"}
 *   GET  /phone/poll       手机长轮询取一条命令（最多等 25s） -> {"id","payload"} 或 204
 *   POST /phone/result     手机回传 {"id","payload"(加密)}
 *   GET  /agent/result/:id 控制端长轮询取结果（最多等 60s）   -> {"payload"} 或 {"pending":true}
 *   GET  /health           健康检查（不需鉴权）              -> {"ok":true}
 */

const http = require('node:http');
const crypto = require('node:crypto');

const TOKEN = process.env.RELAY_TOKEN || '';
if (!TOKEN) { console.error('RELAY_TOKEN is required'); process.exit(1); }
const HOST = process.env.HOST || '127.0.0.1';
const PORT = Number(process.env.PORT || 7892);
const CMD_TTL = 60_000;
const MAX_AGE = 10 * 60_000;

function auth(req) {
  const provided = String(req.headers['x-auth-token'] || '');
  const a = Buffer.from(provided);
  const b = Buffer.from(TOKEN);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function readJson(req, limit = 256 * 1024) {
  return new Promise((resolve, reject) => {
    const len = Number(req.headers['content-length'] || 0);
    if (len > limit) return reject(Object.assign(new Error('too large'), { status: 413 }));
    const chunks = []; let size = 0;
    req.on('data', c => { size += c.length; if (size > limit) { req.destroy(); reject(Object.assign(new Error('too large'), { status: 413 })); } else chunks.push(c); });
    req.on('end', () => { try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); } catch { reject(Object.assign(new Error('bad json'), { status: 400 })); } });
    req.on('error', reject);
  });
}

function json(res, status, value) {
  const body = JSON.stringify(value);
  res.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'cache-control': 'no-store',
    'content-length': Buffer.byteLength(body),
  });
  res.end(body);
}

// 内存队列（重启即失效；零知识，只存密文）
const commands = [];   // { id, payload, ts }
const results = new Map(); // id -> { payload, ts }
const waiters = [];    // 手机长轮询等待者 { res, timer }
const resultWaiters = []; // 控制端长轮询等待者 { id, res, timer }

function wakePhone() {
  while (waiters.length && commands.length) {
    const w = waiters.shift();
    clearTimeout(w.timer);
    json(w.res, 200, commands.shift());
  }
}
function wakeResult(id) {
  for (let i = resultWaiters.length - 1; i >= 0; i--) {
    if (resultWaiters[i].id === id) {
      const w = resultWaiters.splice(i, 1)[0];
      clearTimeout(w.timer);
      json(w.res, 200, results.get(id));
    }
  }
}

setInterval(() => {
  const now = Date.now();
  for (let i = commands.length - 1; i >= 0; i--) if (now - commands[i].ts > CMD_TTL) commands.splice(i, 1);
  for (const [id, v] of results) if (now - v.ts > MAX_AGE) results.delete(id);
}, 30_000).unref();

const server = http.createServer(async (req, res) => {
  const path = (req.url || '').split('?')[0];
  if (path === '/health') return json(res, 200, { ok: true });
  // 前端 / HTML / JS / 静态 / 其它 API 一律不提供。
  if (!auth(req)) return json(res, 401, { error: 'unauthorized' });

  try {
    if (path === '/agent/cmd' && req.method === 'POST') {
      const b = await readJson(req);
      const id = String(b.id || crypto.randomUUID());
      const payload = String(b.payload || '');
      if (!payload) return json(res, 400, { error: 'payload required' });
      commands.push({ id, payload, ts: Date.now() });
      wakePhone();
      return json(res, 200, { id });
    }
    if (path === '/phone/poll' && req.method === 'GET') {
      if (commands.length) return json(res, 200, commands.shift());
      res.setHeader('content-type', 'application/json; charset=utf-8');
      const w = { res, timer: null };
      w.timer = setTimeout(() => { const i = waiters.indexOf(w); if (i >= 0) waiters.splice(i, 1); json(res, 204, {}); }, 25_000);
      waiters.push(w);
      return;
    }
    if (path === '/phone/result' && req.method === 'POST') {
      const b = await readJson(req);
      const id = String(b.id || '');
      if (!id) return json(res, 400, { error: 'id required' });
      if (!results.has(id)) results.set(id, { payload: String(b.payload || ''), ts: Date.now() });
      wakeResult(id);
      return json(res, 200, { ok: true });
    }
    if (path.startsWith('/agent/result/') && req.method === 'GET') {
      const id = decodeURIComponent(path.slice('/agent/result/'.length));
      if (results.has(id)) return json(res, 200, results.get(id));
      res.setHeader('content-type', 'application/json; charset=utf-8');
      const w = { id, res, timer: null };
      w.timer = setTimeout(() => { const i = resultWaiters.indexOf(w); if (i >= 0) resultWaiters.splice(i, 1); json(res, 200, { pending: true }); }, 60_000);
      resultWaiters.push(w);
      return;
    }
    return json(res, 404, { error: 'not found' });
  } catch (e) {
    return json(res, e.status || 500, { error: e.message || 'error' });
  }
});

server.listen(PORT, HOST, () => console.log(`ETA agent relay on http://${HOST}:${PORT} (token-auth, encrypted relay)`));
