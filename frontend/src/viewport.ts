type Size = { width: number; height: number };
type Point = { x: number; y: number };
export type Viewport = Point & { scale: number };

/** 居中适配工作区。裁剪时放大小图的预览，给四角手柄留出操作空间。 */
export function placedViewport(view: Size, canvas: Size, cropping = false): Viewport {
  const padding = Math.min(32, view.width / 12, view.height / 12);
  const limit = cropping ? Math.max(1, 256 / Math.max(canvas.width, canvas.height)) : 1;
  const scale = Math.min((view.width - 2 * padding) / canvas.width, (view.height - 2 * padding) / canvas.height, limit);
  return {
    x: (view.width - canvas.width * scale) / 2,
    y: (view.height - canvas.height * scale) / 2,
    scale,
  };
}

export function zoomAt(previous: Viewport, scale: number, point: Point): Viewport {
  const change = scale / previous.scale;
  return {
    x: point.x - (point.x - previous.x) * change,
    y: point.y - (point.y - previous.y) * change,
    scale,
  };
}
