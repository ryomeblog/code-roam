// Native ⇄ WebView bridge (WebViewCompat.addWebMessageListener, object name "CodeRoam").
// Messages are JSON strings {type, ...}. Never evaluate strings received from native.
const MAX_IN = 8 * 1024 * 1024;

export function send(msg) {
  if (typeof CodeRoam === 'undefined') return;
  CodeRoam.postMessage(JSON.stringify(msg));
}

export function onMessage(handler) {
  if (typeof CodeRoam === 'undefined') return;
  CodeRoam.onmessage = (event) => {
    const raw = event.data;
    if (typeof raw !== 'string' || raw.length > MAX_IN) return;
    let msg;
    try { msg = JSON.parse(raw); } catch { return; }
    if (!msg || typeof msg.type !== 'string') return;
    handler(msg);
  };
}
