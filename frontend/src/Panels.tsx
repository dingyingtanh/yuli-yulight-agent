import { ArrowDown, ArrowUp, Crop, Eye, EyeOff, ImageOff, ImagePlus, Images, Layers3, Move, RotateCw, Sparkles, SlidersHorizontal, Trash2, Upload } from 'lucide-react';
import { useEffect, useRef, useState, type FormEvent } from 'react';
import { assetContent } from './api';
import { isRunActive, runLabels } from './runs';
import type { Layer, Plan, Project, Run, ToolId, ToolParams } from './types';

export const toolLabels: Record<ToolId, string> = {
  crop: '裁剪', rotate: '旋转', adjust: '调色', move: '移动', visibility: '显隐', reorder: '重排',
};

export function Brand() {
  return <div className="brand"><div className="brand-mark"><Sparkles size={18} strokeWidth={2.25} /></div>
    <span>郁离<span className="brand-divider">/</span>图片工作室</span></div>;
}

function ProjectThumbnail({ assetId }: { assetId?: string }) {
  const [failed, setFailed] = useState(false);
  return assetId && !failed
    ? <img className="project-thumb" src={assetContent(assetId)} alt="" onError={() => setFailed(true)} />
    : <span className="project-thumb"><ImageOff size={15} aria-hidden="true" /></span>;
}

/** 列出作品，选择与删除相互独立。仅在用户确认后将选中的作品快照交给 onDelete。 */
export function ProjectSidebar({ projects, current, onSelect, onDelete, onUpload, onGenerate, busy }: {
  projects: Project[];
  current?: string;
  onSelect: (id: string) => void;
  onDelete: (project: Project) => void;
  onUpload: () => void;
  onGenerate: () => void;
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
    </div>
    <h2 className="panel-heading"><Images size={15} /> 我的作品</h2>
    {projects.length ? <ul className="project-list">{projects.map((project) => {
      const first = project.document.layers.find((layer) => layer.visible);
      return <li key={project.id}>
        <button className="project-open" aria-current={current === project.id ? 'true' : undefined}
          title={project.title} disabled={busy} onClick={() => onSelect(project.id)}>
          <ProjectThumbnail key={first?.assetId} assetId={first?.assetId} />
          <span className="project-name">{project.title}<small>{project.document.width} × {project.document.height}</small></span>
        </button>
        <button className="icon-button project-delete" title="删除作品" aria-label={`删除作品 ${project.title}`}
          disabled={busy} onClick={() => setPendingDelete(project)}><Trash2 size={15} /></button>
      </li>;
    })}</ul> : <p className="quiet-copy sidebar-empty">你的图片项目会显示在这里。</p>}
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

export function AiPanel({ project, plan, run, onPlan, onConfirm, onCancel, onRetry, busy }: {
  project?: Project;
  plan?: Plan;
  run?: Run;
  onPlan: (instruction: string) => void;
  onConfirm: () => void;
  onCancel: () => void;
  onRetry: () => void;
  busy: boolean;
}) {
  const [instruction, setInstruction] = useState('');
  const canConfirm = plan && ['READY', 'PENDING', 'PENDING_CONFIRMATION', 'AWAITING_CONFIRMATION', 'DRAFT', 'WAITING_CONFIRMATION'].includes(plan.status.toUpperCase());
  const stale = !!plan && !!project && plan.baseRevision !== project.revision;
  return <div className="panel-body">
    <h2 className="inspector-title">AI 修图</h2>
    <p className="quiet-copy">描述你想做的修改，确认计划后执行。</p>
    <form onSubmit={(event) => { event.preventDefault(); onPlan(instruction.trim()); }} className="prompt-form">
      <label htmlFor="instruction" className="field-label">编辑指令</label>
      <textarea id="instruction" value={instruction} onChange={(event) => setInstruction(event.target.value)}
        maxLength={1200} placeholder="例如：从右侧裁掉 10%，再调亮一点" rows={4} disabled={!project} />
      <button className="button primary full" disabled={busy || !project || !instruction.trim() || !!(run && isRunActive(run.status))}>
        <Sparkles size={16} /> 生成编辑计划
      </button>
    </form>
    {!project && <p className="quiet-copy panel-note">上传图片或选中一张生成图后，即可开始编辑。</p>}
    {plan && <section className="plan" aria-label="编辑计划">
      <h3>编辑计划</h3>
      <ol>{plan.steps.map((step) => {
        const layerName = project?.document.layers.find((layer) => layer.id === step.layerId)?.name;
        return <li key={step.id}><span>{toolLabels[step.toolId] ?? step.toolId}{layerName ? ` · ${layerName}` : ''}</span>
          <small>{describeParams(step.params)}</small></li>;
      })}</ol>
      {canConfirm && !run && <button className="button primary full" onClick={onConfirm} disabled={busy || stale}>确认并执行</button>}
      {stale && !run && <p className="quiet-copy">画布版本已更新，请重新生成计划。</p>}
    </section>}
    <RunStatus run={run} onCancel={onCancel} onRetry={onRetry} submitting={busy} />
  </div>;
}

const labels: Record<string, string> = {
  x: 'X', y: 'Y', width: '宽度', height: '高度', degrees: '角度', brightness: '亮度', saturation: '饱和度',
  index: '图层位置', visible: '可见',
};

function describeParams(params: ToolParams) {
  return Object.entries(params ?? {}).map(([name, value]) => `${labels[name] ?? name} ${typeof value === 'boolean' ? (value ? '是' : '否') : value}`).join(' · ');
}

type Field = { key: string; min?: number; max?: number };
const numberFields: Record<'crop' | 'rotate' | 'adjust' | 'move', Field[]> = {
  crop: [{ key: 'x', min: 0 }, { key: 'y', min: 0 }, { key: 'width', min: 1 }, { key: 'height', min: 1 }],
  rotate: [{ key: 'degrees', min: -360, max: 360 }],
  adjust: [{ key: 'brightness', min: -100, max: 100 }, { key: 'saturation', min: -100, max: 100 }],
  move: [{ key: 'x' }, { key: 'y' }],
};
const toolOptions = [
  ['crop', Crop], ['rotate', RotateCw], ['adjust', SlidersHorizontal], ['move', Move],
] as const;

function ToolForm({ layer, project, onTool, busy }: {
  layer: Layer;
  project: Project;
  onTool: (id: string, tool: ToolId, params: ToolParams) => void;
  busy: boolean;
}) {
  const [operation, setOperation] = useState<'crop' | 'rotate' | 'adjust' | 'move'>('crop');
  const [dimensions, setDimensions] = useState<{ id: string; width: number; height: number }>();
  useEffect(() => {
    const image = new window.Image();
    image.onload = () => setDimensions({ id: layer.assetId, width: image.naturalWidth, height: image.naturalHeight });
    image.src = assetContent(layer.assetId);
    return () => { image.onload = null; };
  }, [layer.assetId]);
  const cropReady = dimensions?.id === layer.assetId;
  const layerWidth = cropReady ? dimensions.width : project.document.width;
  const layerHeight = cropReady ? dimensions.height : project.document.height;
  const defaults: Record<string, number> = { x: 0, y: 0, width: Math.max(1, Math.round(layerWidth * 0.9)), height: layerHeight, degrees: 90, brightness: 15, saturation: 0 };
  if (operation === 'move') Object.assign(defaults, { x: Math.round(layer.x), y: Math.round(layer.y) });
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const params = Object.fromEntries(numberFields[operation].map(({ key }) => [key, Number(data.get(key))]));
    onTool(layer.id, operation, params);
  }
  return <section className="tool-section" aria-label="编辑工具">
    <h3>手动编辑</h3>
    <div className="tool-grid">{toolOptions.map(([id, Icon]) => <button className="tool-button" key={id} onClick={() => setOperation(id)} aria-pressed={operation === id}>
      <Icon size={17} /> {toolLabels[id]}
    </button>)}</div>
    <form key={`${operation}-${project.revision}-${operation === 'crop' && cropReady}`} onSubmit={submit} className="tool-form">
      <div className="parameter-grid">{numberFields[operation].map(({ key, min, max }) => <label key={key}>
        {labels[key]}
        <input name={key} type="number" required min={min} max={max} defaultValue={defaults[key]} />
      </label>)}</div>
      <button className="button primary full" disabled={busy || (operation === 'crop' && !cropReady)}>应用{toolLabels[operation]}</button>
    </form>
  </section>;
}

export function ToolPanel({ project, selected, onSelect, onTool, onAdd, run, onCancel, onRetry, busy }: {
  project?: Project;
  selected?: string;
  onSelect: (id: string) => void;
  onTool: (id: string, tool: ToolId, params: ToolParams) => void;
  onAdd?: () => void;
  run?: Run;
  onCancel: () => void;
  onRetry: () => void;
  busy: boolean;
}) {
  const layers = project?.document.layers ?? [];
  const selectedLayer = layers.find((layer) => layer.id === selected);
  return <div className="panel-body">
    <div className="layer-heading"><h2 className="inspector-title">图层</h2>
      {onAdd && <button className="icon-button" disabled={!project || busy} title="添加图片图层" aria-label="添加图片图层" onClick={onAdd}><ImagePlus size={17} /></button>}
    </div>
    {layers.length ? <ul className="layer-list">{[...layers].reverse().map((layer, visibleIndex) => {
      const index = layers.length - 1 - visibleIndex;
      return <li key={layer.id} className={selected === layer.id ? 'selected' : ''}>
        <button className="layer-name" onClick={() => onSelect(layer.id)} aria-pressed={selected === layer.id}><Layers3 size={16} />{layer.name}</button>
        <button className="icon-button" title="上移图层" aria-label={`上移 ${layer.name}`} disabled={busy || index === layers.length - 1}
          onClick={() => onTool(layer.id, 'reorder', { index: index + 1 })}><ArrowUp size={14} /></button>
        <button className="icon-button" title="下移图层" aria-label={`下移 ${layer.name}`} disabled={busy || index === 0}
          onClick={() => onTool(layer.id, 'reorder', { index: index - 1 })}><ArrowDown size={14} /></button>
        <button className="icon-button" title={layer.visible ? '隐藏' : '显示'} aria-label={`${layer.visible ? '隐藏' : '显示'} ${layer.name}`} disabled={busy}
          onClick={() => onTool(layer.id, 'visibility', { visible: !layer.visible })}>{layer.visible ? <Eye size={15} /> : <EyeOff size={15} />}</button>
      </li>;
    })}</ul> : <p className="quiet-copy panel-note">项目中的图层会显示在这里。</p>}
    {selectedLayer && project && <ToolForm key={selectedLayer.id} layer={selectedLayer} project={project} onTool={onTool}
      busy={busy || !!(run && isRunActive(run.status))} />}
    <RunStatus run={run} onCancel={onCancel} onRetry={onRetry} submitting={busy} />
  </div>;
}
