// Phone-size preview of ui/v6.html: static files from the ui folder, read-only API from the phone (adb forward), stubbed if the phone is away.
import http from 'node:http';
import { readFileSync, existsSync } from 'node:fs';
import { join, extname, resolve } from 'node:path';
const UI = resolve(process.argv[2]), PORT = +(process.argv[3] || 8799), PHONE = 'http://127.0.0.1:18790';
const types = { '.html': 'text/html; charset=utf-8', '.png': 'image/png', '.jpg': 'image/jpeg', '.webp': 'image/webp', '.json': 'application/json', '.css': 'text/css', '.js': 'text/javascript' };
const stub = { '/api/live': { status: { model: 'claude-opus-5-5', effort: 'high', busy: false, queued: 0, telegram: true, context: { tokens: 240000, window: 1000000 } }, messages: [], main_steps: [] },
  '/api/limits': { limits: { five_hour: { used: .32 }, seven_day: { used: .41 } } } };
http.createServer(async (q, r) => {
  const u = new URL(q.url, 'http://x');
  if (u.pathname.startsWith('/api/')) {
    if (q.method !== 'GET') { r.writeHead(405); return r.end('{"error":"preview is read-only"}'); }
    try {
      const f = await fetch(PHONE + u.pathname + u.search, { signal: AbortSignal.timeout(4000) });
      r.writeHead(f.status, { 'Content-Type': f.headers.get('content-type') || 'application/json' }); return r.end(Buffer.from(await f.arrayBuffer()));
    } catch (e) { r.writeHead(200, { 'Content-Type': 'application/json' }); return r.end(JSON.stringify(stub[u.pathname] || {})); }
  }
  let p = u.pathname === '/' ? '/v6.html' : u.pathname.replace(/^\/ui\//, '/');
  const f = join(UI, p);
  if (!f.startsWith(UI) || !existsSync(f)) { r.writeHead(404); return r.end('not found'); }
  r.writeHead(200, { 'Content-Type': types[extname(f)] || 'application/octet-stream', 'Cache-Control': 'no-store' }); r.end(readFileSync(f));
}).listen(PORT, '127.0.0.1', () => console.log('preview on http://localhost:' + PORT));
