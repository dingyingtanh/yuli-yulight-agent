/** 按画布或图层原始像素计算比例，free 允许宽高独立调整。 */
export type CropRatio = 'free' | '1:1' | '3:4' | '9:16';
/** 可裁剪区域的像素尺寸。 */
export type CropBounds = { width: number; height: number };
/** 相对原图或画布左上角的整数像素矩形。 */
export type CropRect = CropBounds & { x: number; y: number };
/** 当前拖动的角，对角保持固定。 */
export type CropCorner = 'nw' | 'ne' | 'se' | 'sw';

type Point = { x: number; y: number };
const units = { '1:1': [1, 1], '3:4': [3, 4], '9:16': [9, 16] } as const;

/** 最大居中选框。小图放不下一个比例单位时保留全图，由 isValidCrop 禁止该比例。 */
export function fitCrop(bounds: CropBounds, ratio: CropRatio): CropRect {
  const { width, height } = bounds;
  if (ratio === 'free') return { x: 0, y: 0, width, height };
  const [w, h] = units[ratio];
  const count = Math.floor(Math.min(width / w, height / h));
  if (count < 1) return { x: 0, y: 0, width, height };
  return {
    x: Math.floor((width - count * w) / 2), y: Math.floor((height - count * h) / 2),
    width: count * w, height: count * h,
  };
}

/** 校验像素坐标、图像边界和精确宽高比。任一条件不符时不可提交裁剪。 */
export function isValidCrop(rect: CropRect, bounds: CropBounds, ratio: CropRatio): boolean {
  const { x, y, width, height } = rect;
  if (![x, y, width, height, bounds.width, bounds.height].every(Number.isSafeInteger)
      || x < 0 || y < 0 || width < 1 || height < 1
      || x + width > bounds.width || y + height > bounds.height) return false;
  if (ratio === 'free') return true;
  const [w, h] = units[ratio];
  return width % w === 0 && height % h === 0 && width / w === height / h;
}

function clampPixel(value: number, low: number, high: number) {
  return Math.min(high, Math.max(low, Math.round(value)));
}

/** 在原始像素边界内平移有效选框，point 为新左上角。 */
export function moveCrop(rect: CropRect, bounds: CropBounds, point: Point): CropRect {
  return {
    ...rect,
    x: clampPixel(point.x, 0, bounds.width - rect.width),
    y: clampPixel(point.y, 0, bounds.height - rect.height),
  };
}

/** 返回选框指定角的原始像素坐标。 */
export function cropCorner(rect: CropRect, corner: CropCorner): Point {
  return {
    x: corner.endsWith('w') ? rect.x : rect.x + rect.width,
    y: corner.startsWith('n') ? rect.y : rect.y + rect.height,
  };
}

/** 拖动有效选框的一角到局部坐标 point。固定比例时按屏幕距离选取最近的整数倍。 */
export function resizeCrop(rect: CropRect, bounds: CropBounds, ratio: CropRatio, corner: CropCorner,
  point: Point, scaleX = 1, scaleY = 1): CropRect {
  const west = corner.endsWith('w');
  const north = corner.startsWith('n');
  const anchorX = west ? rect.x + rect.width : rect.x;
  const anchorY = north ? rect.y + rect.height : rect.y;
  const maxWidth = west ? anchorX : bounds.width - anchorX;
  const maxHeight = north ? anchorY : bounds.height - anchorY;
  const dx = west ? anchorX - point.x : point.x - anchorX;
  const dy = north ? anchorY - point.y : point.y - anchorY;
  let width = clampPixel(dx, 1, maxWidth);
  let height = clampPixel(dy, 1, maxHeight);
  if (ratio !== 'free') {
    const [w, h] = units[ratio];
    // 把拖动向量投影到屏幕上的比例对角线，非等比缩放时两轴的一个像素并不等长。
    const sx = w * scaleX;
    const sy = h * scaleY;
    const distance = (dx * scaleX * sx + dy * scaleY * sy) / (sx * sx + sy * sy);
    const count = clampPixel(distance, 1, Math.floor(Math.min(maxWidth / w, maxHeight / h)));
    width = count * w;
    height = count * h;
  }
  return { x: west ? anchorX - width : anchorX, y: north ? anchorY - height : anchorY, width, height };
}
