import { ArrowDown, ArrowUp, BookmarkPlus, Copy, Crop, Eye, EyeOff, ImagePlus, Images, Layers3, LockKeyhole, LockKeyholeOpen, Move, Pencil, RotateCw, Scaling, Scan, Scissors, Search, Sparkles, SlidersHorizontal, Trash2, Upload, X } from 'lucide-react';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { assetContent } from './api';
import { fitCrop, type CropBounds } from './crop';
import type { CropDraft } from './CropPanel';
import { DocumentThumbnail } from './DocumentThumbnail';
import { geometry, hasChanged, scaleAboutCenter } from './geometry';
import { PlanDialog } from './PlanDialog';
import { describeParams, editableFields, labels, toolLabels } from './planEditing';
import { isRunActive, runLabels } from './runs';
import type { Layer, Plan, PlanChange, Project, Run, ToolId, ToolParams } from './types';
import type { ProjectListControls } from './useProjectList';

export { toolLabels };

export function Brand() {
  return <div className="brand"><div className="brand-mark"><Sparkles size={18} strokeWidth={2.25} /></div>
    <span>郁离<span className="brand-divider">/</span>图片工作室</span></div>;
}

/** 共用的作品和图层改名窗口。提交去除首尾空白的新名称，由调用方校验所属作品及修订。 */
export function RenameDialog({ kind, value, onSave, onClose, busy, stale }: {
  kind: '作品' | '图层';
  value: string;
  onSave: (name: string) => void;
  onClose: () => void;
  busy: boolean;
  stale: boolean;
}) {
  const [name, setName] = useState(value);
  const dialog = useRef<HTMLDialogElement>(null);
  const input = useRef<HTMLInputElement>(null);
  const invalid = !name.trim() || name.trim() === value || /[\u0000-\u001f\u007f-\u009f]/.test(name);
  useEffect(() => {
    dialog.current?.showModal();
    input.current?.select();
  }, []);
  return <dialog ref={dialog} className="delete-dialog rename-dialog" aria-label={`重命名${kind}`} onClose={onClose}>
    <form onSubmit={(event) => {
      event.preventDefault();
      if (busy || stale || invalid) return;
      dialog.current?.close();
      onSave(name.trim());
    }}>
      <h2 className="inspector-title">重命名{kind}</h2>
      <label className="field-label">{kind}名称
        <input type="text" ref={input} value={name} onChange={(event) => setName(event.target.value)}
          autoComplete="off" required maxLength={120} disabled={stale} />
      </label>
      {stale ? <p role="alert" className="quiet-copy">作品已更新，请关闭窗口并重新选择要改名的{kind}。</p>
        : <small>{!name.trim() ? '名称不能为空' : `${name.length} / 120`}</small>}
      <div className="delete-actions">
        <button className="button outline" type="button" onClick={() => dialog.current?.close()}>取消</button>
        <button className="button primary" disabled={busy || stale || invalid}>保存</button>
      </div>
    </form>
  </dialog>;
}

/** 列出作品，选择与删除相互独立。仅在用户确认后将选中的作品快照交给 onDelete。 */
export function ProjectSidebar({ projects, controls, current, onSelect, onDelete, onUpload, onGenerate, onLibrary, busy }: {
  projects: Project[];
  controls: ProjectListControls;
  current?: string;
  onSelect: (id: string) => void;
  onDelete: (project: Project) => void;
  onUpload: () => void;
  onGenerate: () => void;
  onLibrary: () => void;
  busy: boolean;
}) {
  const [pendingDelete, setPendingDelete] = useState<Project>();
  const dialog = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    if (pendingDelete) dialog.current?.showModal();
  }, [pendingDelete]);

  return <aside className="sidebar" aria-label="作品列表">
    <div className="sidebar-actions">
      <button className="button outline sidebar-button" onClick={onUpload} disabled={busy}><Upload size={16} /> 上传图片</button>
      <button className="button outline sidebar-button" onClick={onGenerate}><Sparkles size={16} /> 文生图</button>
      <button className="button outline sidebar-button" onClick={onLibrary} disabled={busy} aria-haspopup="dialog"><Images size={16} /> 素材库</button>
    </div>
    <h2 className="panel-heading"><Images size={15} /> 我的作品</h2>
    <div className="project-search">
      <Search size={14} />
      <input type="search" aria-label="搜索作品" placeholder="搜索作品" autoComplete="off" maxLength={120}
        disabled={!controls.initialized} value={controls.search} onChange={(event) => controls.onSearch(event.target.value)} />
      {controls.search && <button className="icon-button" aria-label="清空搜索" onClick={() => controls.onSearch('')}><X size={14} /></button>}
    </div>
    {projects.length ? <ul className="project-list">{projects.map((project) => {
      return <li key={project.id}>
        <button className="project-open" aria-current={current === project.id ? 'true' : undefined}
          title={project.title} disabled={busy} onClick={() => onSelect(project.id)}>
          <DocumentThumbnail key={project.revision} document={project.document} version={project.revision} />
          <span className="project-name">{project.title}<small>{project.document.width} × {project.document.height}</small></span>
        </button>
        <button className="icon-button project-delete" title="删除作品" aria-label={`删除作品 ${project.title}`}
          disabled={busy} onClick={() => setPendingDelete(project)}><Trash2 size={15} /></button>
      </li>;
    })}</ul> : null}
    {controls.loading ? <p className="quiet-copy sidebar-empty" role="status">正在读取作品…</p>
      : controls.failed ? <p className="quiet-copy sidebar-empty" role="alert">读取失败，<button className="text-button" onClick={controls.onRetry}>重新加载</button></p>
      : !projects.length ? <p className="quiet-copy sidebar-empty" role="status">
        {controls.search.trim() ? '没有找到匹配的作品' : '你的图片项目会显示在这里。'}</p>
      : controls.hasMore && <button className="text-button project-more" onClick={controls.onMore} disabled={busy}>加载更多作品</button>}
    {pendingDelete && <dialog ref={dialog} className="delete-dialog" aria-labelledby="delete-title"
      aria-describedby="delete-description" onClose={() => setPendingDelete(undefined)}>
      <h2 id="delete-title" className="inspector-title">删除作品？</h2>
      <div id="delete-description">
        <p className="delete-target">{pendingDelete.title}
          <small>列表第 {projects.findIndex((item) => item.id === pendingDelete.id) + 1} 项 · {pendingDelete.document.width} × {pendingDelete.document.height} 像素</small>
        </p>
        <p className="quiet-copy">作品将从「我的作品」中移除，此操作无法撤销。</p>
      </div>
      <div className="delete-actions">
        <button className="button outline" autoFocus onClick={() => dialog.current?.close()}>取消</button>
        <button className="button danger" disabled={busy} onClick={() => {
          dialog.current?.close();
          onDelete(pendingDelete);
        }}>确认删除</button>
      </div>
    </dialog>}
  </aside>;
}

export function RunStatus({ run, onCancel, onRetry, submitting = false }: {
  run?: Run;
  onCancel: () => void;
  onRetry: () => void;
  submitting?: boolean;
}) {
  if (!run) return null;
  const status = run.status?.toUpperCase();
  const active = isRunActive(status);
  const canRetry = status === 'FAILED';
  return <div className="run" role="status">
    <span className={`run-dot${active ? ' active' : ''}`} />
    <div><strong>{runLabels[status] ?? (active ? '正在读取进度' : status)}</strong>
      {!!run.totalSteps && <small>已完成 {run.completedSteps ?? 0} / {run.totalSteps} 步</small>}
      {run.message && <small>{run.message}</small>}
    </div>
    {canRetry && <button className="text-button" onClick={onRetry} disabled={submitting}>重试</button>}
    {(active || status === 'NEEDS_RECONCILIATION') &&
      <button className="text-button" onClick={onCancel} disabled={submitting}>取消</button>}
  </div>;
}

/** 为选中层生成计划，支持预览和另存参数草案。只有确认操作会提交编辑任务。 */
export function AiPanel({ project, plan, run, onPlan, onRevise, onConfirm, onCancel, onRetry, busy, locked, stale }: {
  project?: Project;
  locked?: boolean;
  plan?: Plan;
  stale: boolean;
  run?: Run;
  onPlan: (instruction: string) => void;
  onRevise: (source: Plan, changes: PlanChange[], key: string) => Promise<Plan>;
  onConfirm: () => void;
  onCancel: () => void;
  onRetry: () => void;
  busy: boolean;
}) {
  const [instruction, setInstruction] = useState('');
  const [previewId, setPreviewId] = useState<string>();
  const [revisedId, setRevisedId] = useState<string>();
  const canConfirm = plan && ['READY', 'PENDING', 'PENDING_CONFIRMATION', 'AWAITING_CONFIRMATION', 'DRAFT', 'WAITING_CONFIRMATION'].includes(plan.status.toUpperCase());
  const adjustable = plan?.steps.some((step) => editableFields[step.toolId]);
  return <div className="panel-body">
    <h2 className="inspector-title">AI 修图</h2>
    <p className="quiet-copy">描述你想做的修改，确认计划后执行。</p>
    <form onSubmit={(event) => { event.preventDefault(); if (!locked) onPlan(instruction.trim()); }} className="prompt-form">
      <label htmlFor="instruction" className="field-label">编辑指令</label>
      <textarea id="instruction" value={instruction} onChange={(event) => setInstruction(event.target.value)}
        maxLength={1200} placeholder="例如：从右侧裁掉 10%，再调亮一点" rows={4} disabled={!project} />
      {locked && <p className="quiet-copy" role="status">选中层已锁定，请到「图层与工具」解锁或选择其他图层。</p>}
      <button className="button primary full" disabled={busy || locked || !project || !instruction.trim() || !!(run && isRunActive(run.status))}>
        <Sparkles size={16} /> 生成编辑计划
      </button>
    </form>
    {!project && <p className="quiet-copy panel-note">上传图片或选中一张生成图后，即可开始编辑。</p>}
    {plan && <section className="plan" aria-label="编辑计划">
      <h3>编辑计划</h3>
      <ol>{plan.steps.map((step) => {
        const layerName = project?.document.layers.find((layer) => layer.id === step.layerId)?.name;
        return <li key={step.id}><span>{toolLabels[step.toolId] ?? step.toolId}{layerName ? ` · ${layerName}` : ''}</span>
          {Object.keys(step.params).length > 0 && <small>{describeParams(step.params)}</small>}</li>;
      })}</ol>
      {canConfirm && !run && <>
        {plan.id === revisedId && !stale && <p className="draft-saved" role="status">已保存新草案，确认后才会修改作品。</p>}
        <button className="button outline full plan-preview-open" aria-haspopup="dialog" disabled={busy || stale}
          onClick={() => setPreviewId(plan.id)}><Eye size={15} />{adjustable ? '预览与调整' : '预览计划'}</button>
        <button className="button primary full" onClick={onConfirm} disabled={busy || stale}>确认并执行</button>
        {project && previewId === plan.id && <PlanDialog project={project} plan={plan} stale={stale} busy={busy}
          onClose={() => setPreviewId(undefined)} onSave={async (changes, key) => {
            const next = await onRevise(plan, changes, key);
            setRevisedId(next.id);
            setPreviewId(undefined);
          }} />}
      </>}
      {stale && !run && <p className="quiet-copy">画布版本已更新，请重新生成计划。</p>}
    </section>}
    <RunStatus run={run} onCancel={onCancel} onRetry={onRetry} submitting={busy} />
  </div>;
}

type Field = { key: string; min?: number; max?: number };
const numberFields: Record<'transform' | 'rotate' | 'adjust' | 'move', Field[]> = {
  transform: [{ key: 'scaleX', min: 1, max: 10000 }, { key: 'scaleY', min: 1, max: 10000 }],
  rotate: [{ key: 'degrees', min: -360, max: 360 }],
  adjust: [{ key: 'brightness', min: -100, max: 100 }, { key: 'saturation', min: -100, max: 100 }],
  move: [{ key: 'x', min: -2000000, max: 2000000 }, { key: 'y', min: -2000000, max: 2000000 }],
};
const toolOptions = [
  ['transform', Scaling], ['rotate', RotateCw], ['adjust', SlidersHorizontal], ['move', Move],
] as const;

type ToolHandler = (id: string, tool: ToolId, params: ToolParams) => void;

function OpacitySlider({ layer, level = 1, onPreview, onTool, busy }: {
  layer: Layer; level?: number; onPreview: (opacity?: number) => void; onTool: ToolHandler; busy: boolean;
}) {
  const initial = layer.opacity ?? 1;
  const draft = useRef<number | null>(null);
  const cancelled = useRef(false);
  function finish(commit: boolean) {
    const value = draft.current;
    cancelled.current = !commit;
    if (value === null) return;
    draft.current = null;
    if (commit && !busy && value !== initial) onTool(layer.id, 'opacity', { opacity: value });
    else onPreview();
  }
  return <label className="opacity-control">
    <span>不透明度</span>
    <input type="range" min={0} max={100} step={1} aria-label="不透明度" disabled={busy}
      value={Math.round(level * 100)}
      onChange={(event) => {
        if (cancelled.current) return;
        draft.current = event.target.valueAsNumber / 100;
        onPreview(draft.current);
      }}
      onPointerDown={(event) => {
        cancelled.current = false;
        event.currentTarget.setPointerCapture(event.pointerId);
      }}
      onPointerUp={() => finish(true)} onPointerCancel={() => finish(false)}
      onKeyDown={(event) => {
        if (event.key === 'Escape') finish(false);
        else cancelled.current = false;
      }}
      onKeyUp={(event) => { if (event.key !== 'Escape') finish(true); }} onBlur={() => finish(false)} />
    <output>{Math.round(level * 100)}%</output>
  </label>;
}

function ToolForm({ layer, project, onTool, busy, onCrop }: {
  layer: Layer;
  project: Project;
  onTool: ToolHandler;
  busy: boolean;
  onCrop: (draft: CropDraft) => void;
}) {
  const [operation, setOperation] = useState<keyof typeof numberFields>('transform');
  const [dimensions, setDimensions] = useState<{ id: string; width: number; height: number }>();
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    const image = new window.Image();
    setFailed(false);
    image.onload = () => setDimensions({ id: layer.assetId, width: image.naturalWidth, height: image.naturalHeight });
    image.onerror = () => setFailed(true);
    image.src = assetContent(layer.assetId);
    return () => { image.onload = null; image.onerror = null; };
  }, [layer.assetId]);
  const ready = dimensions?.id === layer.assetId;
  const locked = project.document.layers.some((item) => item.locked);
  const defaults: Record<string, number> = {
    x: layer.x, y: layer.y, degrees: 90, brightness: 15, saturation: 0,
    scaleX: (layer.scaleX ?? 1) * 100, scaleY: (layer.scaleY ?? 1) * 100,
  };
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const params = Object.fromEntries(numberFields[operation].map(({ key }) => [key, Number(data.get(key))]));
    if (operation === 'transform') {
      if (!ready) return;
      const current = geometry(layer);
      const next = scaleAboutCenter(current, dimensions, params.scaleX / 100, params.scaleY / 100);
      if (hasChanged(current, next)) onTool(layer.id, 'transform', next);
    } else onTool(layer.id, operation, params);
  }
  function beginCrop(tool: CropDraft['tool'], size: CropBounds) {
    const bounds = { width: size.width, height: size.height };
    onCrop({ tool, projectId: project.id, revision: project.revision, layerId: layer.id,
      bounds, rect: fitCrop(bounds, 'free'), ratio: 'free' });
  }
  return <section className="tool-section" aria-label="编辑工具">
    <h3>手动编辑</h3>
    <div className="tool-grid">
      <button className="tool-button" disabled={busy || !ready} onClick={() => ready && beginCrop('crop', dimensions)}>
        <Crop size={16} />裁剪图层
      </button>
      <button className="tool-button" disabled={busy || locked} onClick={() => beginCrop('cropCanvas', project.document)}>
        <Scan size={16} />裁剪画布
      </button>
      {toolOptions.map(([id, Icon]) => <button className="tool-button" key={id} onClick={() => setOperation(id)} aria-pressed={operation === id}>
        <Icon size={16} /> {id === 'transform' ? '缩放' : toolLabels[id]}
      </button>)}
    </div>
    {locked && <p className="quiet-copy">裁剪画布前请先解锁所有图层。</p>}
    {failed && <p className="quiet-copy" role="alert">无法读取图层尺寸，请刷新后重试。</p>}
    <form key={`${operation}-${project.revision}`} onSubmit={submit} className="tool-form">
      <div className="parameter-grid">{numberFields[operation].map(({ key, min, max }) => <label key={key}>
        {labels[key]}{operation === 'transform' ? ' (%)' : ''}
        <input name={key} type="number" required min={min} max={max} step="any" disabled={busy}
          defaultValue={Number(defaults[key].toFixed(5))} />
      </label>)}</div>
      <button className="button primary full" disabled={busy || (operation === 'transform' && !ready)}>
        应用{operation === 'transform' ? '缩放' : toolLabels[operation]}
      </button>
      {operation === 'transform' && <small>拖动角点等比缩放，边点单轴缩放，圆点旋转。按 Esc 取消拖动。</small>}
    </form>
  </section>;
}

/** 操作当前作品的选中层。复制、移除和改名使用与 AI 计划相同的图层工具。 */
export function ToolPanel({ project, selected, onSelect, onTool, onAdd, onCrop, onCutout, onRegion, onSaveAsset, onOpacity, opacity, run, onCancel, onRetry, busy }: {
  project?: Project;
  selected?: string;
  onSelect: (id: string) => void;
  onTool: ToolHandler;
  onCrop: (draft: CropDraft) => void;
  onCutout?: (layer: Layer) => void;
  onRegion?: (layer: Layer) => void;
  onSaveAsset?: (layer: Layer) => void;
  onOpacity: (opacity?: number) => void;
  opacity?: number;
  onAdd?: () => void;
  run?: Run;
  onCancel: () => void;
  onRetry: () => void;
  busy: boolean;
}) {
  const layers = project?.document.layers ?? [];
  const selectedLayer = layers.find((layer) => layer.id === selected);
  const [renaming, setRenaming] = useState<{ projectId: string; revision: number; layer: Layer }>();
  const editing = busy || !!(run && isRunActive(run.status));
  const disabled = editing || !!selectedLayer?.locked;
  const full = layers.length >= 32;
  const last = layers.length === 1;
  return <div className="panel-body">
    <div className="layer-heading"><h2 className="inspector-title">图层 {project && <small>{layers.length} / 32</small>}</h2>
      {onAdd && <button className="icon-button" disabled={!project || editing || full} title="添加图片图层" aria-label="添加图片图层" onClick={onAdd}><ImagePlus size={17} /></button>}
    </div>
    {layers.length ? <ul className="layer-list">{[...layers].reverse().map((layer, visibleIndex) => {
      const index = layers.length - 1 - visibleIndex;
      return <li key={layer.id} className={selected === layer.id ? 'selected' : ''}>
        <button className="layer-name" title={layer.name} onClick={() => onSelect(layer.id)} aria-pressed={selected === layer.id}><Layers3 size={16} /><span>{layer.name}</span></button>
        <button className="icon-button" title="上移图层" aria-label={`上移 ${layer.name}`} disabled={editing || layer.locked || index === layers.length - 1}
          onClick={() => onTool(layer.id, 'reorder', { index: index + 1 })}><ArrowUp size={14} /></button>
        <button className="icon-button" title="下移图层" aria-label={`下移 ${layer.name}`} disabled={editing || layer.locked || index === 0}
          onClick={() => onTool(layer.id, 'reorder', { index: index - 1 })}><ArrowDown size={14} /></button>
        <button className="icon-button" title={layer.locked ? '解锁图层' : '锁定图层'}
          aria-label={`${layer.locked ? '解锁' : '锁定'} ${layer.name}`} aria-pressed={!!layer.locked} disabled={editing}
          onClick={() => onTool(layer.id, 'lock', { locked: !layer.locked })}>
          {layer.locked ? <LockKeyhole size={14} /> : <LockKeyholeOpen size={14} />}
        </button>
        <button className="icon-button" title={layer.visible ? '隐藏' : '显示'} aria-label={`${layer.visible ? '隐藏' : '显示'} ${layer.name}`} disabled={editing || layer.locked}
          onClick={() => onTool(layer.id, 'visibility', { visible: !layer.visible })}>{layer.visible ? <Eye size={15} /> : <EyeOff size={15} />}</button>
      </li>;
    })}</ul> : <p className="quiet-copy panel-note">项目中的图层会显示在这里。</p>}
    {selectedLayer && project && <>
      <div className="layer-actions" role="group" aria-label={`操作图层 ${selectedLayer.name}`}>
        <button className="button outline" disabled={disabled} aria-label="重命名图层"
          onClick={() => setRenaming({ projectId: project.id, revision: project.revision, layer: selectedLayer })}><Pencil size={14} />重命名</button>
        <button className="button outline" disabled={disabled || full} aria-label="复制图层"
          title={full ? '最多保留 32 个图层' : '在选中层上方创建副本'}
          onClick={() => onTool(selectedLayer.id, 'duplicate', {})}><Copy size={14} />复制</button>
        <button className="button outline" disabled={disabled || last} aria-label="移除图层"
          title={last ? '至少保留一个图层' : '从画布移除，可撤销'}
          onClick={() => onTool(selectedLayer.id, 'remove', {})}><Trash2 size={14} />移除</button>
      </div>
      {full && <p className="quiet-copy" role="status">已达 32 层上限，移除图层后可继续添加。</p>}
      <div className="region-actions">
        {import.meta.env.VITE_CUTOUT_ENABLED !== 'false' && <button className="button outline full cutout-action"
          title="在浏览器中识别主体、修边和换背景。请先显示图层并调高不透明度。"
          disabled={disabled || !onCutout || !selectedLayer.visible || selectedLayer.opacity === 0}
          onClick={() => onCutout?.(selectedLayer)}><Scissors size={15} />主体抠图</button>}
        {import.meta.env.VITE_REGION_ENABLED !== 'false' && <button className="button outline full cutout-action"
          title="在选中层上框选消除或替换区域，确认后保存为新版本"
          disabled={disabled || !onRegion || !selectedLayer.visible || selectedLayer.opacity === 0}
          onClick={() => onRegion?.(selectedLayer)}><Scan size={15} />框选编辑</button>}
      </div>
      {onSaveAsset && <button className="icon-text layer-library-save" disabled={editing}
        title="保存图层原素材，供其他作品复用" aria-haspopup="dialog"
        onClick={() => onSaveAsset(selectedLayer)}><BookmarkPlus size={15} />存入素材库</button>}
      <OpacitySlider key={`${selectedLayer.id}-${project.revision}`} layer={selectedLayer} level={opacity}
        onTool={onTool} onPreview={onOpacity} busy={disabled} />
      {selectedLayer.locked && <p className="quiet-copy" role="status">本层已锁定，点击图层旁的锁图标即可解锁。</p>}
      <ToolForm key={selectedLayer.id} layer={selectedLayer} project={project} onTool={onTool} busy={disabled} onCrop={onCrop} />
    </>}
    {renaming && <RenameDialog kind="图层" value={renaming.layer.name} busy={editing}
      stale={project?.id !== renaming.projectId || project.revision !== renaming.revision || selected !== renaming.layer.id}
      onClose={() => setRenaming(undefined)} onSave={(name) => onTool(renaming.layer.id, 'rename', { name })} />}
    <RunStatus run={run} onCancel={onCancel} onRetry={onRetry} submitting={busy} />
  </div>;
}
