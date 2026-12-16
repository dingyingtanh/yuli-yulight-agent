import { useLayoutEffect, useRef, useState, type PointerEvent } from 'react';
import { applyMask } from './cutout';
import { brushView, paintSegment, sourcePoint } from './cutoutBrush';
import './cutoutCanvas.css';

type Point = { x: number; y: number };
type Drag = { id: number; start: Point; offset: Point };
type Stroke = { id: number; last: Point; draft: Uint8ClampedArray; changed: boolean };
type MaskedImage = { image: HTMLImageElement; mask: Uint8ClampedArray };

// 每次从原始素材重绘受影响的区域，恢复画笔不会放大原素材的透明度。大图分带处理，限制临时 RGBA 内存。
function draw(canvas: HTMLCanvasElement, image: HTMLImageElement, mask: Uint8ClampedArray,
              rect = { x: 0, y: 0, width: canvas.width, height: canvas.height }) {
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) throw new Error('无法创建修边画布');
  let visible = false;
  const { x, y, width, height } = rect;
  const rows = Math.max(1, Math.floor(262144 / width));
  for (let top = y; top < y + height; top += rows) {
    const count = Math.min(rows, y + height - top);
    ctx.clearRect(x, top, width, count);
    ctx.drawImage(image, x, top, width, count, x, top, width, count);
    const part = ctx.getImageData(x, top, width, count);
    for (let row = 0; row < count; row++) {
      const start = (top + row) * canvas.width + x;
      const pixels = part.data.subarray(row * width * 4, (row + 1) * width * 4);
      if (applyMask(pixels, mask.subarray(start, start + width))) visible = true;
    }
    ctx.putImageData(part, x, top);
  }
  return visible;
}

/** 预览与单独下载共用原素材像素。完全透明时不允许导出或采纳。 */
export function isolatedSubject(image: HTMLImageElement, mask: Uint8ClampedArray) {
  const canvas = document.createElement('canvas');
  canvas.width = image.naturalWidth;
  canvas.height = image.naturalHeight;
  if (!draw(canvas, image, mask)) throw new Error('主体已完全透明，请用恢复画笔找回部分区域。');
  return canvas;
}

/** 在原图上修边。radius 为原图像素，zoom 为适配倍率，mask 每像素一字节。每笔松手后只交付一次新蒙版。 */
export function CutoutCanvas({ image, mask, brush, radius, zoom, disabled, onStroke }: MaskedImage & {
  brush: 'erase' | 'restore' | 'pan';
  radius: number;
  zoom: number;
  disabled: boolean;
  onStroke: (next: Uint8ClampedArray) => void;
}) {
  const host = useRef<HTMLDivElement>(null);
  const canvas = useRef<HTMLCanvasElement>(null);
  const cursor = useRef<HTMLSpanElement>(null);
  const active = useRef<Drag | Stroke | null>(null);
  const displayed = useRef<MaskedImage | null>(null);
  const [frame, setFrame] = useState({ width: 1, height: 1 });
  const [offset, setOffset] = useState({ x: 0, y: 0 });
  const size = { width: image.naturalWidth, height: image.naturalHeight };
  const { scale, ...view } = brushView(frame, size, zoom, offset);

  useLayoutEffect(() => {
    const observer = new ResizeObserver(([entry]) => {
      const { width, height } = entry.contentRect;
      if (width && height) setFrame({ width, height });
    });
    observer.observe(host.current!);
    return () => observer.disconnect();
  }, []);

  useLayoutEffect(() => {
    if (zoom === 1) setOffset({ x: 0, y: 0 });
  }, [zoom]);

  useLayoutEffect(() => {
    if (displayed.current?.image === image && displayed.current.mask === mask) return;
    draw(canvas.current!, image, mask);
    displayed.current = { image, mask };
  }, [image, mask]);

  function cancel() {
    const current = active.current;
    active.current = null;
    if (cursor.current) cursor.current.hidden = true;
    if (!current) return;
    if ('offset' in current) setOffset(current.offset);
    else if (current.changed && canvas.current) draw(canvas.current, image, mask);
    if (host.current?.hasPointerCapture(current.id)) host.current.releasePointerCapture(current.id);
  }

  // 取消手势只丢弃本笔临时值。Escape 优先取消笔划，避免同时关闭抠图窗口。
  useLayoutEffect(() => {
    function escape(event: KeyboardEvent) {
      if (event.key !== 'Escape' || !active.current) return;
      event.preventDefault();
      event.stopPropagation();
      cancel();
    }
    window.addEventListener('keydown', escape, true);
    window.addEventListener('blur', cancel);
    return () => {
      window.removeEventListener('keydown', escape, true);
      window.removeEventListener('blur', cancel);
      cancel();
    };
  }, [mask, image, disabled, brush, radius, zoom, frame]);

  function move(event: PointerEvent<HTMLDivElement>) {
    const current = active.current;
    if (disabled || !event.isPrimary || (current && current.id !== event.pointerId)) return;
    const point = { x: event.clientX, y: event.clientY };
    if (current && 'offset' in current) {
      setOffset({
        x: current.offset.x + (point.x - current.start.x) / scale,
        y: current.offset.y + (point.y - current.start.y) / scale,
      });
      return;
    }
    if (brush === 'pan') return;
    const target = canvas.current!;
    const to = sourcePoint(point, target.getBoundingClientRect(), size);
    const ring = cursor.current!;
    ring.hidden = to.x < 0 || to.x >= size.width || to.y < 0 || to.y >= size.height;
    ring.style.left = view.left + to.x * scale + 'px';
    ring.style.top = view.top + to.y * scale + 'px';
    if (!current) return;
    // 快速斜划时分段刷新，避免一笔横穿大图需要读取整张画布。
    const from = current.last;
    const dx = to.x - from.x, dy = to.y - from.y;
    const span = Math.min(Math.abs(dx), Math.abs(dy));
    const steps = Math.min(64, Math.max(1, Math.ceil(span / Math.max(128, radius * 2))));
    for (let i = 1; i <= steps; i++) {
      const end = i === steps ? to : { x: from.x + dx * i / steps, y: from.y + dy * i / steps };
      const region = paintSegment(current.draft, size.width, current.last, end, radius, brush);
      current.last = end;
      if (region) {
        current.changed = true;
        draw(target, image, current.draft, region);
      }
    }
  }

  function begin(event: PointerEvent<HTMLDivElement>) {
    if (disabled || active.current || !event.isPrimary || event.button !== 0) return;
    const id = event.pointerId;
    const start = { x: event.clientX, y: event.clientY };
    if (brush === 'pan') {
      // 从当前已被边界约束的位置开始，下一次拖动不会因为上次越界而产生空行程。
      const x = (view.left - (frame.width - view.width) / 2) / scale;
      const y = (view.top - (frame.height - view.height) / 2) / scale;
      active.current = { id, start, offset: { x, y } };
    } else {
      if (event.target !== canvas.current) return;
      const last = sourcePoint(start, canvas.current!.getBoundingClientRect(), size);
      active.current = { id, last, draft: mask.slice(), changed: false };
    }
    event.currentTarget.setPointerCapture(id);
    move(event);
  }

  function finish(event: PointerEvent<HTMLDivElement>) {
    const current = active.current;
    if (!current || current.id !== event.pointerId) return;
    move(event);
    active.current = null;
    if (event.pointerType === 'touch' && cursor.current) cursor.current.hidden = true;
    if ('draft' in current && current.changed) {
      displayed.current = { image, mask: current.draft };
      onStroke(current.draft);
    }
  }

  function interrupt(event: PointerEvent<HTMLDivElement>) {
    if (active.current?.id === event.pointerId) cancel();
  }

  return <div className="cutout-editor" ref={host} data-brush={brush} aria-disabled={disabled}
    onPointerDown={begin} onPointerMove={move} onPointerUp={finish}
    onPointerCancel={interrupt} onLostPointerCapture={interrupt}
    onPointerLeave={() => { cursor.current!.hidden = true; }}>
    <canvas ref={canvas} aria-label="主体修边画布" width={size.width} height={size.height} style={view} />
    <span ref={cursor} hidden aria-hidden="true" style={{ width: radius * scale * 2, height: radius * scale * 2 }} />
  </div>;
}
