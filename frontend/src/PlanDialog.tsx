import { RotateCcw, X } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { ApiError, requestKey } from './api';
import { Comparison } from './Comparison';
import { changedParams, describeParams, editableFields, editParam, labels, parameterError, toolLabels } from './planEditing';
import { preparePreview } from './planPreview';
import type { CanvasDocument, Plan, PlanChange, Project, Step } from './types';

type Source = Awaited<ReturnType<typeof preparePreview>>;
type Preview = { steps: Step[]; image?: HTMLCanvasElement; error?: string };

function usePreview(doc: CanvasDocument, plan: Plan, steps: Step[], stale: boolean) {
  const [source, setSource] = useState<Source>();
  const [failure, setFailure] = useState<string>();
  const [attempt, setAttempt] = useState(0);
  const [result, setResult] = useState<Preview>();
  const invalid = stale ? '画布版本已更新，请关闭预览并重新生成计划。' : parameterError(steps);

  useEffect(() => {
    if (stale) return;
    const controller = new AbortController();
    setSource(undefined);
    setFailure(undefined);
    preparePreview(doc, plan.steps, controller.signal).then((loaded) => {
      if (!controller.signal.aborted) setSource(loaded);
    }).catch((cause) => {
      if (!controller.signal.aborted) setFailure(cause instanceof Error ? cause.message : '素材加载失败。');
    });
    return () => controller.abort();
  }, [doc, plan, attempt, stale]);

  useEffect(() => {
    if (!source || invalid) return;
    const timer = window.setTimeout(() => {
      try {
        setResult({ steps, image: source.render(steps) });
      } catch (cause) {
        setResult((previous) => ({
          steps, image: previous?.image, error: cause instanceof Error ? cause.message : '无法预览，请检查参数。',
        }));
      }
    }, 100);
    return () => window.clearTimeout(timer);
  }, [source, steps, invalid]);

  // 输入变化后保留上一帧以免滑动时闪烁，只有新一帧渲染成功后才允许保存。
  const current = result?.steps === steps;
  const error = invalid ?? failure ?? (current ? result?.error : undefined);
  return {
    before: source?.before, after: result?.image, error, pending: !current || !source,
    retry: failure && !stale ? () => setAttempt(attempt + 1) : undefined,
  };
}

function StepFields({ step, index, onChange }: {
  step: Step;
  index: number;
  onChange: (key: string, value: number) => void;
}) {
  const fields = editableFields[step.toolId];
  if (!fields) return <small>{[describeParams(step.params), '此步骤只读'].filter(Boolean).join(' · ')}</small>;
  const crop = step.toolId === 'crop';
  return <div className={crop ? 'plan-crop-fields' : 'plan-sliders'}>
    {fields.map(({ key, min, max, unit }) => {
      const label = labels[key];
      const value = Number(step.params[key] ?? 0);
      const id = `plan-${index}-${key}`;
      return <div key={key} className="plan-field">
        <label htmlFor={id}>{label} <span>{unit}</span></label>
        {!crop && <input type="range" aria-label={label + '滑块'} min={min} max={max} step={1}
          value={Number.isFinite(value) ? value : 0} onChange={(event) => onChange(key, event.target.valueAsNumber)} />}
        <input id={id} type="number" name={key} required min={min} max={max} step={crop ? 1 : 'any'}
          value={Number.isFinite(value) ? value : ''} onChange={(event) => onChange(key, event.target.valueAsNumber)} />
      </div>;
    })}
  </div>;
}

/** 只编辑本地副本；提交时按原计划保存新草案，原图和画布保持不变。 */
export function PlanDialog({ plan, project, stale, busy, onSave, onClose }: {
  plan: Plan;
  project: Project;
  stale: boolean;
  busy: boolean;
  onSave: (changes: PlanChange[], key: string) => Promise<void>;
  onClose: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [steps, setSteps] = useState(plan.steps);
  const [saving, setSaving] = useState(false);
  const [failure, setFailure] = useState<string>();
  const submission = useRef<{ key: string; pending: boolean } | undefined>(undefined);
  const preview = usePreview(project.document, plan, steps, stale);
  const changes = changedParams(plan.steps, steps);
  const error = preview.error ?? failure;
  const adjustable = steps.some((step) => editableFields[step.toolId]);
  const disabled = saving || busy || preview.pending || !!preview.error || !changes.length;
  useEffect(() => { dialog.current?.showModal(); }, []);

  function update(next: Step[]) {
    submission.current = undefined;
    setFailure(undefined);
    setSteps(next);
  }

  async function save() {
    if (disabled || submission.current?.pending) return;
    // 双击可能早于按钮的下一次渲染。同步标记，并为未收到响应的同内容重试保留提交键。
    const attempt = submission.current ?? { key: requestKey(), pending: false };
    submission.current = attempt;
    attempt.pending = true;
    setSaving(true);
    setFailure(undefined);
    try {
      await onSave(changes, attempt.key);
    } catch (cause) {
      setFailure(cause instanceof ApiError ? cause.message : '未收到保存结果，可重试。作品尚未执行此计划。');
    } finally {
      attempt.pending = false;
      setSaving(false);
    }
  }

  return <dialog ref={dialog} className="delete-dialog plan-dialog" aria-labelledby="plan-dialog-title"
    onCancel={(event) => { if (saving) event.preventDefault(); }} onClose={onClose}>
    <header>
      <h2 id="plan-dialog-title" className="inspector-title">编辑计划预览</h2>
      <small>修订 {plan.baseRevision}</small>
      <button className="icon-button" aria-label="关闭预览" disabled={saving} onClick={() => dialog.current?.close()}><X size={18} /></button>
    </header>
    <div className="plan-dialog-body">
      <section className="plan-comparison" aria-label="本地预览" aria-busy={preview.pending && !preview.error}>
        {preview.before && preview.after && !stale
          ? <Comparison before={preview.before} after={preview.after} />
          : <div className="comparison-stage"><small>{preview.error ? '暂无预览' : '正在读取图层…'}</small></div>}
        <small>{preview.error && preview.after && !stale ? '参数有误，显示上次有效预览。'
          : '本地低分辨率预览，可拖动对比。生成候选图需另行调用模型。'}</small>
      </section>
      <div className="plan-parameters">
        <div className="plan-step-heading">
          <strong>计划步骤 · {steps.length}</strong>
          {adjustable && <button className="text-button" disabled={saving || stale || steps === plan.steps}
            onClick={() => update(plan.steps)}><RotateCcw size={13} />重置参数</button>}
        </div>
        <div className="plan-steps">
          {steps.map((step, index) => {
            const target = project.document.layers.find((layer) => layer.id === step.layerId);
            return <fieldset key={step.id} disabled={saving || stale}>
              <legend>第 {index + 1} 步 · {toolLabels[step.toolId]}</legend>
              <small className="plan-target" title={target?.name}>{target?.name ?? '图层已移除'}</small>
              <StepFields step={step} index={index} onChange={(key, value) => update(editParam(steps, index, key, value))} />
            </fieldset>;
          })}
        </div>
      </div>
    </div>
    {error && <div className="alert" role="alert">{error}
      {preview.retry && <button className="text-button" onClick={preview.retry}>重新加载</button>}
    </div>}
    <footer className="delete-actions">
      <small>{changes.length ? `已调整 ${changes.length} 步，保存后仍需确认执行。` : '预览不会修改作品。'}</small>
      <button className="button outline" disabled={saving} onClick={() => dialog.current?.close()}>
        {changes.length ? '取消' : '返回计划'}
      </button>
      {adjustable && <button className="button primary" disabled={disabled} onClick={() => void save()}>
        {saving ? '正在保存…' : '保存为新草案'}
      </button>}
    </footer>
  </dialog>;
}
