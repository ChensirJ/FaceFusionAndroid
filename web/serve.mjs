import { createServer } from 'node:http';
import { createReadStream } from 'node:fs';
import { stat } from 'node:fs/promises';

const files = new Map([
  ['/', 'index.html'], ['/pwa', 'index.html'], ['/download', 'index.html'], ['/download-app.mjs', 'app.mjs'], ['/offline-v2.mjs', 'offline.mjs'], ['/pwa-app.mjs', 'app.mjs'], ['/app.mjs', 'app.mjs'], ['/engine.mjs', 'engine.mjs'],
  ...['manifest.webmanifest', 'sw.mjs', 'offline.mjs', 'icon-180.png', 'icon-192.png', 'icon-512.png']
    .map(name => ['/' + name, name]),
  ...['ort.wasm.min.mjs', 'ort-wasm-simd-threaded.mjs', 'ort-wasm-simd-threaded.wasm']
    .map(name => ['/runtime/' + name, 'node_modules/onnxruntime-web/dist/' + name]),
  ...['yunet_2023_mar', 'arcface_w600k_r50', 'hyperswap_1a_256', 'nsfw_2']
    .map(name => ['/models/' + name + '.onnx', '../app/src/main/assets/models/' + name + '.onnx']),
]);
const mime = { html: 'text/html; charset=utf-8', mjs: 'text/javascript', wasm: 'application/wasm', webmanifest: 'application/manifest+json', png: 'image/png' };
const port = Number(process.env.PORT || 8787);
createServer(async (req, res) => {
  const url = new URL(req.url, 'http://localhost');
  const path = files.get(url.pathname);
  if (!path || !['GET', 'HEAD'].includes(req.method)) {
    res.writeHead(404).end();
    return;
  }
  const file = new URL(path, import.meta.url);
  try {
    const { size } = await stat(file);
    let start = 0;
    let end = size - 1;
    const chunk = url.searchParams.get('chunk');
    if (chunk !== null && url.pathname.startsWith('/models/')) {
      const range = /^(\d+)-(\d+)$/.exec(chunk);
      if (!range || Number(range[1]) > Number(range[2]) || Number(range[2]) >= size) {
        res.writeHead(416).end();
        return;
      }
      start = Number(range[1]);
      end = Number(range[2]);
    }
    res.writeHead(200, {
      'Content-Type': mime[path.split('.').pop()] ?? 'application/octet-stream',
      'Content-Length': end - start + 1,
      'Cache-Control': 'no-cache',
      'Cross-Origin-Opener-Policy': 'same-origin',
      'Cross-Origin-Embedder-Policy': 'require-corp',
    });
    if (req.method === 'HEAD') res.end();
    else {
      const stream = createReadStream(file, { start, end });
      res.on('close', () => stream.destroy());
      stream.on('error', error => res.destroy(error)).pipe(res);
    }
  } catch {
    res.writeHead(404).end();
  }
}).listen(port, '127.0.0.1', () => console.log(`http://127.0.0.1:${port}`));
