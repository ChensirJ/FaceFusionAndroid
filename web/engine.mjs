import * as ort from '/runtime/ort.wasm.min.mjs';

ort.env.wasm.wasmPaths = '/runtime/';
ort.env.wasm.numThreads = globalThis.crossOriginIsolated ? 2 : 1;

const models = new Map();
const referencePoints = [
  [.34191607, .46157411], [.65653393, .45983393], [.500225, .64050536],
  [.37097589, .82469196], [.63151696, .82325089],
];
const swapPoints = [
  [.36167656, .40387734], [.63696719, .40235469], [.50019687, .56044219],
  [.38710391, .72160547], [.61507734, .72034453],
];

function model(name) {
  if (!models.has(name)) {
    const pending = ort.InferenceSession.create('/models/' + name + '.onnx', { executionProviders: ['wasm'] });
    models.set(name, pending);
    pending.catch(() => models.delete(name));
  }
  return models.get(name);
}

function canvas(width, height = width) {
  return Object.assign(document.createElement('canvas'), { width, height });
}

async function decode(file, limit) {
  const url = URL.createObjectURL(file);
  try {
    const image = new Image();
    image.src = url;
    await image.decode();
    const scale = Math.min(1, limit / Math.max(image.naturalWidth, image.naturalHeight));
    const out = canvas(Math.max(1, Math.round(image.naturalWidth * scale)),
      Math.max(1, Math.round(image.naturalHeight * scale)));
    out.getContext('2d').drawImage(image, 0, 0, out.width, out.height);
    return out;
  } catch {
    throw new Error('无法读取照片。请试试 JPEG 或 PNG。');
  } finally {
    URL.revokeObjectURL(url);
  }
}

function letterbox(image, size, center = false) {
  const out = canvas(size);
  const ctx = out.getContext('2d');
  ctx.fillRect(0, 0, size, size);
  const scale = size / Math.max(image.width, image.height);
  const width = Math.max(1, Math.floor(image.width * scale));
  const height = Math.max(1, Math.floor(image.height * scale));
  ctx.drawImage(image, center ? Math.floor((size - width) / 2) : 0,
    center ? Math.floor((size - height) / 2) : 0, width, height);
  return { out, scale };
}

function tensor(image, bgr = false) {
  const size = image.width;
  const plane = size * size;
  const pixels = image.getContext('2d').getImageData(0, 0, size, size).data;
  const data = new Float32Array(3 * plane);
  for (let i = 0; i < plane; i++) {
    const pixel = i * 4;
    if (bgr) {
      data[i] = pixels[pixel + 2];
      data[plane + i] = pixels[pixel + 1];
      data[2 * plane + i] = pixels[pixel];
    } else {
      data[i] = pixels[pixel] / 127.5 - 1;
      data[plane + i] = pixels[pixel + 1] / 127.5 - 1;
      data[2 * plane + i] = pixels[pixel + 2] / 127.5 - 1;
    }
  }
  return new ort.Tensor('float32', data, [1, 3, size, size]);
}

async function run(session, inputs) {
  try {
    const outputs = await session.run(inputs);
    try {
      return session.outputNames.map(name => outputs[name].data.slice());
    } finally {
      Object.values(outputs).forEach(value => value.dispose());
    }
  } finally {
    Object.values(inputs).forEach(value => value.dispose());
  }
}

function runImage(session, image, bgr) {
  return run(session, { [session.inputNames[0]]: tensor(image, bgr) });
}

function overlap(a, b) {
  const width = Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left));
  const height = Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
  return width * height / (a.area + b.area - width * height);
}

async function detect(session, image) {
  const { out, scale } = letterbox(image, 640);
  const outputs = await runImage(session, out, true);
  const candidates = [];
  for (const [level, stride] of [8, 16, 32].entries()) {
    const [scores, objects, boxes, landmarks] = [0, 3, 6, 9].map(offset => outputs[level + offset]);
    const grid = 640 / stride;
    for (let index = 0; index < grid * grid; index++) {
      const score = scores[index] * objects[index];
      if (score < .5) continue;
      const x = index % grid;
      const y = Math.floor(index / grid);
      const unit = stride / scale;
      const cx = (boxes[index * 4] + x) * unit;
      const cy = (boxes[index * 4 + 1] + y) * unit;
      const w = Math.exp(boxes[index * 4 + 2]) * unit;
      const h = Math.exp(boxes[index * 4 + 3]) * unit;
      if (!Number.isFinite(w * h) || cx < 0 || cy < 0 || cx >= image.width || cy >= image.height) continue;
      const points = Array.from({ length: 5 }, (_, k) => [
        (landmarks[index * 10 + 2 * k] + x) * unit,
        (landmarks[index * 10 + 2 * k + 1] + y) * unit,
      ]);
      candidates.push({ score, area: w * h, points,
        left: cx - w / 2, right: cx + w / 2, top: cy - h / 2, bottom: cy + h / 2 });
    }
  }
  const kept = [];
  for (const face of candidates.sort((a, b) => b.score - a.score)) {
    if (!kept.some(other => overlap(face, other) > .4)) kept.push(face);
  }
  return kept.sort((a, b) => b.area - a.area)[0];
}

function align(image, points, template, size) {
  const mean = values => values.reduce(([x, y], point) =>
    [x + point[0] / values.length, y + point[1] / values.length], [0, 0]);
  const dest = template.map(([x, y]) => [x * size, y * size]);
  const [sx, sy] = mean(points);
  const [dx, dy] = mean(dest);
  let norm = 0, dot = 0, cross = 0;
  points.forEach(([x, y], index) => {
    x -= sx;
    y -= sy;
    const u = dest[index][0] - dx;
    const v = dest[index][1] - dy;
    norm += x * x + y * y;
    dot += x * u + y * v;
    cross += x * v - y * u;
  });
  if (norm < 1e-9) throw new Error('无法对齐人脸，请换一张照片。');
  const a = dot / norm;
  const b = cross / norm;
  const transform = new DOMMatrix([a, b, -b, a, dx - a * sx + b * sy, dy - b * sx - a * sy]);
  const crop = canvas(size);
  const ctx = crop.getContext('2d');
  ctx.setTransform(transform);
  ctx.drawImage(image, 0, 0);
  return { crop, transform };
}

function composite(target, data, transform) {
  const size = 256;
  const plane = size * size;
  if (data.length !== plane * 3) throw new Error('换脸模型返回了意外的图像尺寸。');
  const layer = canvas(size);
  const ctx = layer.getContext('2d');
  const pixels = ctx.createImageData(size, size);
  for (let i = 0; i < plane; i++) {
    const x = (i % size / size - .5) / .39;
    const y = (Math.floor(i / size) / size - .52) / .44;
    const feather = Math.max(0, Math.min(1, (Math.hypot(x, y) - .72) / .28));
    for (let channel = 0; channel < 3; channel++) {
      pixels.data[i * 4 + channel] = (data[channel * plane + i] + 1) * 127.5;
    }
    pixels.data[i * 4 + 3] = 127.5 * (1 + Math.cos(Math.PI * feather));
  }
  ctx.putImageData(pixels, 0, 0);
  const targetCtx = target.getContext('2d');
  targetCtx.setTransform(transform.inverse());
  targetCtx.drawImage(layer, 0, 0);
  targetCtx.resetTransform();
  return target;
}

export async function swap(reference, destination, progress) {
  const source = await decode(reference, 1600);
  const target = await decode(destination, 2400);
  progress('正在检查照片内容…');
  const safety = await model('nsfw_2');
  for (const image of [source, target]) {
    const [scores] = await runImage(safety, letterbox(image, 384, true).out);
    if (scores.length < 2 || !Number.isFinite(scores[0] - scores[1])) {
      throw new Error('照片内容检查未返回有效结果。');
    }
    if (scores[0] - scores[1] > .25) throw new Error('照片未通过内容检查。');
  }
  progress('正在检测人脸…');
  const detector = await model('yunet_2023_mar');
  const sourceFace = await detect(detector, source);
  if (!sourceFace) throw new Error('参考照片中没有检测到清晰人脸。');
  const targetFace = await detect(detector, target);
  if (!targetFace) throw new Error('目标照片中没有检测到清晰人脸。');
  progress('正在加载人脸识别模型（约 166 MB）并提取特征…');
  const recognition = await model('arcface_w600k_r50');
  const [embedding] = await runImage(recognition, align(source, sourceFace.points, referencePoints, 112).crop);
  const norm = Math.hypot(...embedding);
  if (embedding.length !== 512 || !Number.isFinite(norm) || norm === 0) {
    throw new Error('无法提取有效的人脸特征。');
  }
  progress('正在加载换脸模型（约 384 MB）并生成结果…');
  const session = await model('hyperswap_1a_256');
  const { crop, transform } = align(target, targetFace.points, swapPoints, 256);
  const targetName = session.inputNames.find(name => /target/i.test(name)) ?? session.inputNames[0];
  const sourceName = session.inputNames.find(name => /source/i.test(name)) ?? session.inputNames.at(-1);
  const [pixels] = await run(session, {
    [targetName]: tensor(crop),
    [sourceName]: new ort.Tensor('float32', embedding.map(value => value / norm), [1, 512]),
  });
  return composite(target, pixels, transform);
}
