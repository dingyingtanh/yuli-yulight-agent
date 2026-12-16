import { Brush, Download, Eraser, Hand, Image, PaintBucket, Redo2, Scissors, SquareDashed, Undo2, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { api, ApiError, requestKey } from './api';
import { cutoutBlock } from './cutout';
import { useCutout } from './cutout/useCutout';
import { usePreview } from './cutout/usePreview';
import { CutoutCanvas, isolatedSubject } from './CutoutCanvas';
import { encodeCanvas } from './imageExport';
import { existingImages } from './projects';
import { downloadImage } from './rendering';
import type { Layer, Project } from './types';
import './cutoutDialog.css';

type Background = 'transparent' | 'solid' | 'image';
type BrushTool = 'erase' | 'restore' | 'pan';
const colors = ['#ffffff', '#f6ebdc', '#d1dfd1', '#adcfe6', '#252b32'];

/** 对打开时选中的图层进行本地抠图。只在用户确认时提交蒙版，作品过期后禁用写入。 */
export function CutoutDialog({ project, layer, projects, busy, stale, onClose, onInvalid, onSaved }: {
  project: Project;
  layer: Layer;
  projects: Project[];
  busy: boolean;
  stale: boolean;
  onClose: () => void;
  onInvalid: (cause: ApiError) => void;
  onSaved: (project: Project) => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [editing, setEditing] = useState(false);
  const [brush, setBrush] = useState<BrushTool>('erase');
  const [radius, setRadius] = useState(20);
  const [zoom, setZoom] = useState(1);
  const [background, setBackground] = useState<Background>('transparent');
  const [color, setColor] = useState(colors[0]);
  const [images] = useState(() => existingImages(project, projects, layer));
  const [assetId, setAssetId] = useState(images[0]?.[0]);
  const [failure, setFailure] = useState<string>();
  const [saving, setSaving] = useState(false);
  const [exporting, setExporting] = useState(false);
  const submission = useRef<{ key: string; pending: boolean } | undefined>(undefined);
  const editor = useCutout(layer.assetId, stale);
  const { image, mask } = editor;
  const solid = background === 'solid' ? color : undefined;
  const photo = background === 'image' ? assetId : undefined;
  const noImage = background === 'image' && !photo;
  const preview = usePreview(project, layer.id, image, editing || noImage || stale ? undefined : mask, solid, photo);
  const blocked = cutoutBlock(layer, project.document.layers.length, background !== 'transparent');
  const locked = saving || exporting;
  const disabled = locked || stale || busy;
  const error = stale ? '作品已更新，请关闭窗口，重新选择图层。' : failure ?? preview.error;

  useEffect(() => { dialog.current?.showModal(); }, []);
  useEffect(() => {
    submission.current = undefined;
    setFailure(undefined);
  }, [mask, background, solid, photo]);

  async function save() {
    if (disabled || blocked || !image || !mask || !preview.ready || submission.current?.pending) return;
    const retry = !!submission.current;
    const attempt = submission.current ?? { key: requestKey(), pending: false };
    submission.current = attempt;
    attempt.pending = true;
    setSaving(true);
    setFailure(undefined);
    try {
      const choice = solid ? { color: solid } : photo ? { assetId: photo } : undefined;
      const next = await api.cutout(project.id, layer.id, project.revision, image.naturalWidth, image.naturalHeight,
        mask, choice, attempt.key);
      onSaved(retry ? await api.project(next.id, AbortSignal.timeout(10_000)) : next);
    } catch (cause) {
      if (cause instanceof ApiError && (cause.status === 401 || cause.status === 404 || cause.code === 'REVISION_CONFLICT')) {
        onInvalid(cause);
      } else {
        setFailure(cause instanceof ApiError ? cause.message : '未收到保存结果。可直接重试，或刷新后核对作品。');
      }
    } finally {
      attempt.pending = false;
      setSaving(false);
    }
  }

  async function download() {
    if (!image || !mask || disabled) return;
    setExporting(true);
    setFailure(undefined);
    try {
      const blob = await encodeCanvas(isolatedSubject(image, mask), 'PNG', 100);
      downloadImage(blob, project.title + '-主体', 'PNG');
    } catch (cause) {
      setFailure(cause instanceof Error ? cause.message : '导出失败，请重试。');
    } finally { setExporting(false); }
  }

  return <dialog ref={dialog} className="delete-dialog plan-dialog cutout-dialog" aria-labelledby="cutout-title"
    onCancel={event => { if (locked) event.preventDefault(); }} onClose={onClose}>
    <header>
      <h2 id="cutout-title" className="inspector-title"><Scissors size={18} /> 主体抠图</h2>
      <small title={layer.name}>{layer.name}</small>
      <button className="icon-button" aria-label="关闭主体抠图" disabled={locked}
        onClick={() => dialog.current?.close()}><X size={18} /></button>
    </header>
    {image && mask ? <div className="plan-dialog-body">
      <div className="comparison-stage cutout-stage">
        {editing ? <CutoutCanvas image={image} mask={mask} brush={brush} radius={radius} zoom={zoom}
          disabled={disabled} onStroke={editor.stroke} /> : <>
          <div className="comparison-frame" ref={preview.frame} />
          {!preview.ready && !stale && <div className="cutout-message">
            {preview.error ? <button className="button outline" onClick={preview.retry}>重试预览</button>
              : <small role="status">{noImage ? '请先选择一张背景图片' : '正在合成预览…'}</small>}
          </div>}
        </>}
      </div>
      <fieldset className="cutout-controls" disabled={disabled}>
        <div className="cutout-switch" role="group" aria-label="查看方式">
          <button className="icon-text" aria-pressed={!editing} onClick={() => setEditing(false)}>预览效果</button>
          <button className="icon-text" aria-pressed={editing} onClick={() => setEditing(true)}>画笔修边</button>
        </div>
        {editing ? <>
          <div className="cutout-row" role="group" aria-label="修边工具">
            <button className="icon-text" aria-pressed={brush === 'erase'} onClick={() => setBrush('erase')}><Eraser size={15} />擦除</button>
            <button className="icon-text" aria-pressed={brush === 'restore'} onClick={() => setBrush('restore')}><Brush size={15} />恢复</button>
            <button className="icon-text" aria-pressed={brush === 'pan'} onClick={() => setBrush('pan')}><Hand size={15} />平移</button>
          </div>
          <label>画笔半径 <strong>{radius} px</strong>
            <input type="range" min="1" max="180" value={radius} disabled={brush === 'pan'}
              onChange={event => setRadius(Number(event.target.value))} />
          </label>
          <label>缩放 <strong>{zoom.toFixed(1)} ×</strong>
            <input type="range" min="1" max="6" step=".1" value={zoom} onChange={event => setZoom(Number(event.target.value))} />
          </label>
          <div className="cutout-row">
            <button className="icon-text" disabled={!editor.canUndo} onClick={editor.undo}><Undo2 size={15} />撤销修边</button>
            <button className="icon-text" disabled={!editor.canRedo} onClick={editor.redo}><Redo2 size={15} />重做修边</button>
            <button className="text-button" disabled={!editor.canReset} onClick={editor.reset}>重置</button>
          </div>
          <p className="quiet-copy">在原素材上修边，放大后可平移查看细节。切回预览查看图层位置和背景。</p>
        </> : <>
          <div className="cutout-row" role="group" aria-label="选择背景">
            <button className="icon-text" aria-pressed={background === 'transparent'} onClick={() => setBackground('transparent')}>
              <SquareDashed size={15} />透明</button>
            <button className="icon-text" aria-pressed={background === 'solid'} onClick={() => setBackground('solid')}>
              <PaintBucket size={15} />纯色</button>
            <button className="icon-text" aria-pressed={background === 'image'} onClick={() => setBackground('image')}>
              <Image size={15} />图片</button>
          </div>
          {solid && <div className="cutout-swatches">
            {colors.map(value => <button key={value} style={{ background: value }} aria-label={'底色 ' + value}
              aria-pressed={value === color} onClick={() => setColor(value)} />)}
            <input type="color" aria-label="自定义背景色" value={color} onChange={event => setColor(event.target.value)} />
          </div>}
          {background === 'image' && (images.length ? <label>背景素材
            <select value={assetId} onChange={event => setAssetId(event.target.value)}>
              {images.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
            </select>
          </label> : <p className="quiet-copy">暂无其他素材。可先把背景图上传为新作品，再回到这里选择。</p>)}
          <p className="quiet-copy">{background === 'transparent' ? '透明区域会露出下方可见图层。' :
            solid ? '纯色会铺满画布，作为主体下方的独立图层。' : '使用当前作品或侧栏已加载作品的原素材，居中裁切铺满画布。'}</p>
          <p className="quiet-copy">采纳后原层会隐藏，主体保留原层的位置、旋转、缩放和不透明度。可撤销。</p>
          <small>适合不透明商品。请检查发丝和复杂边缘，透明玻璃可能有残留。</small>
        </>}
        {blocked && <small role="status">{blocked}</small>}
      </fieldset>
    </div> : <div className="cutout-message cutout-loading">
      {editor.failure ? <>
        <p role="alert">{editor.failure}</p>
        <div className="cutout-row">
          <button className="button outline" disabled={disabled} onClick={editor.retry}>重新识别</button>
          {image && <button className="button primary" disabled={disabled}
            onClick={() => { editor.manual(); setEditing(true); }}>手动修边</button>}
        </div>
      </> : !stale && <>
        <p role="status">正在浏览器中识别主体…</p>
        <small>首次使用需从本站加载约 15 MiB 的模型和运行库。图片不会发送给模型服务。</small>
      </>}
    </div>}
    {error && <div className="alert" role="alert">{error}</div>}
    <footer className="delete-actions">
      {image && mask && <small>单独导出原尺寸主体 · {image.naturalWidth} × {image.naturalHeight} px</small>}
      <button className="button outline" disabled={locked} onClick={() => dialog.current?.close()}>取消</button>
      {mask && <>
        <button className="button outline" disabled={disabled} onClick={download}><Download size={15} />透明 PNG</button>
        {editing ? <button className="button primary" disabled={disabled} onClick={() => setEditing(false)}>完成修边</button>
          : <button className="button primary" disabled={disabled || !preview.ready || !!blocked}
            onClick={save}>{saving ? '正在保存…' : '采纳为图层'}</button>}
      </>}
    </footer>
  </dialog>;
}
