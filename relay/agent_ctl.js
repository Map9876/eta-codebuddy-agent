'use strict';
/*
 * ETA 远程 Agent 控制端（Node，零依赖）。
 * 与 App 端 WbCrypto 完全对齐：AES-256-GCM，key=SHA-256(token)，payload=Base64(IV12+ct+tag16)。
 *
 * 用法：
 *   export RELAY_TOKEN='<与手机相同的密钥>'
 *   export RELAY_HOST='https://rc5hgzpc8u-7892.cnb.run'   # CNB 动态域名（host 动态获取）
 *   node agent_ctl.js deeplink                # 生成 eta://connect deeplink（含 host/一次性配对码）
 *   node agent_ctl.js panel                   # 打印网页面板地址（点按钮一键拉起 App，前端零密钥）
 *   node agent_ctl.js ping                    # 存活
 *   node agent_ctl.js send "你好"             # 发消息给当前对话
 *   node agent_ctl.js read                    # 读最近输出
 *   node agent_ctl.js new                     # 新建对话
 *   node agent_ctl.js pages                   # 列出 9222 页面
 */

const crypto = require('node:crypto');
const TOKEN = process.env.RELAY_TOKEN || '';
const HOST = (process.env.RELAY_HOST || '').replace(/\/$/, '');
if (!TOKEN) { console.error('set RELAY_TOKEN'); process.exit(1); }

const KEY = crypto.createHash('sha256').update(TOKEN).digest(); // 32 bytes
function encrypt(plain) {
  const iv = crypto.randomBytes(12);
  const c = crypto.createCipheriv('aes-256-gcm', KEY, iv);
  const ct = Buffer.concat([c.update(plain, 'utf8'), c.final()]);
  return Buffer.concat([iv, ct, c.getAuthTag()]).toString('base64');
}
function decrypt(payloadB64) {
  const buf = Buffer.from(payloadB64, 'base64');
  const iv = buf.subarray(0, 12);
  const tag = buf.subarray(buf.length - 16);
  const ct = buf.subarray(12, buf.length - 16);
  const d = crypto.createDecipheriv('aes-256-gcm', KEY, iv);
  d.setAuthTag(tag);
  return Buffer.concat([d.update(ct), d.final()]).toString('utf8');
}

async function deeplink() {
  if (!HOST) { console.error('set RELAY_HOST'); process.exit(1); }
  // 生成一次性配对码（前端只拿到 code，不是密钥）。
  const r = await fetch(`${HOST}/pair/code`, { method: 'POST', headers: { 'x-auth-token': TOKEN } });
  if (!r.ok) throw new Error(`pair/code HTTP ${r.status}`);
  const { code, ttl } = await r.json();
  const url = `eta://connect?host=${encodeURIComponent(HOST)}&pair=${encodeURIComponent(code)}`;
  console.log(url);
  console.log(`\n一次性配对码 ${code}（${ttl}s 内有效，用后即焚）；deeplink 不含密钥，前端 URL 安全。`);
  console.log('把上面链接在手机浏览器打开（或 adb shell am start -a android.intent.action.VIEW -d \'<链接>\'）');
}

function panelUrl() {
  if (!HOST) { console.error('set RELAY_HOST'); process.exit(1); }
  const key = process.env.PANEL_KEY ? `?key=${encodeURIComponent(process.env.PANEL_KEY)}` : '';
  console.log(`${HOST}/panel${key}`);
  console.log('浏览器打开上面的面板，点「连接手机」即可一键拉起 App 完成配对（前端不接触密钥）。');
}

async function cmd(body) {
  if (!HOST) { console.error('set RELAY_HOST'); process.exit(1); }
  const id = crypto.randomUUID();
  const enc = encrypt(JSON.stringify(body));
  const r = await fetch(`${HOST}/agent/cmd`, {
    method: 'POST',
    headers: { 'content-type': 'application/json', 'x-auth-token': TOKEN },
    body: JSON.stringify({ id, payload: enc }),
  });
  if (!r.ok) throw new Error(`cmd HTTP ${r.status}`);
  // 轮询结果
  for (let i = 0; i < 40; i++) {
    const rr = await fetch(`${HOST}/agent/result/${id}`, { headers: { 'x-auth-token': TOKEN } });
    const j = await rr.json();
    if (j.payload) { console.log(decrypt(j.payload)); return; }
    await new Promise(r => setTimeout(r, 1500));
  }
  console.log('{"error":"timeout"}');
}

(async () => {
  const [action, ...rest] = process.argv.slice(2);
  switch (action) {
    case 'deeplink': deeplink(); break;
    case 'panel': panelUrl(); break;
    case 'ping': await cmd({ action: 'ping' }); break;
    case 'send': await cmd({ action: 'chat.send', params: { text: rest.join(' ') } }); break;
    case 'read': await cmd({ action: 'chat.read' }); break;
    case 'new': await cmd({ action: 'chat.new' }); break;
    case 'pages': await cmd({ action: 'pages.list' }); break;
    default:
      console.error('usage: deeplink | ping | send <text> | read | new | pages');
  }
})().catch(e => { console.error(e.message); process.exit(1); });
