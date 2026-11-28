// Builds the WebView bundles into app/src/main/assets/{terminal,editor}. Output is committed so the
// Android build does not need Node. Run: cd web && npm ci && npm run build
import { build } from 'esbuild';
import { mkdirSync, writeFileSync, copyFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const assets = join(here, '..', 'app', 'src', 'main', 'assets');

const CSP = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'";
const page = (title, body, css) => `<!doctype html>
<html lang="ja"><head><meta charset="utf-8">
<meta http-equiv="Content-Security-Policy" content="${CSP}">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>${title}</title>${css ? `<link rel="stylesheet" href="${css}">` : ''}
<style>html,body{margin:0;height:100%;background:#101418;overflow:hidden}${body.style}</style>
</head><body>${body.html}<script src="app.js"></script></body></html>
`;

async function bundle(entry, outDir) {
  mkdirSync(outDir, { recursive: true });
  await build({
    entryPoints: [join(here, 'src', entry)],
    bundle: true, minify: true, format: 'iife', target: ['chrome100'],
    outfile: join(outDir, 'app.js'), legalComments: 'linked', logLevel: 'info',
  });
}

const termDir = join(assets, 'terminal');
await bundle('terminal.js', termDir);
copyFileSync(join(here, 'node_modules', '@xterm', 'xterm', 'css', 'xterm.css'), join(termDir, 'xterm.css'));
writeFileSync(join(termDir, 'index.html'), page('terminal',
  { html: '<div id="term"></div>', style: '#term{position:absolute;inset:0;padding:2px}' }, 'xterm.css'));

const edDir = join(assets, 'editor');
await bundle('editor.js', edDir);
writeFileSync(join(edDir, 'index.html'), page('editor',
  { html: '<div id="editor"></div>', style: '#editor{position:absolute;inset:0}#editor .cm-editor{height:100%}' }, null));
