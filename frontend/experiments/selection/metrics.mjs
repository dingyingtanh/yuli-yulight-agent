/** 在原图网格比较两份 8 位 alpha，按透明度累加交集与并集，边界不足时不虚构误差。 */
export function maskMetrics(truth, predicted, width) {
  if (!Number.isInteger(width) || width < 1 || !truth.length || truth.length !== predicted.length || truth.length % width) {
    throw new RangeError('两张蒙版必须有相同的有效尺寸。');
  }
  const height = truth.length / width;
  let intersection = 0, union = 0, foreground = 0;
  let edges = 0, edgeDelta = 0, translucent = 0, translucentDelta = 0;
  for (let i = 0; i < truth.length; i++) {
    const alpha = truth[i], guess = predicted[i];
    intersection += Math.min(alpha, guess);
    union += Math.max(alpha, guess);
    foreground += alpha;
    const diff = Math.abs(alpha - guess);
    if (alpha > 0 && alpha < 255) {
      translucent++;
      translucentDelta += diff;
    }
    // 真值的 5×5 邻域内变化至少 32 级，才能算作边缘；透明商品的大片透光区另计。
    const x = i % width, y = Math.floor(i / width);
    let min = alpha, max = alpha;
    for (let v = Math.max(0, y - 2); v <= Math.min(height - 1, y + 2); v++) {
      for (let u = Math.max(0, x - 2); u <= Math.min(width - 1, x + 2); u++) {
        const a = truth[v * width + u];
        min = Math.min(min, a);
        max = Math.max(max, a);
      }
    }
    if (max - min >= 32) {
      edges++;
      edgeDelta += diff;
    }
  }
  return {
    iou: union ? intersection / union : null,
    retained: foreground ? intersection / foreground : null,
    edges, edgeError: edges ? edgeDelta / (255 * edges) : null,
    translucent, translucentError: translucent ? translucentDelta / (255 * translucent) : null,
  };
}

/** 按原始选区逐像素核验。任一 RGBA 通道发生变化即计数，另统计至少相差 16 级的像素。 */
export function editMetrics(original, output, mask) {
  if (!mask.length || mask.length * 4 !== original.length || original.length !== output.length) {
    throw new RangeError('图像与选区像素数量不一致。');
  }
  let outside = 0, changedOutside = 0, visibleInside = 0, visibleOutside = 0;
  for (let i = 0; i < mask.length; i++) {
    let delta = 0;
    for (let j = i * 4; j < i * 4 + 4; j++) delta = Math.max(delta, Math.abs(original[j] - output[j]));
    if (mask[i]) {
      if (delta >= 16) visibleInside++;
    } else {
      outside++;
      if (delta) changedOutside++;
      if (delta >= 16) visibleOutside++;
    }
  }
  return { outside, changedOutside, visibleOutside, visibleInside };
}
