export const side = 320;
const plane = side * side;
const mean = [0.485, 0.456, 0.406];
const std = [0.229, 0.224, 0.225];

/** 按 U²-NetP 的输入约定将 320 × 320 的 RGBA 转为按通道排列的 RGB，忽略透明度。 */
export function modelInput(rgba: Uint8ClampedArray) {
  if (rgba.length !== plane * 4) throw new Error('识别输入尺寸不符');
  let peak = 1;
  for (let i = 0; i < rgba.length; i += 4) peak = Math.max(peak, rgba[i], rgba[i + 1], rgba[i + 2]);
  const tensor = new Float32Array(plane * 3);
  for (let c = 0; c < 3; c++) {
    for (let i = 0; i < plane; i++) tensor[c * plane + i] = (rgba[4 * i + c] / peak - mean[c]) / std[c];
  }
  return tensor;
}

/** 将模型首张预测图线性映射到 8 位蒙版，拒绝空白、非有限值或错误形状。 */
export function outputMask(values: Float32Array) {
  let min = Infinity, max = -Infinity;
  for (const value of values) {
    min = Math.min(min, value);
    max = Math.max(max, value);
  }
  if (values.length !== plane || !Number.isFinite(max - min) || max <= min) throw new Error('无有效蒙版');
  const mask = new Uint8ClampedArray(plane);
  for (let i = 0; i < plane; i++) mask[i] = (values[i] - min) * 255 / (max - min);
  return mask;
}
