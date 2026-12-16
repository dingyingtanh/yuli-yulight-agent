import { createCanvas, ImageData } from '@napi-rs/canvas';
import { fileURLToPath } from 'node:url';
import { layerMatrix } from '../../src/geometry.ts';
import { cases } from './fixtures.mjs';
import { mapSelection } from './selection.ts';

export const root = fileURLToPath(new URL('../../../.build/selection/', import.meta.url));
export const size = 768;
export const samples = cases;
const tasks = {
  hair: [218, 369, 93, 102, '把框内金色耳环换成蓝宝石耳坠，保持发丝、脸部和画风不变。'],
  glass: [299, 70, 170, 123, '将框内香水瓶的金色瓶盖改成银色金属瓶盖，保持透明瓶身、文字和背景不变。'],
  clutter: [294, 296, 197, 198, '将框内闹钟的时针和分针改成亮蓝色，保留原来的时间和表盘样式。'],
  package: [256, 330, 215, 163, '将框内茶盒上的叶子图案替换成一枚橙子插画，保留所有包装文字和版式。'],
  rotated: [298, 304, 172, 172, '将框内的相机镜片改成紫色镀膜，保留镜片高光、其他部件和背景。'],
};

/** 从固定场景绘制不透明原图及独立主体真值，任何路径参数和用户素材都不参与绘制。 */
export function prepare(sample) {
  const original = createCanvas(size, size);
  const truth = createCanvas(size, size);
  const ctx = original.getContext('2d');
  sample.background(ctx);
  sample.subject(truth.getContext('2d'));
  ctx.drawImage(truth, 0, 0);
  const rotated = sample.id === 'rotated';
  const layer = { x: 94, y: 35, rotation: rotated ? 30 : 0, scaleX: rotated ? 1.2 : 1, scaleY: rotated ? 0.9 : 1 };
  const view = { x: 81, y: 64, scale: 0.625 };
  const [a, b, c, d, tx, ty] = layerMatrix(layer);
  const [x, y, width, height, prompt] = tasks[sample.id];
  // 旋转图层用屏幕上的正方形框住镜头中心，传给模型的是原素材及其外接框。
  const rect = {
    x: view.x + view.scale * (tx + a * (x + width / 2) + c * (y + height / 2) - width / 2),
    y: view.y + view.scale * (ty + b * (x + width / 2) + d * (y + height / 2) - height / 2),
    width: width * view.scale, height: height * view.scale,
  };
  const { box, mask } = mapSelection(rect, view, layer, { width: size, height: size });
  return { original, truth, rect, layer, view, box, mask, prompt };
}

/** 读取完整 RGBA，拒绝将尺寸有偏差的结果直接当成原图像素。 */
export function pixels(canvas) {
  if (canvas.width !== size || canvas.height !== size) throw new RangeError('候选尺寸与原图不符。');
  return canvas.getContext('2d').getImageData(0, 0, size, size).data;
}

/** 由原图大小的像素缓冲区生成画布，仅用于实验结果展示。 */
export function raster(data) {
  const canvas = createCanvas(size, size);
  canvas.getContext('2d').putImageData(new ImageData(data, size, size), 0, 0);
  return canvas;
}
