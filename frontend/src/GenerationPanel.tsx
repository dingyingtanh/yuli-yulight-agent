import { ArrowLeft, History, ImageOff, ImagePlus, RefreshCw, Sparkles } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { api, ApiError, assetContent } from './api';
import { RunStatus } from './Panels';
import { isRunActive, mergeGenerations, runLabels } from './runs';
import type { GenerationRecord, Run } from './types';
import { useRunUpdates } from './useRunUpdates';

type PanelProps = {
  run?: Run;
  projectTitle?: string;
  addBlocked?: string;
  onGenerate: (prompt: string, count: number) => void;
  onAdd: (id: string, candidateNumber: number) => void;
  onCreate: (id: string, candidateNumber: number) => void;
  onAction: (kind: 'retry' | 'cancel', target: Run, onUpdated?: (snapshot: Run) => void) => void;
  onError: (cause: unknown) => void;
  busy: boolean;
};

function GenerationImage({ assetId, label }: { assetId: string; label?: string }) {
  const [failed, setFailed] = useState(false);
  useEffect(() => {
    if (!failed) return;
    const retry = () => setFailed(false);
    window.addEventListener('online', retry);
    return () => window.removeEventListener('online', retry);
  }, [failed]);
  if (!failed) return <img src={assetContent(assetId)} alt={label ?? ''} loading={label ? 'eager' : 'lazy'}
    onError={() => setFailed(true)} />;
  return label ? <button className="button outline reload-candidate" aria-label={`重新加载${label}`}
    onClick={() => setFailed(false)}><RefreshCw size={14} />重新加载</button>
    : <span className="history-placeholder"><ImageOff size={16} /></span>;
}

function Candidates({ run, projectTitle, addBlocked, onAdd, onCreate, busy }: PanelProps) {
  if (!run?.assetIds?.length) return null;
  return <section className="candidates" aria-label="生成结果">
    <h3>生成结果</h3>
    {projectTitle && <p className="candidate-target quiet-copy">当前画布「{projectTitle}」</p>}
    {projectTitle && addBlocked && <p className="quiet-copy" role="status">{addBlocked}</p>}
    <div className="candidate-grid">{run.assetIds.map((id, index) => (
      <div className="candidate" key={id}>
        <GenerationImage assetId={id} label={`候选图 ${index + 1}`} />
        {projectTitle && <button className="button outline" aria-label={`将候选图 ${index + 1} 加入当前画布`}
          onClick={() => onAdd(id, index + 1)} disabled={busy || !!addBlocked}>
          <ImagePlus size={14} />加入当前画布
        </button>}
        <button className={projectTitle ? 'text-button' : 'button outline'} aria-label={`用候选图 ${index + 1} 新建作品`}
          onClick={() => onCreate(id, index + 1)} disabled={busy}>新建作品</button>
      </div>
    ))}</div>
  </section>;
}

const dateFormat = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit',
});

function RecentGenerations({ onReuse, ...props }: PanelProps & { onReuse: (entry: GenerationRecord) => void }) {
  const [items, setItems] = useState<GenerationRecord[]>([]);
  const [selectedId, setSelectedId] = useState<string>();
  const [cursor, setCursor] = useState<string | null>(null);
  const [query, setQuery] = useState<{ before?: string }>({});
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const { run, onError, onAction, busy } = props;
  const selected = items.find((entry) => entry.runId === selectedId);
  const following = run && run.runId === selectedId && isRunActive(run.status);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setFailed(false);
    api.generations(query.before, AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)])).then((page) => {
      if (controller.signal.aborted) return;
      setItems((previous) => mergeGenerations(query.before ? previous : [], page.items));
      setCursor(page.nextCursor);
    }).catch((cause: unknown) => {
      if (controller.signal.aborted) return;
      if (cause instanceof ApiError && cause.status === 401) onError(cause);
      else setFailed(true);
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [query, onError]);

  // 历史任务单独订阅，浏览旧图不会切断工作区正在跟踪的生图任务。
  const update = useCallback((snapshot: Run) => {
    setItems((current) => current.map((entry) => entry.runId === snapshot.runId &&
      snapshot.lastEventSequence >= entry.lastEventSequence
      ? { ...entry, ...snapshot, assetIds: snapshot.assetIds ?? entry.assetIds } : entry));
  }, []);
  useRunUpdates(following ? undefined : selected, update, onError);
  useEffect(() => { if (run) update(run); }, [run, update, loading]);

  // 已停止的任务可能已在另一窗口重试或取消，打开详情时重新读取一次。
  useEffect(() => {
    if (!selectedId) return;
    const controller = new AbortController();
    api.run(selectedId, AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)])).then((snapshot) => {
      if (!controller.signal.aborted) update(snapshot);
    }).catch((cause: unknown) => {
      if (!controller.signal.aborted) onError(cause);
    });
    return () => controller.abort();
  }, [selectedId, update, onError]);

  if (selected) {
    const model = selected.model === 'mock' ? '本地演示' : selected.model || '模型未知';
    const size = selected.width && selected.height ? `${selected.width} × ${selected.height} 像素` : '尺寸未知';
    return <section className="generation-detail" aria-label="生成详情">
      <button className="text-button" onClick={() => setSelectedId(undefined)}><ArrowLeft size={14} />返回记录</button>
      <p className="history-prompt">{selected.prompt}</p>
      <small>{dateFormat.format(new Date(selected.createdAt))} · 请求 {selected.count} 张</small>
      <small>{model} · {size}</small>
      <button className="button outline full" disabled={busy} onClick={() => onReuse(selected)}>复用提示词</button>
      <RunStatus run={selected} onCancel={() => onAction('cancel', selected, update)}
        onRetry={() => onAction('retry', selected, update)}
        submitting={busy || !!(selected.status === 'FAILED' && run && isRunActive(run.status))} />
      <Candidates {...props} run={selected} />
    </section>;
  }

  return <section className="generation-history" aria-label="生成记录">
    <div className="history-toolbar">
      <span className="quiet-copy">按生成时间倒序</span>
      <button className="icon-button" aria-label="刷新生成记录" disabled={loading} onClick={() => setQuery({})}><RefreshCw size={15} /></button>
    </div>
    {items.length > 0 && <ul>{items.map((entry) => <li key={entry.runId}>
      <button className="history-entry" disabled={busy || loading} onClick={() => setSelectedId(entry.runId)}>
        {entry.assetIds.length ? <GenerationImage assetId={entry.assetIds[0]} />
          : <span className="history-placeholder"><ImageOff size={16} /></span>}
        <span className="history-summary">
          <span>{entry.prompt}</span>
          <small>{dateFormat.format(new Date(entry.createdAt))}</small>
          <small>{runLabels[entry.status] ?? entry.status} · {entry.assetIds.length || entry.count} 张</small>
        </span>
      </button>
    </li>)}</ul>}
    {loading ? <p className="quiet-copy" role="status">正在读取生成记录…</p>
      : failed ? <p className="quiet-copy" role="alert">读取失败，<button className="text-button" onClick={() => setQuery({ ...query })}>重新加载</button></p>
      : !items.length ? <p className="quiet-copy">还没有生成记录。生成图片后，可以在这里找回候选图。</p>
      : cursor && <button className="button outline full" onClick={() => setQuery({ before: cursor })}>加载更多</button>}
  </section>;
}

/** 展示本账号的生图表单和历史候选。复用提示词只回填表单，提交由用户明确触发。 */
export function GenerationPanel(props: PanelProps) {
  const { run, onGenerate, onAction, busy } = props;
  const [prompt, setPrompt] = useState('');
  const [count, setCount] = useState(4);
  const [history, setHistory] = useState(false);

  function reuse(entry: GenerationRecord) {
    setPrompt(entry.prompt);
    setCount(entry.count);
    setHistory(false);
    window.requestAnimationFrame(() => document.getElementById('generation')?.focus());
  }

  return <div className="panel-body">
    <div className="layer-heading">
      <h2 className="inspector-title">{history ? '最近生成' : '文生图'}</h2>
      <button className="text-button" onClick={() => setHistory(!history)}>
        {history ? <><ArrowLeft size={14} />返回文生图</> : <><History size={15} />最近生成</>}
      </button>
    </div>
    {history ? <RecentGenerations {...props} onReuse={reuse} /> : <>
      <p className="quiet-copy">用文字描述你想生成的素材。</p>
      <form className="prompt-form" onSubmit={(event) => { event.preventDefault(); onGenerate(prompt.trim(), count); }}>
        <label htmlFor="generation" className="field-label">图片描述</label>
        <textarea id="generation" maxLength={2000} rows={5} value={prompt} onChange={(event) => setPrompt(event.target.value)}
          placeholder="例如：晨光中的山谷，低饱和度，胶片质感" />
        <label className="select-label">候选数量 <select value={count} onChange={(event) => setCount(Number(event.target.value))}>
          <option value={1}>1 张</option><option value={2}>2 张</option><option value={3}>3 张</option><option value={4}>4 张</option>
        </select></label>
        <button className="button primary full" disabled={busy || !prompt.trim() || !!(run && isRunActive(run.status))}><Sparkles size={16} /> 生成图片</button>
      </form>
      {run && <RunStatus run={run} onCancel={() => onAction('cancel', run)} onRetry={() => onAction('retry', run)} submitting={busy} />}
      <Candidates {...props} />
    </>}
  </div>;
}
