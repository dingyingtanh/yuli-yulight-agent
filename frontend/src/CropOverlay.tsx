import type Konva from 'konva';
import { useEffect, useRef } from 'react';
import { Circle, Group, Line, Rect } from 'react-konva';
import { cropCorner, isValidCrop, moveCrop, resizeCrop, type CropBounds, type CropCorner,
  type CropRatio, type CropRect } from './crop';
import type { LayerGeometry } from './geometry';

type CropOverlayProps = {
  rect: CropRect;
  bounds: CropBounds;
  ratio: CropRatio;
  onChange: (rect: CropRect) => void;
  viewScale: number;
  layer?: LayerGeometry;
};

const corners = ['nw', 'ne', 'se', 'sw'] as const;
const cursors = ['ew-resize', 'nwse-resize', 'ns-resize', 'nesw-resize'];
const accent = '#d2f184';
const shade = 'rgba(8, 12, 10, .62)';

/** 在画布坐标系中显示裁剪框。传入 layer 时框和边界使用原图像素，拖动只更新本地选框。 */
export function CropOverlay({ rect, bounds, ratio, onChange, viewScale, layer }: CropOverlayProps) {
  const scaleX = layer?.scaleX ?? 1;
  const scaleY = layer?.scaleY ?? 1;
  const pixelX = viewScale * Math.abs(scaleX);
  const pixelY = viewScale * Math.abs(scaleY);
  const valid = pixelX > 0 && pixelY > 0 && isValidCrop(rect, bounds, ratio);
  const container = useRef<HTMLDivElement | null>(null);
  useEffect(() => () => {
    if (container.current) container.current.style.cursor = '';
  }, [valid]);

  if (!valid) return null;
  const { x, y, width, height } = rect;
  const right = x + width;
  const bottom = y + height;
  const screenWidth = width * pixelX;
  const screenHeight = height * pixelY;
  const rotation = layer?.rotation ?? 0;
  const radius = Math.min(5.5, Math.max(2.5, Math.min(screenWidth, screenHeight) / 4));

  function cursor(value: string) {
    return (event: Konva.KonvaEventObject<MouseEvent>) => {
      const element = event.target.getStage()?.container();
      if (element) {
        element.style.cursor = value;
        container.current = element;
      }
    };
  }

  function drag(event: Konva.KonvaEventObject<DragEvent>, corner?: CropCorner) {
    event.cancelBubble = true;
    // Konva 已将指针位移反变换到父组的局部坐标，这里不能再除以视口或图层缩放。
    const point = event.target.position();
    const next = corner ? resizeCrop(rect, bounds, ratio, corner, point, scaleX, scaleY)
      : moveCrop(rect, bounds, point);
    // 即使越界后选框未变，也要把拖动节点放回边界。
    event.target.position(corner ? cropCorner(next, corner) : { x: next.x, y: next.y });
    if (x !== next.x || y !== next.y || width !== next.width || height !== next.height) onChange(next);
  }

  return <Group x={layer?.x ?? 0} y={layer?.y ?? 0} rotation={rotation} scaleX={scaleX} scaleY={scaleY}
    onMouseLeave={cursor('')}>
    <Group listening={false}>
      <Rect width={bounds.width} height={y} fill={shade} />
      <Rect y={bottom} width={bounds.width} height={bounds.height - bottom} fill={shade} />
      <Rect y={y} width={x} height={height} fill={shade} />
      <Rect x={right} y={y} width={bounds.width - right} height={height} fill={shade} />
      <Rect {...rect} stroke="#152014" strokeWidth={3.5} strokeScaleEnabled={false} />
      {[1, 2].map((i) => <Group key={i}>
        {screenWidth >= 48 && <Line points={[x + width * i / 3, y, x + width * i / 3, bottom]}
          stroke="rgba(255, 255, 255, .68)" strokeWidth={1} strokeScaleEnabled={false} />}
        {screenHeight >= 48 && <Line points={[x, y + height * i / 3, right, y + height * i / 3]}
          stroke="rgba(255, 255, 255, .68)" strokeWidth={1} strokeScaleEnabled={false} />}
      </Group>)}
    </Group>
    <Rect {...rect} fill="transparent" stroke={accent} strokeWidth={1.5} strokeScaleEnabled={false}
      draggable onMouseEnter={cursor('move')} onDragMove={(event) => drag(event)} />
    {corners.map((corner, index) => {
      const direction = Math.round(rotation / 45) + (index % 2 === 0 ? 1 : 3);
      return <Circle key={corner} {...cropCorner(rect, corner)} scaleX={1 / pixelX} scaleY={1 / pixelY}
        radius={radius} fill={accent} stroke="#152014" strokeWidth={1.5} hitStrokeWidth={radius * 2.5}
        draggable onMouseEnter={cursor(cursors[(direction % 4 + 4) % 4])} onDragMove={(event) => drag(event, corner)} />;
    })}
  </Group>;
}
