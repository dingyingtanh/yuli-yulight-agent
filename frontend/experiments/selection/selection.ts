import { layerMatrix, type LayerGeometry } from '../../src/geometry.ts';
import { exportSizeError } from '../../src/imageExport.ts';
import type { Viewport } from '../../src/viewport.ts';

type Size = { width: number; height: number };
type Rect = Size & { x: number; y: number };

/**
 * 把屏幕坐标选框映射到原图。size 为素材原始尺寸，viewport 和 layer 按编辑器实际变换传入。
 * 选框与返回的像素外接框均含左上边、不含右下边。mask 按原图行优先排列，命中为 255，其余为 0。
 * 本地计算，不读取素材或调用模型。尺寸超限、变换无效或未选中像素中心时抛出 RangeError。
 */
export function mapSelection(rect: Rect, viewport: Viewport, layer: LayerGeometry, size: Size) {
  const error = exportSizeError(size);
  if (error) throw new RangeError(error);
  const right = rect.x + rect.width;
  const bottom = rect.y + rect.height;
  if (![rect.x, rect.y, right, bottom].every(Number.isFinite) || right <= rect.x || bottom <= rect.y) {
    throw new RangeError('选区需要有效的位置和正宽高。');
  }

  const { scale } = viewport;
  const rotation = layer.rotation % 360;
  let [a, b, c, d, tx, ty] = layerMatrix({ ...layer, rotation });
  // 直角旋转时消除 sin(π) 等浮点残差，避免正好落在边界上的像素中心被误判。
  if (rotation % 180 === 0) b = c = 0;
  else if (rotation % 90 === 0) a = d = 0;
  const determinant = a * d - b * c;
  if (![scale, viewport.x, viewport.y, tx, ty, layer.scaleX, layer.scaleY, layer.rotation, determinant].every(Number.isFinite) ||
      scale <= 0 || layer.scaleX <= 0 || layer.scaleY <= 0 || determinant <= 0) {
    throw new RangeError('视口或图层变换无效。');
  }

  // 反变换四角只用于缩小扫描范围。旋转后仅凭外接框会改到选框之外的像素。
  const { width, height } = size;
  let left = width, top = height, endX = 0, endY = 0;
  for (const screenX of [rect.x, right]) {
    for (const screenY of [rect.y, bottom]) {
      const dx = (screenX - viewport.x) / scale - tx;
      const dy = (screenY - viewport.y) / scale - ty;
      const x = (d * dx - c * dy) / determinant;
      const y = (a * dy - b * dx) / determinant;
      left = Math.min(left, Math.floor(x));
      top = Math.min(top, Math.floor(y));
      endX = Math.max(endX, Math.ceil(x));
      endY = Math.max(endY, Math.ceil(y));
    }
  }

  const mask = new Uint8Array(width * height);
  const box: [number, number, number, number] = [width, height, 0, 0];
  for (let y = Math.max(0, top); y < Math.min(endY, height); y++) {
    for (let x = Math.max(0, left); x < Math.min(endX, width); x++) {
      const sx = viewport.x + scale * (tx + a * (x + 0.5) + c * (y + 0.5));
      const sy = viewport.y + scale * (ty + b * (x + 0.5) + d * (y + 0.5));
      if (sx < rect.x || sx >= right || sy < rect.y || sy >= bottom) continue;
      mask[y * width + x] = 255;
      box[0] = Math.min(box[0], x);
      box[1] = Math.min(box[1], y);
      box[2] = Math.max(box[2], x + 1);
      box[3] = Math.max(box[3], y + 1);
    }
  }
  if (box[2] === 0) throw new RangeError('选框未覆盖图层中的任何像素中心。');
  return { box, mask };
}

/**
 * 从同尺寸候选图中仅替换蒙版内的 RGBA，返回独立缓冲区，保留选区外透明像素的原始颜色值。
 * 调用方需先核对候选宽高与原图一致。数据长度不匹配或蒙版非二值时抛出 RangeError。
 */
export function compositeSelection(original: Uint8ClampedArray, candidate: Uint8ClampedArray, mask: Uint8Array) {
  if (!mask.length || mask.length > 16_000_000 || original.length !== mask.length * 4 || candidate.length !== original.length) {
    throw new RangeError('原图、候选图和蒙版的像素数量必须相同且在有效范围内。');
  }
  const output = new Uint8ClampedArray(original);
  for (let i = 0; i < mask.length; i++) {
    if (mask[i] === 0) continue;
    if (mask[i] !== 255) throw new RangeError('严格选区仅接受 0 或 255 的二值蒙版。');
    for (let channel = i * 4; channel < i * 4 + 4; channel++) output[channel] = candidate[channel];
  }
  return output;
}
