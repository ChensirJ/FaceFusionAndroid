import { swap } from './engine.mjs';
import { modelCache, modelFiles, runtimeFiles, hasOfflineModel, saveModel } from '/offline-v2.mjs';

const form = document.querySelector('form');
const inputs = [...form.querySelectorAll('input')];
const button = document.querySelector('#start');
const status = document.querySelector('#status');
const result = document.querySelector('#result');
const output = document.querySelector('#output');
const download = document.querySelector('#download');
let resultUrl;
let processing = false;

function clearResult() {
  result.hidden = true;
  output.removeAttribute('src');
  download.removeAttribute('href');
  if (resultUrl) URL.revokeObjectURL(resultUrl);
  resultUrl = undefined;
}

for (const input of inputs) {
  const preview = document.querySelector('#' + input.id + '-preview');
  input.addEventListener('change', () => {
    if (preview.hasAttribute('src')) URL.revokeObjectURL(preview.src);
    const file = input.files[0];
    preview.hidden = !file;
    if (file) preview.src = URL.createObjectURL(file);
    else preview.removeAttribute('src');
    clearResult();
  });
}

form.addEventListener('submit', async event => {
  event.preventDefault();
  const [source, target] = inputs.map(input => input.files[0]);
  if (!source || !target || processing || savingModels) return;
  clearResult();
  processing = true;
  for (const input of inputs) input.disabled = true;
  syncControls();
  const started = performance.now();
  try {
    const canvas = await swap(source, target, message => { status.textContent = message; });
    const png = await new Promise(resolve => canvas.toBlob(resolve, 'image/png'));
    if (!png) throw new Error('无法生成 PNG。');
    resultUrl = URL.createObjectURL(png);
    output.src = download.href = resultUrl;
    result.hidden = false;
    status.textContent = `处理完成 · ${((performance.now() - started) / 1000).toFixed(1)} 秒`;
  } catch (error) {
    status.textContent = error.message || String(error);
    console.error(error);
  } finally {
    processing = false;
    for (const input of inputs) input.disabled = false;
    syncControls();
  }
});

const offlineButton = document.querySelector('#save-offline');
const offlineStatus = document.querySelector('#offline-status');
let savingModels = false;

function syncControls() {
  button.disabled = savingModels || processing;
  offlineButton.disabled = savingModels || processing || !offlineCache || offlineReady;
}

let offlineCache;
let offlineReady = false;

async function updateOfflineState() {
  const saved = await Promise.all(modelFiles.map(url => hasOfflineModel(offlineCache, url)));
  const count = saved.filter(Boolean).length;
  const runtime = await Promise.all(runtimeFiles.map(url => offlineCache.match(url)));
  const filesReady = count === modelFiles.length && runtime.every(Boolean);
  offlineReady = filesReady && Boolean(navigator.serviceWorker.controller);
  offlineStatus.textContent = offlineReady ? '离线模型已保存，可以断网换脸。'
    : filesReady ? '离线文件已保存。请重新打开页面，完成离线启用。'
    : count ? `已保存 ${count}/${modelFiles.length} 个模型，可以继续下载。`
      : '保存约 572 MB 模型后，即可断网换脸。';
  syncControls();
}

async function setupOffline() {
  if (!('serviceWorker' in navigator) || !('caches' in window)) {
    offlineStatus.textContent = '离线功能需要 HTTPS 或本机地址。';
    return;
  }
  try {
    offlineCache = await caches.open(modelCache);
    await updateOfflineState();

    navigator.serviceWorker.addEventListener('controllerchange', () => {
      if (!savingModels) updateOfflineState().catch(console.error);
    });
    await navigator.serviceWorker.register('/sw.mjs', { type: 'module' });
  } catch (error) {
    offlineStatus.textContent = offlineCache
      ? '可以先保存离线模型。Safari 尚未启用离线页面，请保存后重新打开。'
      : 'Safari 暂时无法存储离线文件，可先联网使用。';
    console.error(error);
  }
}

offlineButton.addEventListener('click', async () => {
  savingModels = true;
  syncControls();
  try {
    await navigator.storage?.persist?.().catch(() => false);
    for (const url of runtimeFiles) {
      if (await offlineCache.match(url)) continue;
      offlineStatus.textContent = '正在保存离线运行组件，请保持页面打开…';
      const response = await fetch(url, { cache: 'no-store' });
      if (!response.ok) throw new Error(`模型下载失败（${response.status}）。`);
      await offlineCache.put(url, response);
    }
    for (const [index, url] of modelFiles.entries()) {
      const label = `正在保存模型 ${index + 1}/${modelFiles.length}`;
      offlineStatus.textContent = label + '，正在准备下载…';
      await saveModel(offlineCache, url, (written, total) => {
        offlineStatus.textContent = `${label} · ${(written / 1048576).toFixed(1)} / ${(total / 1048576).toFixed(1)} MB`;
      });
    }
    await updateOfflineState();
  } catch (error) {
    offlineStatus.textContent = error.name === 'QuotaExceededError'
      ? '浏览器存储空间不足，释放空间后可继续下载。'
      : '模型保存中断，点击按钮可继续。';
    console.error(error);
  } finally {
    savingModels = false;
    syncControls();
  }
});

setupOffline();
