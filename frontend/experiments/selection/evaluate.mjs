// 仅对本地数据打分。没有云端记录时只测分割，不以模拟结果代替真实框选。
import { createCanvas, loadImage } from '@napi-rs/canvas';
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { cpus } from 'node:os';
import { join } from 'node:path';
import { editMetrics, maskMetrics } from './metrics.mjs';
import { pixels, prepare, raster, root, samples, size } from './samples.mjs';
import { compositeSelection } from './selection.ts';
import { openSegmenter } from './segment.mjs';
import { buildWanRequest } from './wan.mjs';

const out = join(root, 'results');
mkdirSync(out, { recursive: true });
const save = (name, canvas) => writeFileSync(join(out, name + '.png'), canvas.toBuffer('image/png'));

async function readPixels(bytes) {
  const image = await loadImage(bytes);
  if (image.width !== size || image.height !== size) throw new RangeError('候选尺寸不符，禁止直接合成。');
  const ctx = createCanvas(size, size).getContext('2d');
  ctx.drawImage(image, 0, 0);
  return pixels(ctx.canvas);
}

function segment(original, alpha) {
  const rgba = pixels(original);
  for (let i = 0; i < alpha.length; i++) rgba[4 * i + 3] = alpha[i];
  return raster(rgba);
}

async function benchmark(model, original, truth, id) {
  const timings = [];
  let alpha;
  for (let i = 0; i < 5; i++) {
    const start = performance.now();
    alpha = await model.predict(original);
    timings.push(performance.now() - start);
  }
  const target = pixels(truth).filter((_, i) => i % 4 === 3);
  const cutout = segment(original, alpha);
  save(id + '-cutout', cutout);
  return { ...maskMetrics(target, alpha, size), medianMs: +timings.sort((a, b) => a - b)[2].toFixed(1) };
}

async function compareWan(id, { original, box, mask, prompt }) {
  const path = join(root, 'wan', id);
  if (!existsSync(path + '.json')) return null;
  const entry = JSON.parse(readFileSync(path + '.json', 'utf8'));
  if (entry.status !== 'SAVED') return { status: '未取得候选' };
  const jpeg = original.toBuffer('image/jpeg', 97);
  const request = buildWanRequest(jpeg, box, prompt);
  if (entry.digest !== createHash('sha256').update(JSON.stringify(request)).digest('hex')) {
    throw new Error('样图或请求与保存记录不匹配，不能复用结果。');
  }
  const candidate = await readPixels(readFileSync(path + '.result'));
  const source = pixels(original);
  const strict = compositeSelection(source, candidate, mask);
  const output = raster(strict);
  save(id + '-raw', raster(candidate));
  save(id + '-strict', output);
  const verified = await readPixels(readFileSync(join(out, id + '-strict.png')));
  const check = editMetrics(source, verified, mask);
  if (check.changedOutside || !Buffer.from(strict).equals(Buffer.from(verified))) throw new Error('PNG 回读校验失败。');
  return {
    elapsedMs: entry.elapsedMs, imageCount: entry.imageCount,
    raw: editMetrics(source, candidate, mask),
    // 单独与真正发出的 JPEG 解码结果比较，排除本地首次编码引入的偏差。
    againstJpeg: editMetrics(await readPixels(jpeg), candidate, mask),
    strict: check,
  };
}

const start = performance.now();
const model = await openSegmenter();
const report = { cpu: cpus()[0].model, threads: 2, initMs: Math.round(performance.now() - start), cases: [] };
try {
  await model.predict(prepare(samples[0]).original);
  for (const sample of samples) {
    const { id, name } = sample;
    const input = prepare(sample);
    const { original, truth, rect, layer, view, box, mask, prompt } = input;
    save(id + '-input', original);
    save(id + '-truth', truth);
    const segmentation = await benchmark(model, original, truth, id);
    const wan = await compareWan(id, input);
    const selected = mask.reduce((count, value) => count + Number(value !== 0), 0);
    report.cases.push({ id, name, rect, layer, view, box, selected, prompt, segmentation, wan });
    console.log(id, segmentation.medianMs, 'ms', 'IoU', segmentation.iou.toFixed(4), '框外变化',
      wan?.raw?.changedOutside ?? '待测', '→', wan?.strict?.changedOutside ?? '待测');
  }
} finally {
  await model.close();
}
writeFileSync(join(out, 'report.json'), JSON.stringify(report, null, 2) + '\n');
console.log('报告目录', out);
