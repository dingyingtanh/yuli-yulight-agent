import type { Layer, Project } from './types';

type Size = { width: number; height: number };
export type MaskHistory = { steps: Uint8ClampedArray[]; index: number };

/** 计算采纳需要的图层数。预览不占用图层，最终仍由服务端检查权限和当前修订。 */
export function cutoutBlock(layer: Layer, count: number, background: boolean) {
  if (layer.locked) return '请先解锁图层。';
  if (!layer.visible || layer.opacity === 0) return '请先显示图层并调高不透明度。';
  if (count >= 32) return '已达 32 层上限，可先导出透明主体。';
  if (background && count >= 31) return '主体和背景需要两个空位，可改选透明背景。';
}

/** 原地修改预览用的 RGBA 副本，蒙版和原素材的透明度相乘，返回是否还有可见内容。 */
export function applyMask(rgba: Uint8ClampedArray, mask: Uint8ClampedArray) {
  if (rgba.length !== mask.length * 4 || !mask.length) throw new RangeError('蒙版与素材尺寸不符。');
  let visible = false;
  for (let i = 0; i < mask.length; i++) {
    const offset = i * 4 + 3;
    rgba[offset] = Math.round(rgba[offset] * mask[i] / 255);
    if (rgba[offset]) visible = true;
  }
  return visible;
}

/** 按画布尺寸计算等比居中铺满的背景，不拉伸图片。 */
export function backgroundFit(source: Size, target: Size) {
  const scale = Math.max(target.width / source.width, target.height / source.height);
  const width = source.width * scale, height = source.height * scale;
  return { x: (target.width - width) / 2, y: (target.height - height) / 2, width, height };
}

/** 采纳时背景先插入、主体后插入。按新增标识查找主体，避免误选原有的上方图层。 */
export function appliedSubjectId(before: Project, next: Project) {
  const prior = new Set(before.document.layers.map(layer => layer.id));
  return next.document.layers.filter(layer => !prior.has(layer.id)).at(-1)?.id;
}

/** 每笔保留一个结果，大图按 64 MiB 限制修边历史。撤销后画新笔丢弃对应重做记录。 */
export function pushMask(history: MaskHistory, next: Uint8ClampedArray): MaskHistory {
  const max = Math.min(20, Math.floor(64 * 1024 * 1024 / next.byteLength));
  const steps = history.steps.slice(Math.max(0, history.index + 2 - max), history.index + 1);
  steps.push(next);
  return { steps, index: steps.length - 1 };
}
