type Point = { x: number; y: number };
type Size = { width: number; height: number };

/** zoom 为相对适配倍率，平移量使用原图像素。较短的一边保持居中，拖动时不让画布露出空白。 */
export function brushView(frame: Size, image: Size, zoom: number, offset: Point) {
  const scale = Math.min(frame.width / image.width, frame.height / image.height) * zoom;
  const width = image.width * scale, height = image.height * scale;
  function position(space: number, delta: number) {
    return space >= 0 ? space / 2 : Math.max(space, Math.min(0, space / 2 + delta * scale));
  }
  return { left: position(frame.width - width, offset.x), top: position(frame.height - height, offset.y), width, height, scale };
}

/** 用画布的实际 CSS 边界将客户端指针位置还原为素材坐标。越界位置保留至画笔裁切。 */
export function sourcePoint(client: Point, bounds: Size & { left: number; top: number }, image: Size) {
  return {
    x: (client.x - bounds.left) * image.width / bounds.width,
    y: (client.y - bounds.top) * image.height / bounds.height,
  };
}

/**
 * 在本笔独占的单通道蒙版副本上画圆头线段，返回需要更新的原图区域。无变化时不返回区域。
 * 按像素中心到线段的最短距离覆盖，保留一像素抗锯齿边缘，反复经过同一点不增加边缘浓度。
 */
export function paintSegment(draft: Uint8ClampedArray, width: number, from: Point, to: Point, radius: number,
                             brush: 'erase' | 'restore') {
  const x = Math.max(0, Math.floor(Math.min(from.x, to.x) - radius));
  const y = Math.max(0, Math.floor(Math.min(from.y, to.y) - radius));
  const right = Math.min(width, Math.ceil(Math.max(from.x, to.x) + radius));
  const bottom = Math.min(draft.length / width, Math.ceil(Math.max(from.y, to.y) + radius));
  const dx = to.x - from.x, dy = to.y - from.y;
  const squared = dx * dx + dy * dy;
  let changed = false;
  for (let v = y; v < bottom; v++) {
    for (let u = x; u < right; u++) {
      const px = u + 0.5 - from.x, py = v + 0.5 - from.y;
      const t = squared ? Math.max(0, Math.min(1, (px * dx + py * dy) / squared)) : 0;
      const distance = Math.sqrt((px - t * dx) ** 2 + (py - t * dy) ** 2);
      const alpha = Math.round(Math.min(1, radius + 0.5 - distance) * 255);
      if (alpha <= 0) continue;
      const i = v * width + u;
      const next = brush === 'erase' ? Math.min(draft[i], 255 - alpha) : Math.max(draft[i], alpha);
      if (next === draft[i]) continue;
      draft[i] = next;
      changed = true;
    }
  }
  if (changed) return { x, y, width: right - x, height: bottom - y };
}
