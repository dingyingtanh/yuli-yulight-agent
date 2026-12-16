import { createCanvas, ImageData } from '@napi-rs/canvas';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import * as ort from 'onnxruntime-node';
import { root, size, pixels } from './samples.mjs';

const side = 320;
const plane = side * side;
const mean = [0.485, 0.456, 0.406];
const std = [0.229, 0.224, 0.225];

function resize(source, target) {
  const ctx = createCanvas(target, target).getContext('2d');
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(source, 0, 0, target, target);
  return ctx.canvas;
}

// 参照 rembg 的 U²-NetP 会话，用缩放后的最大 RGB 值归一化，再转换为 NCHW。
function input(original) {
  const rgba = resize(original, side).getContext('2d').getImageData(0, 0, side, side).data;
  let peak = 1;
  for (let i = 0; i < rgba.length; i += 4) peak = Math.max(peak, rgba[i], rgba[i + 1], rgba[i + 2]);
  const tensor = new Float32Array(plane * 3);
  for (let c = 0; c < 3; c++) {
    for (let i = 0; i < plane; i++) tensor[c * plane + i] = (rgba[4 * i + c] / peak - mean[c]) / std[c];
  }
  return new ort.Tensor('float32', tensor, [1, 3, side, side]);
}

function mask(values) {
  let min = Infinity, max = -Infinity;
  for (const v of values) {
    min = Math.min(min, v);
    max = Math.max(max, v);
  }
  if (values.length !== plane || !Number.isFinite(max - min) || max <= min) throw new Error('无有效蒙版。');
  const gray = new Uint8ClampedArray(plane * 4);
  for (let i = 0; i < plane; i++) {
    gray[i * 4] = (values[i] - min) * 255 / (max - min);
    gray[i * 4 + 3] = 255;
  }
  const ctx = createCanvas(side, side).getContext('2d');
  ctx.putImageData(new ImageData(gray, side, side), 0, 0);
  const rgba = pixels(resize(ctx.canvas, size));
  const alpha = new Uint8Array(size * size);
  for (let i = 0; i < alpha.length; i++) alpha[i] = rgba[4 * i];
  return alpha;
}

/** 仅载入固定散列的本地模型，使用两个 CPU 线程。调用方在评测后释放会话。 */
export async function openSegmenter() {
  const bytes = readFileSync(join(root, 'u2netp.onnx'));
  if (createHash('sha256').update(bytes).digest('hex') !== '309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8') {
    throw new Error('模型校验失败，请核对 rembg 的 u2netp.onnx。');
  }
  const session = await ort.InferenceSession.create(bytes, { executionProviders: ['cpu'], intraOpNumThreads: 2 });
  return {
    async predict(original) {
      const output = session.outputNames[0];
      const result = await session.run({ [session.inputNames[0]]: input(original) }, [output]);
      return mask(result[output].data);
    },
    close: () => session.release(),
  };
}
