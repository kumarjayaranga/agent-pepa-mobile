# UI dev tools (PC side, not shipped to the phone)

- `preview-server.mjs <ui folder> [port]`: serves `v6.html` at phone size on the PC; the API is read-only (GET only), proxied from the phone over `adb forward tcp:18790 tcp:8790`, stubbed when the phone is away.
- `wv-reload.mjs`: reloads the app's page over WebView debugging. No force-stop (that would switch off the accessibility service).
  1. `adb shell pidof app.agentpepa`
  2. `adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>`
  3. `node wv-reload.mjs`
- `wv-eval.mjs "<expression>"`: reads a value from the live page the same way (inspection only).

Before pushing `v6.html` to the phone:
1. Build into a private folder (copy `index.html`, `v6-phone.css`, `build-v6.mjs` there and run the build), because another session may be editing and rebuilding the shared files at the same moment.
2. Check that the page's script parses (`new Function(script)` in node).
3. Compare the phone's live page (`curl localhost:18790/`) with the copy you started from.
