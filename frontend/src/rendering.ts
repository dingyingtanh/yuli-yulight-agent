import { assetContent } from './api';
import { backgroundFit } from './cutout';
import { geometry, layerMatrix } from './geometry';
import { encodeCanvas, exportName, exportSizeError, type ExportFormat } from './imageExport';
import type { CanvasDocument, Layer, Project } from './types';

/** 读取当前账号有权访问的原始素材。取消合成时同时中止当前图片加载。 */
export function loadImage(assetId: string, signal?: AbortSignal) {
  return new Promise<HTMLImageElement>((resolve, reject) => {
    signal?.throwIfAborted();
    const image = new window.Image();
    function abort() {
      image.removeAttribute('src');
      reject(signal?.reason);
    }
    signal?.addEventListener('abort', abort, { once: true });
    image.onload = () => {
      signal?.removeEventListener('abort', abort);
      resolve(image);
    };
    image.onerror = () => {
      signal?.removeEventListener('abort', abort);
      reject(new Error('图片加载失败，请重新登录或刷新页面'));
    };
    image.src = assetContent(assetId);
  });
}

function drawLayer(ctx: CanvasRenderingContext2D, layer: Layer, image: HTMLImageElement | HTMLCanvasElement) {
  ctx.save();
  // 与 Konva 一样一次传入矩阵，保留外层缩放及半透明边缘的亚像素位置。
  ctx.transform(...layerMatrix(geometry(layer)));
  ctx.globalAlpha = layer.opacity ?? 1;
  ctx.drawImage(image, 0, 0);
  ctx.restore();
}

function createSurface(width: number, height: number) {
  const error = exportSizeError({ width, height });
  if (error) throw new Error(error);
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  // 在可读回的画布合成，避免 GPU 采样对旋转后的半透明边缘引入色差。
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) throw new Error('当前浏览器无法生成画布');
  return ctx;
}

type CutoutPreview = { layerId: string; subject: HTMLCanvasElement; background?: string | HTMLImageElement };

/** 合成指定尺寸的可见图层。可在原图层位置临时预览抠图和画布背景，不改动作品快照。 */
export async function renderDocument(doc: CanvasDocument, width: number, height: number, signal?: AbortSignal,
                                     cutout?: CutoutPreview) {
  signal?.throwIfAborted();
  const ctx = createSurface(width, height);
  ctx.scale(width / doc.width, height / doc.height);
  const layers = doc.layers.filter((layer) => layer.visible && (layer.opacity ?? 1) > 0);
  // 从底到顶逐层读取，复制的图层复用素材，最后一次绘制后释放引用。
  const last = new Map(layers.map((layer) => [layer.assetId, layer]));
  const images = new Map<string, HTMLImageElement>();
  for (const layer of layers) {
    if (cutout?.layerId === layer.id) {
      const bg = cutout.background;
      if (typeof bg === 'string') {
        ctx.fillStyle = bg;
        ctx.fillRect(0, 0, doc.width, doc.height);
      } else if (bg) {
        const rect = backgroundFit({ width: bg.naturalWidth, height: bg.naturalHeight }, doc);
        ctx.drawImage(bg, rect.x, rect.y, rect.width, rect.height);
      }
      drawLayer(ctx, layer, cutout.subject);
      continue;
    }
    const image = images.get(layer.assetId) ?? await loadImage(layer.assetId, signal);
    signal?.throwIfAborted();
    drawLayer(ctx, layer, image);
    if (last.get(layer.assetId) === layer) images.delete(layer.assetId);
    else images.set(layer.assetId, image);
  }
  return ctx.canvas;
}

/** JPEG 需要不透明底色。单独合成，切回 PNG 或 WebP 时仍保留原透明像素。 */
export function withBackground(source: HTMLCanvasElement, color: string) {
  const ctx = createSurface(source.width, source.height);
  ctx.fillStyle = color;
  ctx.fillRect(0, 0, source.width, source.height);
  ctx.drawImage(source, 0, 0);
  return ctx.canvas;
}

/** 下载已经校验类型的编码结果，文件名取自本次导出的作品快照。 */
export function downloadImage(blob: Blob, title: string, format: ExportFormat) {
  const href = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = href;
  link.download = exportName(title, format);
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(href), 1000);
}

/** 按原尺寸快捷导出 PNG。工作区关闭时可通过 signal 中止加载并阻止迟到的下载。 */
export async function exportPng(project: Project, signal?: AbortSignal) {
  const { width, height } = project.document;
  const canvas = await renderDocument(project.document, width, height, signal);
  const blob = await encodeCanvas(canvas, 'PNG', 100);
  if (!signal?.aborted) downloadImage(blob, project.title, 'PNG');
}
