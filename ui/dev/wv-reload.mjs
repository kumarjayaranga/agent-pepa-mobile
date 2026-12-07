// Reload Agent Pepa's page over WebView debugging (adb forward tcp:9333 localabstract:webview_devtools_remote_<pid> first). No force-stop needed.
const pages = await (await fetch('http://localhost:9333/json')).json();
const p = pages.find(x => x.type === 'page' && x.url.startsWith('http://127.0.0.1:8790'));
if (!p) { console.log('NO_PAGE'); process.exit(2); }
const ws = new WebSocket(p.webSocketDebuggerUrl);
ws.onopen = () => ws.send(JSON.stringify({ id: 1, method: 'Page.reload', params: { ignoreCache: true } }));
ws.onmessage = (m) => { console.log('RELOADED', String(m.data).slice(0, 80)); ws.close(); process.exit(0); };
ws.onerror = (e) => { console.log('WS_ERROR', e.message || e); process.exit(3); };
setTimeout(() => { console.log('TIMEOUT'); process.exit(4); }, 6000);
