import { Focus, ImagePlus, Minus, Plus, Scan, Upload } from 'lucide-react';
import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import type Konva from 'konva';
import { Group, Image, Layer as KonvaLayer, Line, Rect, Stage, Transformer } from 'react-konva';
import { CropOverlay } from './CropOverlay';
import type { CropDraft } from './CropPanel';
import type { CropRect } from './crop';
import { geometry, hasChanged, layerCenter, snapCenter, type LayerGeometry } from './geometry';
import { loadImage } from './rendering';
import type { CanvasDocument, Layer } from './types';
import { placedViewport, zoomAt, type Viewport } from './viewport';

type Gesture = { node: Konva.Node; start: LayerGeometry; revision: number };
type Guides = { vertical: boolean; horizontal: boolean };
type Commit = (id: string, next: LayerGeometry, moveOnly: boolean) => void;

function CanvasLayer({ layer, movable, selected, onSelect, onNode, onStart, onMove, onEnd }: {
  layer: Layer;
  movable: boolean;
  selected: boolean;
  onSelect: (id: string) => void;
  onNode: (node: Konva.Image | null) => void;
  onStart: (node: Konva.Node, layer: Layer) => void;
  onMove: (node: Konva.Node) => void;
  onEnd: (node: Konva.Node, moveOnly: boolean) => void;
}) {
  const [image, setImage] = useState<{ id: string; element: HTMLImageElement }>();
  useEffect(() => {
    let ignore = false;
    loadImage(layer.assetId).then((loaded) => {
      if (!ignore) setImage({ id: layer.assetId, element: loaded });
    }).catch(() => undefined);
    return () => { ignore = true; };
  }, [layer.assetId]);
  if (image?.id !== layer.assetId) return null;
  return <Image ref={selected ? onNode : undefined} id={layer.id} image={image.element}
    {...geometry(layer)} opacity={layer.opacity ?? 1} draggable={movable && !layer.locked}
    onClick={() => onSelect(layer.id)} onTap={() => onSelect(layer.id)}
    onDragStart={(event) => onStart(event.currentTarget, layer)}
    onDragMove={(event) => onMove(event.currentTarget)}
    onDragEnd={(event) => onEnd(event.currentTarget, true)}
    onTransformStart={(event) => onStart(event.currentTarget, layer)}
    onTransformEnd={(event) => onEnd(event.currentTarget, false)} />;
}

function readGeometry(node: Konva.Node): LayerGeometry {
  // 去除 Konva 矩阵分解产生的尾差，避免边界倍率被误判为越界。
  const clean = (value: number) => Number(value.toFixed(10));
  return { x: clean(node.x()), y: clean(node.y()), scaleX: clean(node.scaleX()),
    scaleY: clean(node.scaleY()), rotation: clean(node.rotation()) % 360 };
}

// 变换框放在视图组外，锚点和旋转手柄始终使用屏幕像素，图像本身仍受画布边界裁切。
function Handles({ image, scale, transformer }: {
  image: Konva.Image;
  scale: number;
  transformer: React.RefObject<Konva.Transformer | null>;
}) {
  useLayoutEffect(() => {
    const controls = transformer.current!;
    controls.nodes([image]);
    return () => { controls.detach(); };
  }, [image, transformer]);
  return <Transformer ref={transformer} flipEnabled={false} keepRatio shiftBehavior="inverted"
    anchorSize={10} anchorCornerRadius={2} anchorFill="#eaffb8" anchorStroke="#374d25"
    borderStroke="#d2f184" borderStrokeWidth={1.25} rotateAnchorOffset={22}
    rotationSnaps={[0, 90, 180, 270]} rotationSnapTolerance={4}
    anchorStyleFunc={(anchor) => {
      anchor.hitStrokeWidth(9);
      if (anchor.hasName('rotater')) {
        anchor.cornerRadius(8);
        anchor.fill('#d2f184');
      }
    }}
    boundBoxFunc={(previous, next) => {
      const sx = next.width / (image.width() * scale);
      const sy = next.height / (image.height() * scale);
      return sx >= 0.01 && sx <= 100 && sy >= 0.01 && sy <= 100 ? next : previous;
    }} />;
}

function CenterGuides({ canvas, scale, guides }: { canvas: CanvasDocument; scale: number; guides: Guides }) {
  const { width, height } = canvas;
  const style = { stroke: '#70e9f4', strokeWidth: 1.4 / scale, dash: [6 / scale, 3 / scale], listening: false };
  return <>
    {guides.vertical && <Line points={[width / 2, 0, width / 2, height]} {...style} />}
    {guides.horizontal && <Line points={[0, height / 2, width, height / 2]} {...style} />}
  </>;
}

/** 按作品坐标预览变换或裁剪。变换松手时只提交一次，取消或修订变化时丢弃本地手势。 */
export function CanvasPane({ current, original, revision, compare, onCompare, selected, onSelect, onCommit,
  crop, onCrop, onUpload, onGenerate, busy }: {
  current?: CanvasDocument;
  original?: CanvasDocument;
  revision: number;
  compare: boolean;
  onCompare: (showOriginal: boolean) => void;
  selected?: string;
  onSelect: (id: string) => void;
  onCommit: Commit;
  crop?: CropDraft;
  onCrop: (rect: CropRect) => void;
  onUpload: () => void;
  onGenerate: () => void;
  busy: boolean;
}) {
  const bay = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ width: 1, height: 1 });
  const [adjusted, setAdjusted] = useState<Viewport>();
  const [pan, setPan] = useState(false);
  const [image, setImage] = useState<Konva.Image | null>(null);
  const [guides, setGuides] = useState<Guides>();
  const transformer = useRef<Konva.Transformer>(null);
  const gesture = useRef<Gesture | null>(null);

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
  const active = canvas?.layers.find((layer) => layer.id === selected);
  const isolated = crop?.tool === 'crop' && active ? geometry(active) : undefined;
  const editable = !pan && !compare && !busy && !crop;
  let fit = canvas ? placedViewport(size, canvas, !!crop) : undefined;
  if (crop && isolated) {
    const angle = isolated.rotation * Math.PI / 180;
    const width = crop.bounds.width * isolated.scaleX;
    const height = crop.bounds.height * isolated.scaleY;
    const { scale } = placedViewport(size, {
      width: Math.abs(width * Math.cos(angle)) + Math.abs(height * Math.sin(angle)),
      height: Math.abs(width * Math.sin(angle)) + Math.abs(height * Math.cos(angle)),
    }, true);
    const center = layerCenter(isolated, crop.bounds);
    fit = { x: size.width / 2 - center.x * scale, y: size.height / 2 - center.y * scale, scale };
  }
  const view = adjusted ?? fit;
  useLayoutEffect(() => {
    setAdjusted(undefined);
    setPan(false);
  }, [canvas?.width, canvas?.height, crop?.tool]);

  useLayoutEffect(() => {
    function cancel() {
      const current = gesture.current;
      if (!current) return;
      gesture.current = null;
      transformer.current?.stopTransform();
      current.node.stopDrag();
      current.node.setAttrs(current.start);
      setGuides(undefined);
    }
    function escape(event: KeyboardEvent) { if (event.key === 'Escape') cancel(); }
    window.addEventListener('keydown', escape);
    window.addEventListener('blur', cancel);
    window.addEventListener('pointercancel', cancel, true);
    window.addEventListener('touchcancel', cancel, true);
    return () => {
      window.removeEventListener('keydown', escape);
      window.removeEventListener('blur', cancel);
      window.removeEventListener('pointercancel', cancel, true);
      window.removeEventListener('touchcancel', cancel, true);
      cancel();
    };
  }, [revision, editable]);

  function start(node: Konva.Node, layer: Layer) {
    if (!editable || layer.locked) return;
    gesture.current = { node, start: geometry(layer), revision };
    onSelect(layer.id);
  }

  function move(node: Konva.Node) {
    if (!view || !canvas || gesture.current?.node !== node) return;
    const point = snapCenter(readGeometry(node), node.size(), canvas, view.scale);
    node.position({ x: point.x, y: point.y });
    setGuides({ vertical: point.vertical, horizontal: point.horizontal });
  }

  function finish(node: Konva.Node, moveOnly: boolean) {
    const current = gesture.current;
    if (current?.node !== node) return;
    gesture.current = null;
    setGuides(undefined);
    const next = readGeometry(node);
    node.setAttrs(current.start);
    if (editable && current.revision === revision && hasChanged(current.start, next)) {
      onCommit(node.id(), next, moveOnly);
    }
  }

  function changeZoom(factor: number, point = { x: size.width / 2, y: size.height / 2 }) {
    if (!view || !fit || gesture.current) return;
    const nextScale = Math.min(3 * Math.max(1, fit.scale), Math.max(fit.scale / 4, view.scale * factor));
    setAdjusted(zoomAt(view, nextScale, point));
  }

  return <section className="canvas-pane" aria-label="图片画布">
    <div className="canvas-top">
      <span className="canvas-label"><Scan size={15} /> {crop ? (isolated ? '裁剪图层' : '裁剪画布') : '画布'}</span>
      <div className="canvas-actions">
        <button className="icon-text quiet" onClick={() => setPan(!pan)} disabled={!canvas} aria-pressed={pan}>平移</button>
        <button className="icon-text quiet" onClick={() => { onCompare(!compare); setAdjusted(undefined); }}
          disabled={!!crop || !original || !current || original === current} aria-pressed={compare}>{compare ? '显示当前' : '编辑前'}</button>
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
            {!isolated && <Rect width={canvas.width} height={canvas.height} fill="#212523" stroke="#4a534b" strokeScaleEnabled={false} />}
            {pan && isolated && crop && <Rect {...isolated} {...crop.bounds} fill="transparent" />}
            <Group clipWidth={isolated ? undefined : canvas.width} clipHeight={isolated ? undefined : canvas.height}
              listening={!pan && !compare && !crop}>
              {canvas.layers.filter((layer) => isolated ? layer.id === selected : layer.visible).map((layer) => (
                <CanvasLayer key={layer.id} layer={layer} selected={layer.id === selected} onNode={setImage}
                  movable={editable} onSelect={onSelect} onStart={start} onMove={move} onEnd={finish} />
              ))}
            </Group>
            {guides && <CenterGuides canvas={canvas} guides={guides} scale={view.scale} />}
            {crop && <Group listening={!pan && !busy}>
              <CropOverlay layer={isolated} rect={crop.rect} bounds={crop.bounds} ratio={crop.ratio}
                viewScale={view.scale} onChange={onCrop} />
            </Group>}
          </Group>
          {editable && image && image.id() === selected && active?.visible && !active.locked &&
            <Handles image={image} scale={view.scale} transformer={transformer} />}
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
