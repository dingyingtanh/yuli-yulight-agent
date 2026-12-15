import { Focus, ImagePlus, Minus, Plus, Scan, Upload } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { Group, Image, Layer as KonvaLayer, Rect, Stage } from 'react-konva';
import { assetContent } from './api';
import type { CanvasDocument, Layer, Project } from './types';
import { placedViewport, zoomAt, type Viewport } from './viewport';

export function loadImage(assetId: string) {
  return new Promise<HTMLImageElement>((resolve, reject) => {
    const image = new window.Image();
    image.onload = () => resolve(image);
    image.onerror = () => reject(new Error('图片加载失败，请重新登录或刷新页面'));
    image.src = assetContent(assetId);
  });
}

export async function exportPng(project: Project) {
  const canvas = document.createElement('canvas');
  canvas.width = project.document.width;
  canvas.height = project.document.height;
  const ctx = canvas.getContext('2d');
  if (!ctx) throw new Error('当前浏览器无法导出画布');
  const sources = await Promise.all(project.document.layers.filter((layer) => layer.visible).map(async (layer) => ({
    layer, image: await loadImage(layer.assetId),
  })));
  for (const { layer, image } of sources) {
    ctx.save();
    ctx.translate(layer.x, layer.y);
    ctx.rotate(layer.rotation * Math.PI / 180);
    ctx.drawImage(image, 0, 0);
    ctx.restore();
  }
  const blob = await new Promise<Blob>((resolve, reject) => canvas.toBlob((result) => {
    if (result) resolve(result);
    else reject(new Error('无法生成 PNG，请降低图片分辨率后重试'));
  }, 'image/png'));
  const href = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = href;
  link.download = `${project.title.replace(/[<>:"/\\|?*]/g, '_')}.png`;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(href), 1000);
}

function CanvasLayer({ layer, selected, movable, onSelect, onMove }: {
  layer: Layer;
  selected: boolean;
  movable: boolean;
  onSelect: (id: string) => void;
  onMove: (id: string, x: number, y: number) => void;
}) {
  const [image, setImage] = useState<{ id: string; element: HTMLImageElement }>();
  useEffect(() => {
    let ignore = false;
    loadImage(layer.assetId).then((loaded) => {
      if (!ignore) setImage({ id: layer.assetId, element: loaded });
    }).catch(() => undefined);
    return () => { ignore = true; };
  }, [layer.assetId]);
  if (!layer.visible || image?.id !== layer.assetId) return null;
  return <Image image={image.element} x={layer.x} y={layer.y} rotation={layer.rotation}
    stroke={selected ? '#cced83' : undefined} strokeWidth={selected ? 1 : 0} strokeScaleEnabled={false}
    draggable={movable} onClick={() => onSelect(layer.id)} onTap={() => onSelect(layer.id)}
    onDragEnd={(event) => {
      onSelect(layer.id);
      onMove(layer.id, Math.round(event.target.x()), Math.round(event.target.y()));
      event.target.position({ x: layer.x, y: layer.y });
    }} />;
}

export function CanvasPane({ current, original, selected, onSelect, onMove, onUpload, onGenerate, busy }: {
  current?: CanvasDocument;
  original?: CanvasDocument;
  selected?: string;
  onSelect: (id: string) => void;
  onMove: (id: string, x: number, y: number) => void;
  onUpload: () => void;
  onGenerate: () => void;
  busy: boolean;
}) {
  const bay = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ width: 1, height: 1 });
  const [adjusted, setAdjusted] = useState<Viewport>();
  const [compare, setCompare] = useState(false);
  const [pan, setPan] = useState(false);

  useEffect(() => {
    const element = bay.current;
    if (!element) return;
    const observer = new ResizeObserver(([entry]) => {
      setSize({ width: Math.max(1, entry.contentRect.width), height: Math.max(1, entry.contentRect.height) });
    });
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const canvas = compare && original ? original : current;
  const fit = canvas ? placedViewport(size, canvas) : undefined;
  const view = adjusted ?? fit;
  function changeZoom(factor: number, point = { x: size.width / 2, y: size.height / 2 }) {
    if (!view || !fit) return;
    const nextScale = Math.min(Math.max(3, fit.scale), Math.max(fit.scale / 4, view.scale * factor));
    setAdjusted(zoomAt(view, nextScale, point));
  }

  return <section className="canvas-pane" aria-label="图片画布">
    <div className="canvas-top">
      <span className="canvas-label"><Scan size={15} /> 画布</span>
      <div className="canvas-actions">
        <button className="icon-text quiet" onClick={() => setPan(!pan)} disabled={!canvas} aria-pressed={pan}>平移</button>
        <button className="icon-text quiet" onClick={() => { setCompare(!compare); setAdjusted(undefined); }}
          disabled={!original || !current || original === current} aria-pressed={compare}>{compare ? '显示当前' : '编辑前'}</button>
      </div>
    </div>
    <div className={`canvas-bay${pan ? ' pan' : ''}`} ref={bay}>
      {canvas && view ? <Stage width={size.width} height={size.height} onWheel={(event) => {
        event.evt.preventDefault();
        const point = event.target.getStage()?.getPointerPosition();
        changeZoom(event.evt.deltaY > 0 ? 1 / 1.12 : 1.12, point ?? undefined);
      }}>
        <KonvaLayer>
          <Group x={view.x} y={view.y} scaleX={view.scale} scaleY={view.scale} draggable={pan}
            onDragEnd={(event) => {
              if (event.target === event.currentTarget) setAdjusted({ ...view, x: event.target.x(), y: event.target.y() });
            }}>
            <Rect width={canvas.width} height={canvas.height} fill="#212523" stroke="#4a534b" strokeScaleEnabled={false} />
            <Group clipX={0} clipY={0} clipWidth={canvas.width} clipHeight={canvas.height} listening={!pan && !compare}>
              {canvas.layers.map((layer) => <CanvasLayer key={layer.id} layer={layer} selected={!compare && layer.id === selected}
                movable={!pan && !compare && !busy} onSelect={onSelect} onMove={onMove} />)}
            </Group>
          </Group>
        </KonvaLayer>
      </Stage> : <div className="canvas-empty">
        <div className="canvas-art" aria-hidden="true"><ImagePlus size={42} strokeWidth={1.25} /></div>
        <h2>开始一幅新作品</h2>
        <p>上传一张图片，或用文字生成第一张素材。</p>
        <div className="empty-actions">
          <button className="button primary" onClick={onUpload} disabled={busy}><Upload size={16} /> 上传图片</button>
          <button className="button outline" onClick={onGenerate}>试试文生图</button>
        </div>
      </div>}
    </div>
    <div className="canvas-footer">
      <span>{canvas ? `${canvas.width} × ${canvas.height} 像素` : 'PNG / JPEG'}</span>
      <div className="zoom-controls">
        <button className="icon-button" title="缩小" aria-label="缩小" disabled={!view} onClick={() => changeZoom(1 / 1.2)}><Minus size={15} /></button>
        <output>{view ? `${Math.round(view.scale * 100)}%` : '—'}</output>
        <button className="icon-button" title="放大" aria-label="放大" disabled={!view} onClick={() => changeZoom(1.2)}><Plus size={15} /></button>
        <button className="icon-button" title="适配画布" aria-label="适配画布" disabled={!view} onClick={() => setAdjusted(undefined)}><Focus size={16} /></button>
      </div>
    </div>
  </section>;
}
