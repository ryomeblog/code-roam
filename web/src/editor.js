// Code Roam editor view (CodeMirror 6). The file itself is loaded/saved natively over SFTP;
// this page only edits text. Native asks for the text with {type:'getText', reqId}.
import { EditorState, Compartment } from '@codemirror/state';
import { EditorView, keymap, lineNumbers, highlightActiveLine, highlightActiveLineGutter, drawSelection } from '@codemirror/view';
import { defaultKeymap, history, historyKeymap, indentWithTab } from '@codemirror/commands';
import { searchKeymap, highlightSelectionMatches, openSearchPanel } from '@codemirror/search';
import { syntaxHighlighting, defaultHighlightStyle, bracketMatching, indentOnInput, StreamLanguage } from '@codemirror/language';
import { oneDark } from '@codemirror/theme-one-dark';
import { javascript } from '@codemirror/lang-javascript';
import { json } from '@codemirror/lang-json';
import { markdown } from '@codemirror/lang-markdown';
import { html } from '@codemirror/lang-html';
import { css } from '@codemirror/lang-css';
import { python } from '@codemirror/lang-python';
import { kotlin, java } from '@codemirror/legacy-modes/mode/clike';
import { shell } from '@codemirror/legacy-modes/mode/shell';
import { yaml } from '@codemirror/legacy-modes/mode/yaml';
import { send, onMessage } from './bridge.js';

const BASE_FONT = 13;
const lang = new Compartment();
const ro = new Compartment();
const font = new Compartment();

function languageFor(name) {
  switch (name) {
    case 'js': return javascript({ jsx: true });
    case 'ts': return javascript({ jsx: true, typescript: true });
    case 'json': return json();
    case 'md': return markdown();
    case 'html': return html();
    case 'css': return css();
    case 'py': return python();
    case 'kt': return StreamLanguage.define(kotlin);
    case 'java': return StreamLanguage.define(java);
    case 'sh': return StreamLanguage.define(shell);
    case 'yaml': return StreamLanguage.define(yaml);
    default: return [];
  }
}
function fontTheme(scale) {
  return EditorView.theme({ '&': { fontSize: Math.round(BASE_FONT * scale) + 'px' } });
}

let dirtySent = false;
const view = new EditorView({
  parent: document.getElementById('editor'),
  state: EditorState.create({ doc: '', extensions: base() }),
});

function base() {
  return [
    lineNumbers(), highlightActiveLineGutter(), highlightActiveLine(), drawSelection(),
    history(), indentOnInput(), bracketMatching(), highlightSelectionMatches(),
    syntaxHighlighting(defaultHighlightStyle, { fallback: true }), oneDark,
    keymap.of([...defaultKeymap, ...historyKeymap, ...searchKeymap, indentWithTab]),
    EditorView.lineWrapping,
    lang.of([]), ro.of(EditorState.readOnly.of(false)), font.of(fontTheme(1)),
    EditorView.updateListener.of((u) => {
      if (u.docChanged && !dirtySent) { dirtySent = true; send({ type: 'changed' }); }
    }),
  ];
}

onMessage((m) => {
  switch (m.type) {
    case 'load': {
      if (typeof m.text !== 'string') return;
      view.setState(EditorState.create({ doc: m.text, extensions: base() }));
      view.dispatch({ effects: [
        lang.reconfigure(languageFor(m.lang)),
        ro.reconfigure([EditorState.readOnly.of(!!m.readOnly), EditorView.editable.of(!m.readOnly)]),
        font.reconfigure(fontTheme(typeof m.scale === 'number' ? m.scale : 1)),
      ] });
      dirtySent = false;
      if (typeof m.line === 'number' && m.line >= 1 && m.line <= view.state.doc.lines) {
        const pos = view.state.doc.line(m.line).from;
        view.dispatch({ selection: { anchor: pos }, effects: EditorView.scrollIntoView(pos, { y: 'center' }) });
      }
      break;
    }
    case 'getText':
      send({ type: 'text', reqId: m.reqId, text: view.state.doc.toString() });
      break;
    case 'markClean':
      dirtySent = false;
      break;
    case 'search':
      openSearchPanel(view);
      break;
  }
});

send({ type: 'ready' });
