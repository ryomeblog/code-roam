// Code Roam terminal view: xterm.js only renders. All user text input is composed natively
// (IME composition is never forwarded). onData here carries terminal query replies and,
// in raw mode, nothing else (the helper textarea is made non-editable).
import { Terminal } from '@xterm/xterm';
import { FitAddon } from '@xterm/addon-fit';
import { WebLinksAddon } from '@xterm/addon-web-links';
import { send, onMessage } from './bridge.js';

const BASE_FONT = 13;
const term = new Terminal({
  scrollback: 5000,
  fontSize: BASE_FONT,
  fontFamily: '"Noto Sans Mono CJK JP", "Droid Sans Mono", monospace',
  cursorBlink: false,
  convertEol: false,
  allowProposedApi: true,
  theme: { background: '#101418', foreground: '#e6e6e6', cursor: '#9ecbff' },
});
const fit = new FitAddon();
term.loadAddon(fit);
term.loadAddon(new WebLinksAddon((_e, uri) => send({ type: 'link', url: uri })));
term.open(document.getElementById('term'));

// Never let the WebView show its own keyboard: input goes through the native input bar.
const ta = document.querySelector('.xterm-helper-textarea');
if (ta) {
  ta.setAttribute('inputmode', 'none');
  ta.readOnly = true;
  ta.tabIndex = -1;
  ta.addEventListener('focus', () => ta.blur());
}

term.onData((d) => send({ type: 'input', data: d }));
term.onBinary((d) => send({ type: 'input', data: d }));

let lastBp = false;
let lastBottom = true;
function reportState() {
  const bp = !!term.modes.bracketedPasteMode;
  const buf = term.buffer.active;
  const bottom = buf.viewportY >= buf.baseY;
  if (bp !== lastBp || bottom !== lastBottom) {
    lastBp = bp; lastBottom = bottom;
    send({ type: 'state', bracketedPaste: bp, atBottom: bottom });
  }
}
term.onScroll(reportState);
term.onWriteParsed(reportState);

function doFit() {
  try {
    const buf = term.buffer.active;
    const follow = buf.viewportY >= buf.baseY;
    fit.fit();
    if (follow) term.scrollToBottom();
  } catch { /* not visible yet */ }
}
let lastSize = '';
term.onResize(({ cols, rows }) => {
  const s = cols + 'x' + rows;
  if (s !== lastSize) { lastSize = s; send({ type: 'resize', cols, rows }); }
});
new ResizeObserver(() => doFit()).observe(document.getElementById('term'));

onMessage((m) => {
  switch (m.type) {
    case 'output':
      if (typeof m.data === 'string') term.write(m.data);
      break;
    case 'reset':
      term.reset();
      break;
    case 'font':
      if (typeof m.scale === 'number' && m.scale >= 0.5 && m.scale <= 3) {
        term.options.fontSize = Math.round(BASE_FONT * m.scale);
        doFit();
      }
      break;
    case 'scrollToBottom':
      term.scrollToBottom();
      break;
    case 'fit':
      doFit();
      break;
  }
});

doFit();
send({ type: 'ready', cols: term.cols, rows: term.rows });
