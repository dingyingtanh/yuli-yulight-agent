import type { CropBounds } from './crop';
import { geometry, layerMatrix } from './geometry';
import { adjustPixels, previewLayers, previewSize, type PreviewLayer } from './previewLayers';
import { loadImage } from './rendering';
import type { CanvasDocument, Step } from './types';

type Source = CropBounds & { image: HTMLCanvasElement };

function surface({ width, height }: CropBounds) {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) throw new Error('浏览器无法生成本地预览。');
  return ctx;
}

// 只在裁剪、调色时生成独立的低分辨率副本，原图和其他引用同一素材的图层不受影响。
function layerImage({ width, height, image }: Source, { crop, adjustments }: PreviewLayer) {
  if (crop.width === width && crop.height === height && !adjustments.length) return image;
  const sx = image.width / width;
  const sy = image.height / height;
  const w = Math.max(1, Math.round(crop.width * sx));
  const h = Math.max(1, Math.round(crop.height * sy));
  const ctx = surface({ width: w, height: h });
  ctx.drawImage(image, crop.x * sx, crop.y * sy, crop.width * sx, crop.height * sy, 0, 0, w, h);
  if (adjustments.length) {
    const pixels = ctx.getImageData(0, 0, w, h);
    for (const params of adjustments) adjustPixels(pixels.data, params);
    ctx.putImageData(pixels, 0, 0);
  }
  return ctx.canvas;
}

/**
 * 只读当前账号的可见素材和计划目标，返回编辑前画布及同一修订的本地预览函数。
 * render 接受原步骤或仅修改参数的步骤，参数冲突时抛出带步骤位置的错误，signal 可取消加载。
 */
export async function preparePreview(doc: CanvasDocument, steps: Step[], signal: AbortSignal) {
  const targets = new Set(steps.map((step) => step.layerId));
  const sources = new Map<string, Source>();
  for (const layer of doc.layers) {
    if (sources.has(layer.assetId)) continue;
    if ((!layer.visible || layer.opacity === 0) && !targets.has(layer.id)) continue;
    const image = await loadImage(layer.assetId, signal);
    signal.throwIfAborted();
    const size = { width: image.naturalWidth, height: image.naturalHeight };
    const ctx = surface(previewSize(size));
    ctx.drawImage(image, 0, 0, ctx.canvas.width, ctx.canvas.height);
    sources.set(layer.assetId, { ...size, image: ctx.canvas });
  }
  const size = previewSize(doc);
  function render(next: Step[]) {
    signal.throwIfAborted();
    const layers = previewLayers(doc.layers, sources, next);
    const ctx = surface(size);
    ctx.scale(size.width / doc.width, size.height / doc.height);
    for (const layer of layers) {
      if (!layer.visible || layer.opacity === 0) continue;
      const source = sources.get(layer.assetId);
      if (!source) throw new Error('缺少图层素材，请重新打开预览。');
      const image = layerImage(source, layer);
      ctx.save();
      ctx.transform(...layerMatrix(geometry(layer)));
      ctx.globalAlpha = layer.opacity ?? 1;
      ctx.drawImage(image, 0, 0, layer.crop.width, layer.crop.height);
      ctx.restore();
    }
    return ctx.canvas;
  }
  return { before: render([]), render };
}
