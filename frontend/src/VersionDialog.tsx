import { CopyPlus, History, RotateCcw, Sparkles, X } from 'lucide-react';
import { useEffect, useEffectEvent, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, requestKey } from './api';
import { DocumentThumbnail } from './DocumentThumbnail';
import { toolLabels } from './planEditing';
import type { Project, ProjectVersion, VersionPage } from './types';
import { VersionPreview } from './VersionPreview';
import { appendVersions, copyTitle, groupVersions } from './versions';

const timeFormat = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit',
});

function label(version: ProjectVersion) {
  const tool = version.toolId && toolLabels[version.toolId];
  switch (version.source) {
    case 'CREATE': return '新建作品';
    case 'COPY': return '另存副本';
    case 'ADD_LAYER': return `添加图层 · ${version.document.layers.length} 层`;
    case 'RESTORE': return '恢复版本';
    case 'CUTOUT': return '主体抠图';
    case 'REGION_ERASE': return '框选消除';
    case 'REGION_REPLACE': return '框选替换';
    case 'MANUAL': return tool;
    case 'AGENT': return [version.stepNumber && `第 ${version.stepNumber} 步`, tool].filter(Boolean).join(' · ');
  }
}

function unavailable(cause: unknown): cause is ApiError {
  return cause instanceof ApiError && (cause.status === 401 || cause.status === 404 || cause.code === 'REVISION_CONFLICT');
}

function useVersions(project: Project, onInvalid: (error: ApiError) => void) {
  const [page, setPage] = useState<VersionPage>();
  const [query, setQuery] = useState<{ previous?: VersionPage }>({});
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const invalid = useEffectEvent(onInvalid);

  useEffect(() => {
    const cancel = new AbortController();
    const signal = AbortSignal.any([cancel.signal, AbortSignal.timeout(10_000)]);
    setLoading(true);
    setFailed(false);
    api.versions(project.id, query.previous?.nextCursor ?? undefined, signal).then((next) => {
      if (cancel.signal.aborted) return;
      const merged = appendVersions(project.revision, query.previous, next);
      if (!merged) invalid(new ApiError(409, '作品已更新，请核对画布后重新打开历史版本。', 'REVISION_CONFLICT'));
      else setPage(merged);
    }).catch((cause) => {
      if (cancel.signal.aborted) return;
      if (unavailable(cause)) invalid(cause);
      else setFailed(true);
    }).finally(() => { if (!cancel.signal.aborted) setLoading(false); });
    return () => cancel.abort();
  }, [project, query]);

  return { page, loading, failed, load: () => setQuery({ previous: page }) };
}

type Action = { kind: 'copy' | 'restore' | 'task'; target: ProjectVersion };
const actionLabels = { copy: '副本来源', restore: '待恢复版本', task: '任务前' };

type Props = {
  project: Project;
  busy: boolean;
  stale: boolean;
  onInvalid: (error: ApiError) => void;
  onSaved: (result: Project, copy: boolean) => void;
  onClose: () => void;
};

/** 只读浏览打开窗口时的历史。另存和恢复都要再次确认，期间作品修订变化则阻止提交。 */
export function VersionDialog({ project, busy, stale, onInvalid, onSaved, onClose }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const { page, loading, failed, load } = useVersions(project, onInvalid);
  const [selected, setSelected] = useState<ProjectVersion>();
  const [action, setAction] = useState<Action>();
  const [title, setTitle] = useState(() => copyTitle(project.title));
  const [failure, setFailure] = useState<string>();
  const [saving, setSaving] = useState(false);
  const [readingBase, setReadingBase] = useState(false);
  const baseRequest = useRef<AbortController | undefined>(undefined);
  const submission = useRef<{ key: string; pending: boolean } | undefined>(undefined);
  const target = action?.target ?? selected ?? page?.items[0];
  const current = page?.currentVersionId === target?.id;
  const disabled = loading || saving || readingBase || busy || stale;
  const copying = action?.kind === 'copy';
  const caption = action ? actionLabels[action.kind] : current ? '当前画布' : '所选版本';
  const error = stale ? '作品已更新，请关闭窗口并重新查看历史版本。' : failure;

  useEffect(() => {
    dialog.current?.showModal();
    return () => baseRequest.current?.abort();
  }, []);

  function choose(next?: Action) {
    submission.current = undefined;
    setFailure(undefined);
    setAction(next);
  }

  async function previewTaskBase(id: string) {
    const local = page?.items.find((item) => item.id === id);
    if (local) return choose({ kind: 'task', target: local });
    // 任务跨页时单独读取首步之前的快照，不必先加载中间的所有版本。
    const cancel = new AbortController();
    baseRequest.current = cancel;
    setReadingBase(true);
    setFailure(undefined);
    try {
      const signal = AbortSignal.any([cancel.signal, AbortSignal.timeout(10_000)]);
      const before = await api.version(project.id, id, signal);
      if (!cancel.signal.aborted) choose({ kind: 'task', target: before });
    } catch (cause) {
      if (cancel.signal.aborted) return;
      if (unavailable(cause)) onInvalid(cause);
      else setFailure('无法读取任务前的版本，请重试。');
    } finally {
      if (!cancel.signal.aborted) setReadingBase(false);
    }
  }

  async function submit(event: FormEvent) {
    event.preventDefault();
    if (!action || disabled || submission.current?.pending || (copying ? !title.trim() : current)) return;
    // 同一确认只发出一次写入，响应丢失时重试可取回首次提交结果。
    const retry = !!submission.current;
    const attempt = submission.current ?? { key: requestKey(), pending: false };
    submission.current = attempt;
    attempt.pending = true;
    setSaving(true);
    setFailure(undefined);
    try {
      const result = copying
        ? await api.copyVersion(project.id, action.target.id, project.revision, title.trim(), attempt.key)
        : await api.restoreVersion(project.id, action.target.id, project.revision, attempt.key);
      // 重试可能回放首次提交的响应。其间另一窗口可能修改或删除了结果，先读取最新状态。
      const latest = retry ? await api.project(result.id, AbortSignal.timeout(10_000)) : result;
      onSaved(latest, copying);
    } catch (cause) {
      if (unavailable(cause)) onInvalid(cause);
      else setFailure(cause instanceof ApiError ? cause.message : '未收到保存结果。可直接重试，或刷新后核对作品。');
    } finally {
      attempt.pending = false;
      setSaving(false);
    }
  }

  return <dialog ref={dialog} className="delete-dialog plan-dialog version-dialog" aria-labelledby="version-title"
    onCancel={(event) => {
      if (saving || action) event.preventDefault();
      if (!saving && action) choose();
    }} onClose={onClose}>
    <header>
      <h2 id="version-title" className="inspector-title"><History size={18} /> 历史版本</h2>
      <small>修订 {project.revision}</small>
      <button className="icon-button" aria-label="关闭历史版本" disabled={saving}
        onClick={() => dialog.current?.close()}><X size={18} /></button>
    </header>
    <div className="plan-dialog-body version-body">
      <section className="plan-comparison" aria-label="版本对比">
        {target ? <>
          <VersionPreview current={project.document} selected={current ? project.document : target.document}
            confirming={!!action} />
          <div className="version-caption" aria-live="polite">
            <span>{caption} · {timeFormat.format(new Date(target.createdAt))}</span>
            <small>{target.document.width} × {target.document.height} · {target.document.layers.length} 层</small>
          </div>
          {current && page && page.items.length > 1 && <small>选择其他版本，可与当前画布左右对比。</small>}
        </> : <div className="comparison-stage"><small>{loading ? '正在读取历史版本…' : '暂无预览'}</small></div>}
      </section>
      <section className="version-list" aria-label="版本时间线" aria-busy={loading || readingBase}>
        {page && groupVersions(page.items).map((group) => {
          const first = group[0];
          const baseId = first.taskBaseVersionId;
          return <div key={first.id} className="version-group">
            {first.source === 'AGENT' && <div className="version-task">
              <strong><Sparkles size={14} /> AI 任务</strong>
              {baseId && <button className="text-button" disabled={disabled || baseId === page.currentVersionId}
                onClick={() => void previewTaskBase(baseId)}>
                {baseId === page.currentVersionId ? '当前已是任务前版本' : '回到任务前'}
              </button>}
            </div>}
            {group.map((entry) => {
              const name = label(entry);
              return <button key={entry.id} className="version-entry" aria-pressed={target?.id === entry.id}
                disabled={saving || readingBase} onClick={() => { choose(); setSelected(entry); }}>
                <DocumentThumbnail document={entry.document} version={entry.id} />
                <span>{name && <strong>{name}</strong>}
                  <time dateTime={entry.createdAt}>{timeFormat.format(new Date(entry.createdAt))}</time>
                  {!name && <small>{entry.document.width} × {entry.document.height}</small>}
                </span>
                {entry.id === page.currentVersionId && <small className="version-current">当前</small>}
              </button>;
            })}
          </div>;
        })}
        {failed ? <div className="quiet-copy" role="alert">版本读取失败
          <button className="text-button" disabled={disabled || !!action} onClick={load}>重新加载</button>
        </div> : loading || readingBase ? <small role="status">正在读取版本…</small>
          : page?.nextCursor && <button className="text-button" disabled={disabled || !!action} onClick={load}>加载更早版本</button>}
      </section>
    </div>
    {error && <div className="alert" role="alert">{error}</div>}
    <footer className="delete-actions">
      {action ? <form className="version-confirm" onSubmit={(event) => void submit(event)}>
        {copying ? <label className="field-label">副本名称
          <input value={title} required maxLength={120} autoComplete="off" autoFocus disabled={disabled}
            onFocus={(event) => event.target.select()} onChange={(event) => {
              submission.current = undefined;
              setFailure(undefined);
              setTitle(event.target.value);
            }} />
        </label> : <small role="status">{action.kind === 'task'
          ? '整张画布将回到任务开始前，后续编辑也会一并回退。可撤销本次恢复。'
          : '将所选画布保存为新版本。撤销一次即可回到当前画布。'}</small>}
        <button className="button primary" type="submit" disabled={disabled || (copying ? !title.trim() : current)}>
          {saving ? '正在保存…' : copying ? '保存并打开副本' : '确认恢复'}
        </button>
        <button className="button outline" type="button" disabled={saving} onClick={() => choose()}>取消</button>
      </form> : <>
        <small>预览不改变作品。恢复后仍可撤销。</small>
        <button className="button outline" disabled={disabled || !target}
          onClick={() => target && choose({ kind: 'copy', target })}><CopyPlus size={15} />另存副本</button>
        <button className="button primary" disabled={disabled || !target || current}
          onClick={() => target && choose({ kind: 'restore', target })}><RotateCcw size={15} />恢复此版本</button>
      </>}
    </footer>
  </dialog>;
}
