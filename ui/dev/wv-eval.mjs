// Evaluate an expression in Agent Pepa's page over WebView debugging (read-only inspection).
const pages = await (await fetch('http://localhost:9333/json')).json();
const p = pages.find(x => x.type === 'page' && x.url.startsWith('http://127.0.0.1:8790'));
if (!p) { console.log('NO_PAGE', JSON.stringify(pages.map(x => x.url))); process.exit(2); }
const ws = new WebSocket(p.webSocketDebuggerUrl);
ws.onopen = () => ws.send(JSON.stringify({ id: 1, method: 'Runtime.evaluate', params: { expression: process.argv[2], returnByValue: true, awaitPromise: true } }));
ws.onmessage = (m) => { const d = JSON.parse(m.data); console.log(JSON.stringify(d.result && (d.result.exceptionDetails ? d.result.exceptionDetails : d.result.result.value), null, 1)); ws.close(); process.exit(0); };
setTimeout(() => { console.log('TIMEOUT'); process.exit(4); }, 8000);
