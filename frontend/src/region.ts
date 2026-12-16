type Point = { x: number; y: number };
type Size = { width: number; height: number };

/** 作品画布的整数像素选框，左上边界包含在内，右下边界不包含在内。 */
export type RegionRect = Point & Size;

/** 把客户端坐标还原到画布。保留越界值与小数，供平移和缩放按实际位移计算。 */
export function regionPoint(client: Point, frame: Size & { left: number; top: number }, size: Size) {
  if (frame.width <= 0 || frame.height <= 0) return;
  const x = (client.x - frame.left) * size.width / frame.width;
  const y = (client.y - frame.top) * size.height / frame.height;
  if (Number.isFinite(x) && Number.isFinite(y)) return { x, y };
}

/** 双向拖动时把两端吸附到最近的画布像素边界。空选框不提交，保留先前选区。 */
export function createRegion(size: Size, from: Point, to: Point): RegionRect | undefined {
  const x = Math.max(0, Math.round(Math.min(from.x, to.x)));
  const y = Math.max(0, Math.round(Math.min(from.y, to.y)));
  const width = Math.min(size.width, Math.round(Math.max(from.x, to.x))) - x;
  const height = Math.min(size.height, Math.round(Math.max(from.y, to.y))) - y;
  if (width > 0 && height > 0) return { x, y, width, height };
}

/** 用键盘开始框选时在画布中央创建可微调的选区，每边至少一像素。 */
export function centerRegion(size: Size): RegionRect {
  const width = Math.max(1, Math.round(size.width / 3));
  const height = Math.max(1, Math.round(size.height / 3));
  return { x: Math.floor((size.width - width) / 2), y: Math.floor((size.height - height) / 2), width, height };
}
