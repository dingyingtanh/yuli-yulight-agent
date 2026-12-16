import type { Layer } from './types';

type Size = { width: number; height: number };
export type LayerGeometry = { x: number; y: number; scaleX: number; scaleY: number; rotation: number };

/** 从图层读取实际变换，旧图层按原尺寸显示。 */
export function geometry(layer: Layer): LayerGeometry {
  const { x, y, rotation, scaleX = 1, scaleY = 1 } = layer;
  return { x, y, rotation, scaleX, scaleY };
}

/** 将素材像素映射到画布。先缩放，再绕局部原点旋转，最后平移。 */
export function layerMatrix({ x, y, scaleX, scaleY, rotation }: LayerGeometry) {
  const radians = rotation * Math.PI / 180;
  const cos = Math.cos(radians);
  const sin = Math.sin(radians);
  return [scaleX * cos, scaleX * sin, -scaleY * sin, scaleY * cos, x, y] as const;
}

/** 返回变换后图层中心的画布坐标。 */
export function layerCenter(layer: LayerGeometry, size: Size) {
  const [a, b, c, d, x, y] = layerMatrix(layer);
  return { x: x + (a * size.width + c * size.height) / 2, y: y + (b * size.width + d * size.height) / 2 };
}

/** 按新绝对倍率缩放并保持画布中的中心位置。 */
export function scaleAboutCenter(layer: LayerGeometry, size: Size, scaleX: number, scaleY: number) {
  const center = layerCenter(layer, size);
  const offset = layerCenter({ ...layer, x: 0, y: 0, scaleX, scaleY }, size);
  return { ...layer, x: center.x - offset.x, y: center.y - offset.y, scaleX, scaleY };
}

/** 屏幕上距中心线 6 像素以内的轴独立吸附，不改变鼠标未接近的轴。 */
export function snapCenter(layer: LayerGeometry, size: Size, canvas: Size, viewScale: number) {
  const center = layerCenter(layer, size);
  const dx = canvas.width / 2 - center.x;
  const dy = canvas.height / 2 - center.y;
  const vertical = Math.abs(dx * viewScale) <= 6;
  const horizontal = Math.abs(dy * viewScale) <= 6;
  return { x: layer.x + (vertical ? dx : 0), y: layer.y + (horizontal ? dy : 0), vertical, horizontal };
}

/** 忽略变换过程的浮点误差和整圈旋转，避免空操作写入版本。 */
export function hasChanged(a: LayerGeometry, b: LayerGeometry) {
  return [a.x - b.x, a.y - b.y, a.scaleX - b.scaleX, a.scaleY - b.scaleY,
    Math.sin((a.rotation - b.rotation) * Math.PI / 360)].some((delta) => Math.abs(delta) > 1e-7);
}
