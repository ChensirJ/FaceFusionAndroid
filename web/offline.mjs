export const modelCache = 'morphoface-models-v1';
export const modelFiles = [
  '/models/nsfw_2.onnx',
  '/models/yunet_2023_mar.onnx',
  '/models/arcface_w600k_r50.onnx',
  '/models/hyperswap_1a_256.onnx',
];

export const runtimeFiles = [
  '/runtime/ort.wasm.min.mjs',
  '/runtime/ort-wasm-simd-threaded.mjs',
  '/runtime/ort-wasm-simd-threaded.wasm',
];

const chunkSize = 8 * 1024 * 1024;
const markerKey = url => url + '?offline-complete=1';

function* modelChunks(url, size) {
  for (let start = 0; start < size; start += chunkSize) {
    const end = Math.min(start + chunkSize, size) - 1;
    yield { key: `${url}?chunk=${start}-${end}`, length: end - start + 1 };
  }
}

export async function hasOfflineModel(cache, url) {
  return Boolean(await cache.match(url) || await cache.match(markerKey(url)));
}

export async function saveModel(cache, url, progress) {
  if (await hasOfflineModel(cache, url)) return;
  const head = await fetch(url, { method: 'HEAD', cache: 'no-store' });
  const size = Number(head.headers.get('Content-Length'));
  if (!head.ok || !Number.isSafeInteger(size) || size <= 0) throw new Error('无法读取模型大小。');

  let written = 0;
  for (const { key, length } of modelChunks(url, size)) {
    if (!await cache.match(key)) {
      const response = await fetch(key, { cache: 'no-store' });
      if (!response.ok || Number(response.headers.get('Content-Length')) !== length) {
        throw new Error('模型分段返回异常。');
      }
      const bytes = await response.arrayBuffer();
      if (bytes.byteLength !== length) throw new Error('模型分段下载不完整。');
      await cache.put(key, new Response(bytes));
    }
    written += length;
    progress(written, size);
  }
  await cache.put(markerKey(url), new Response(String(size)));
}

export async function offlineModelResponse(cache, url) {
  const existing = await cache.match(url);
  if (existing) return existing;
  const marker = await cache.match(markerKey(url));
  if (!marker) return undefined;

  const size = Number(await marker.text());
  const chunks = modelChunks(url, size);
  const body = new ReadableStream({
    async pull(controller) {
      const { value, done } = chunks.next();
      if (done) {
        controller.close();
        return;
      }
      const chunk = await cache.match(value.key);
      if (!chunk) {
        await cache.delete(markerKey(url));
        throw new Error('离线模型分段缺失。');
      }
      controller.enqueue(new Uint8Array(await chunk.arrayBuffer()));
    },
  });
  return new Response(body, { headers: {
    'Content-Type': 'application/octet-stream',
    'Content-Length': String(size),
  } });
}
