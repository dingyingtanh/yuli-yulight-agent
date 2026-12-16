import { useId, useLayoutEffect, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';
import { fitPreview } from './comparisonLayout';
import { cropCorner, moveCrop, resizeCrop, type CropCorner } from './crop';
import { centerRegion, createRegion, regionPoint, type RegionRect } from './region';
import { renderDocument } from './rendering';
import type { CanvasDocument, Layer } from './types';
import './regionStage.css';

const corners = ['nw', 'ne', 'sw', 'se'] as const;
type Drag = { id: number; start: { x: number; y: number }; original?: RegionRect; corner?: CropCorner };

/** 在作品快照上框选，图层变换已包含在预览中。松手或键盘操作后才调用 onChange，禁用时只读。 */
export function RegionStage({ document: doc, layer, rect, onChange, disabled }: {
  document: CanvasDocument;
  layer: Layer;
  rect?: RegionRect;
  onChange: (rect: RegionRect) => void;
  disabled: boolean;
}) {
  const frame = useRef<HTMLDivElement>(null);
  const image = useRef<HTMLDivElement>(null);
  const active = useRef<Drag | null>(null);
  const [draft, setDraft] = useState<RegionRect>();
  const [ready, setReady] = useState(false);
  const [failure, setFailure] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  const help = useId();
  const selection = draft ?? rect;
  const covered = doc.layers.slice(doc.layers.findIndex(item => item.id === layer.id) + 1)
    .some(item => item.visible && (item.opacity ?? 1) > 0);

  useLayoutEffect(() => {
    const controller = new AbortController();
    const { signal } = controller;
    const { width, height } = fitPreview(doc, 960);
    const host = image.current!;
    setReady(false);
    setFailure(undefined);
    renderDocument(doc, width, height, signal).then(canvas => {
      if (signal.aborted) return;
      canvas.setAttribute('aria-label', '框选编辑画布');
      host.replaceChildren(canvas);
      setReady(true);
    }).catch(cause => {
      if (!signal.aborted) setFailure(cause instanceof Error ? cause.message : '无法加载画布。');
    });
    return () => { controller.abort(); host.replaceChildren(); };
  }, [doc, attempt]);

  function cancel() {
    const drag = active.current;
    active.current = null;
    setDraft(undefined);
    if (drag && frame.current?.hasPointerCapture(drag.id)) frame.current.releasePointerCapture(drag.id);
  }

  useLayoutEffect(() => {
    function escape(event: globalThis.KeyboardEvent) {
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
  }, [doc, layer.id, rect, disabled]);

  function point(event: PointerEvent<HTMLDivElement>) {
    return regionPoint({ x: event.clientX, y: event.clientY }, event.currentTarget.getBoundingClientRect(), doc);
  }

  function begin(event: PointerEvent<HTMLDivElement>) {
    if (!ready || disabled || active.current || event.button !== 0 || !event.isPrimary) return;
    const start = point(event);
    if (!start) return;
    const target = event.target as HTMLElement;
    const original = target.closest('.region-box') ? rect : undefined;
    const corner = corners.find(name => name === target.dataset.corner);
    active.current = { id: event.pointerId, start, original, corner };
    event.currentTarget.focus({ preventScroll: true });
    event.currentTarget.setPointerCapture(event.pointerId);
  }

  function change(event: PointerEvent<HTMLDivElement>, finish: boolean) {
    const drag = active.current;
    if (disabled || !drag || drag.id !== event.pointerId) return;
    const { start, original, corner } = drag;
    const end = point(event);
    if (!end) return cancel();
    let next: RegionRect | undefined;
    if (!original) next = createRegion(doc, start, end);
    else {
      // 从按下时的角点和鼠标偏移量计算，拖动触控热区的边缘不会导致选框跳动。
      const anchor = corner ? cropCorner(original, corner) : original;
      const position = { x: anchor.x + end.x - start.x, y: anchor.y + end.y - start.y };
      next = corner ? resizeCrop(original, doc, 'free', corner, position) : moveCrop(original, doc, position);
    }
    if (!finish) return setDraft(next);
    cancel();
    if (next && (!rect || next.x !== rect.x || next.y !== rect.y || next.width !== rect.width || next.height !== rect.height)) {
      onChange(next);
    }
  }

  function interrupt(event: PointerEvent<HTMLDivElement>) {
    if (active.current?.id === event.pointerId) cancel();
  }

  function keyboard(event: KeyboardEvent<HTMLDivElement>) {
    if (disabled || !ready || active.current) return;
    if (event.key === 'Enter') {
      event.preventDefault();
      if (!rect) onChange(centerRegion(doc));
      return;
    }
    if (!rect) return;
    const dx = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
    const dy = event.key === 'ArrowDown' ? 1 : event.key === 'ArrowUp' ? -1 : 0;
    if (!dx && !dy) return;
    event.preventDefault();
    const x = rect.x + dx, y = rect.y + dy;
    onChange(event.shiftKey ? resizeCrop(rect, doc, 'free', 'se', { x: x + rect.width, y: y + rect.height })
      : moveCrop(rect, doc, { x, y }));
  }

  return <section className="region-stage" aria-label="画布选区">
    <div className="region-viewport">
      {failure ? <small role="alert">{failure}
        <button className="text-button" type="button" disabled={disabled} onClick={() => setAttempt(n => n + 1)}>重新加载预览</button>
      </small> : !ready && <small role="status">正在读取画布…</small>}
      <div ref={frame} className="region-frame" hidden={!ready} role="group" aria-label="调整选框"
        aria-describedby={help + ' ' + help + '-keys'} aria-disabled={disabled} tabIndex={disabled ? -1 : 0}
        style={{ width: `min(100%, ${100 * doc.width / doc.height}cqh)`, aspectRatio: doc.width / doc.height }}
        onPointerDown={begin} onPointerMove={event => change(event, false)} onPointerUp={event => change(event, true)}
        onPointerCancel={interrupt} onLostPointerCapture={interrupt} onKeyDown={keyboard}>
        <div ref={image} className="region-image" />
        {selection && <div className="region-box" aria-hidden="true" style={{
          left: selection.x / doc.width * 100 + '%', top: selection.y / doc.height * 100 + '%',
          width: selection.width / doc.width * 100 + '%', height: selection.height / doc.height * 100 + '%',
        }}>
          {corners.map(corner => <span key={corner} data-corner={corner} />)}
        </div>}
      </div>
    </div>
    <small id={help} className="region-hint">
      <output aria-live={draft ? 'off' : 'polite'}>
        {selection ? `X ${selection.x}　Y ${selection.y}　${selection.width} × ${selection.height} px` : '拖动框选，或按 Enter 创建选框'}
      </output>
      {selection && <span>拖动框内移动，拉动四角缩放</span>}
      {covered && <em>上方图层可能遮挡所选图层。</em>}
    </small>
    <small className="region-keyboard" id={help + '-keys'}>方向键移动，Shift 加方向键调整大小。按 Esc 取消本次拖动。</small>
  </section>;
}
