import { ChevronDown, Download, Gauge, History, Layers3, LogOut, Pencil, Redo2, Sparkles, Undo2, X } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, requestKey } from './api';
import { AssetLibraryDialog } from './AssetLibraryDialog';
import { CanvasPane } from './CanvasPane';
import { CropPanel, type CropDraft } from './CropPanel';
import { CutoutDialog } from './CutoutDialog';
import { RegionDialog } from './RegionDialog';
import { appliedSubjectId } from './cutout';
import { ExportDialog } from './ExportDialog';
import { exportPng } from './rendering';
import { GenerationPanel } from './GenerationPanel';
import { AiPanel, Brand, ProjectSidebar, RenameDialog, ToolPanel } from './Panels';
import { matchesRevision } from './planEditing';
import { adjacentProject, canApplyProject, candidateLayerBlockReason, generatedProjectTitle, selectionAfterEdit } from './projects';
import { isRunActive, nextSnapshot, recoverRun } from './runs';
import type { CanvasDocument, Layer, LibraryAsset, Plan, PlanChange, Project, Run, ToolId, ToolParams } from './types';
import { useRunUpdates } from './useRunUpdates';
import { useProjectList } from './useProjectList';
import { UsageDialog } from './UsageDialog';
import { VersionDialog } from './VersionDialog';

function errorMessage(error: unknown) {
  return error instanceof Error ? error.message : '操作未完成，请重试';
}

function Login({ checkingSession, error, onError, onSignedIn }: {
  checkingSession: boolean;
  error?: string;
  onError: (message: string | undefined) => void;
  onSignedIn: (username: string) => void;
}) {
  const [registrationEnabled, setRegistrationEnabled] = useState(false);
  const [registrationOptionsFailed, setRegistrationOptionsFailed] = useState(false);
  const [registrationOptionsAttempt, setRegistrationOptionsAttempt] = useState(0);
  const [registering, setRegistering] = useState(false);
  const [pending, setPending] = useState(false);
  const [passwordMismatch, setPasswordMismatch] = useState(false);
  const [registered, setRegistered] = useState(false);
  const usernameInput = useRef<HTMLInputElement>(null);
  const passwordInput = useRef<HTMLInputElement>(null);
  const confirmationInput = useRef<HTMLInputElement>(null);
  const busy = checkingSession || pending;
  const action = registering ? '注册' : '登录';

  useEffect(() => {
    let alive = true;
    api.authOptions().then((options) => {
      if (alive) setRegistrationEnabled(options?.registrationEnabled === true);
    }).catch(() => {
      if (alive) setRegistrationOptionsFailed(true);
    });
    return () => { alive = false; };
  }, [registrationOptionsAttempt]);

  function retryRegistrationOptions() {
    setRegistrationOptionsFailed(false);
    setRegistrationOptionsAttempt((attempt) => attempt + 1);
  }

  function switchMode() {
    setRegistering(!registering);
    if (passwordInput.current) passwordInput.current.value = '';
    setPasswordMismatch(false);
    setRegistered(false);
    onError(undefined);
    usernameInput.current?.focus();
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy) return;
    onError(undefined);
    setRegistered(false);
    const data = new FormData(event.currentTarget);
    const username = String(data.get('username'));
    const password = String(data.get('password'));
    if (registering && password !== data.get('passwordConfirmation')) {
      setPasswordMismatch(true);
      confirmationInput.current?.focus();
      return;
    }

    setPending(true);
    try {
      if (registering) {
        await api.register(username, password);
        setRegistering(false);
        setRegistered(true);
        if (passwordInput.current) {
          passwordInput.current.value = '';
          passwordInput.current.focus();
        }
      } else {
        await api.login(username, password);
        onSignedIn((await api.session()).username);
      }
    } catch (cause) {
      onError(errorMessage(cause));
    } finally {
      setPending(false);
    }
  }

  return <main className="login-page">
    <div className="login-head"><Brand /></div>
    <div className="login-content">
      <div className="login-card">
        <h1>{registering ? '注册图片工作室账号' : '登录图片工作室'}</h1>
        <form className="stack" onSubmit={(event) => void submit(event)}>
          <label>用户名<input ref={usernameInput} name="username" required autoComplete="username" readOnly={pending} /></label>
          <label>密码<input ref={passwordInput} type="password" name="password" required
            autoComplete={registering ? 'new-password' : 'current-password'} minLength={registering ? 8 : undefined}
            readOnly={pending} onChange={() => setPasswordMismatch(false)} />
            {registering && <small>至少 8 个字符</small>}
          </label>
          {registering && <label>确认密码<input ref={confirmationInput} type="password" name="passwordConfirmation" required
            autoComplete="new-password" readOnly={pending} aria-invalid={passwordMismatch || undefined}
            aria-describedby={passwordMismatch ? 'password-confirmation-error' : undefined}
            onChange={() => setPasswordMismatch(false)} /></label>}
          {passwordMismatch && <p id="password-confirmation-error" className="alert inline" role="alert">两次输入的密码不一致</p>}
          {error && <p className="alert inline" role="alert">{error}</p>}
          {registered && <p className="quiet-copy" role="status">注册成功，请登录。</p>}
          <button className="button primary full" type="submit" disabled={busy}>
            {checkingSession ? '正在检查会话…' : pending ? `正在${action}…` : action}
          </button>
          {registrationEnabled && <button className="text-button" type="button" disabled={busy} onClick={switchMode}>
            {registering ? '返回登录' : '注册账号'}
          </button>}
          {registrationOptionsFailed && <button className="text-button" type="button" onClick={retryRegistrationOptions}>
            注册状态读取失败，点击重试
          </button>}
        </form>
      </div>
      <div className="login-art" aria-hidden="true"><div /><div /><div /><Sparkles strokeWidth={1.15} size={54} /></div>
    </div>
  </main>;
}

function Workspace({ username, onSignedOut }: { username: string; onSignedOut: () => void }) {
  const [project, setProject] = useState<Project>();
  const [renaming, setRenaming] = useState<Project>();
  const [exporting, setExporting] = useState<Project>();
  const [timeline, setTimeline] = useState<Project>();
  const [assetLibrary, setAssetLibrary] = useState<{ project?: Project; initialAsset?: LibraryAsset }>();
  const [showUsage, setShowUsage] = useState(false);
  const [cutout, setCutout] = useState<{ project: Project; layer: Layer }>();
  const [region, setRegion] = useState<{ project: Project; layer: Layer }>();
  const [original, setOriginal] = useState<{ document: CanvasDocument; revision: number }>();
  const [compare, setCompare] = useState(false);
  const [selected, setSelected] = useState<string>();
  const [draft, setDraft] = useState<CropDraft>();
  const [preview, setPreview] = useState<{
    projectId: string; revision: number; layerId: string; changes: Partial<Layer>; saving: boolean;
  }>();
  const [syncing, setSyncing] = useState<string>();
  const [plan, setPlan] = useState<Plan>();
  const [expiredPlanId, setExpiredPlanId] = useState<string>();
  const [editRun, setEditRun] = useState<Run>();
  const [generationRun, setGenerationRun] = useState<Run>();
  const [chosenPanel, setPanel] = useState<'ai' | 'tools' | 'generation'>();
  const panel = chosenPanel ?? (generationRun && !editRun ? 'generation' : 'ai');
  const [restoring, setRestoring] = useState(true);
  const [offline, setOffline] = useState(!navigator.onLine);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const upload = useRef<HTMLInputElement>(null);
  const append = useRef<HTMLInputElement>(null);
  const quickExport = useRef<AbortController | null>(null);
  const projectRef = useRef<Project | undefined>(undefined);
  const refreshed = useRef('');
  const libraryRequests = useRef(new Map<string, string>());
  const editing = !!editRun && (isRunActive(editRun.status) || syncing === editRun.runId);
  const canvasBusy = busy || restoring || editing;
  const planStale = !!plan && (plan.id === expiredPlanId || !matchesRevision(plan, project));
  const addBlocked = candidateLayerBlockReason(project, editing);
  const libraryTarget = assetLibrary?.project;
  const libraryAddBlocked = libraryTarget && (libraryTarget.id !== project?.id || libraryTarget.revision !== project?.revision)
    ? '作品已更新，请关闭素材库后重新打开。' : candidateLayerBlockReason(libraryTarget, canvasBusy);
  const crop = draft && panel === 'tools' && draft.projectId === project?.id && draft.revision === project.revision
    && draft.layerId === selected ? draft : undefined;
  const snapshotDisabled = !project || canvasBusy || !!crop || !!preview;
  useEffect(() => () => quickExport.current?.abort(), []);
  useEffect(() => {
    setDraft(undefined);
    setPreview(undefined);
  }, [project?.id, project?.revision, panel]);
  useEffect(() => {
    if (!busy && !editing) setPreview((value) => value?.saving ? undefined : value);
  }, [busy, editing]);

  const canvas = preview && project && preview.projectId === project.id && preview.revision === project.revision
    ? { ...project.document, layers: project.document.layers.map((layer) =>
      layer.id === preview.layerId ? { ...layer, ...preview.changes } : layer) }
    : project?.document;
  const activeLayer = canvas?.layers.find((layer) => layer.id === selected);

  const showError = useCallback((cause: unknown) => {
    if (cause instanceof ApiError && cause.status === 401) onSignedOut();
    else setError(errorMessage(cause));
  }, [onSignedOut]);

  // 离线时进度读取由重连恢复。保留单独的写入错误提示，避免误把失败的操作视作成功。
  const showProgressError = useCallback((cause: unknown) => {
    if (cause instanceof TypeError && !navigator.onLine) return;
    showError(cause);
  }, [showError]);

  const open = useCallback((next?: Project) => {
    const current = projectRef.current;
    if (next && current?.id === next.id && current.revision > next.revision) return;
    projectRef.current = next;
    setProject(next);
    setOriginal(next && { document: next.document, revision: next.revision });
    setCompare(false);
    setPlan(undefined);
    setEditRun((run) => next && run?.projectId === next.id && isRunActive(run.status) ? run : undefined);
    setSelected(next?.document.layers.at(-1)?.id);
    const key = `yulight:last-project:${username}`;
    if (next) localStorage.setItem(key, next.id);
    else localStorage.removeItem(key);
  }, [username]);

  const list = useProjectList(username, project, open, showError);
  const updateList = list.update;
  const updateProject = useCallback((next: Project, steps = 1) => {
    updateList(next);
    const previous = projectRef.current;
    if (!previous || !canApplyProject(previous, next)) return false;
    projectRef.current = next;
    setProject(next);
    setSelected((id) => selectionAfterEdit(previous, next, id, steps));
    if (previous.revision !== next.revision) setCompare(false);
    return true;
  }, [updateList]);

  // 刷新和切换作品只恢复快照，后续进度仍由同一套 SSE 和轮询逻辑接管。
  const projectId = project?.id;
  useEffect(() => {
    let attempt: AbortController;
    const markOffline = () => setOffline(true);
    async function restore(online?: Event) {
      setOffline(!navigator.onLine);
      attempt?.abort();
      const controller = new AbortController();
      attempt = controller;
      setRestoring(true);
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)]);
      // 断网期间编辑可能已经完成，此时活跃列表里找不到该任务。
      if (online && projectId) {
        void api.project(projectId, signal).then((latest) => {
          if (!controller.signal.aborted) updateProject(latest);
        }).catch((cause: unknown) => {
          if (!controller.signal.aborted) showProgressError(cause);
        });
      }
      try {
        const active = await api.activeRuns(signal);
        if (controller.signal.aborted) return;
        setGenerationRun((current) => recoverRun(active, current));
        if (projectId && projectRef.current?.id === projectId) {
          setEditRun((current) => recoverRun(active, current, projectId));
        }
      } catch (cause) {
        if (!controller.signal.aborted) showProgressError(cause);
      } finally {
        if (!controller.signal.aborted) setRestoring(false);
      }
    }
    void restore();
    window.addEventListener('offline', markOffline);
    window.addEventListener('online', restore);
    return () => {
      attempt.abort();
      window.removeEventListener('offline', markOffline);
      window.removeEventListener('online', restore);
    };
  }, [projectId, showProgressError, updateProject]);

  const applyEditSnapshot = useCallback((snapshot: Run) => {
    const target = snapshot.projectId ?? projectRef.current?.id;
    if (!target || target !== projectRef.current?.id) return;
    setEditRun(snapshot);
    const version = `${snapshot.runId}:${snapshot.lastEventSequence}`;
    if (refreshed.current !== version) {
      const finished = !isRunActive(snapshot.status);
      if (finished) setSyncing(snapshot.runId);
      void api.project(target, AbortSignal.timeout(10_000)).then((latest) => {
        if (updateProject(latest, snapshot.totalSteps)) refreshed.current = version;
      }).catch((cause) => {
        if (target === projectRef.current?.id) showProgressError(cause);
      }).finally(() => {
        if (finished) setSyncing((id) => id === snapshot.runId ? undefined : id);
      });
    }
  }, [showProgressError, updateProject]);
  useRunUpdates(generationRun, setGenerationRun, showProgressError);
  useRunUpdates(editRun, applyEditSnapshot, showProgressError);

  async function refreshAfterConflict(id: string, cause: ApiError) {
    // 服务端已判定修订冲突。即使随后断网无法刷新，也不能继续保存或确认旧计划。
    if (cause.code === 'REVISION_CONFLICT' && plan?.projectId === id) setExpiredPlanId(plan.id);
    await api.project(id, AbortSignal.timeout(10_000)).then(updateProject).catch(showError);
  }

  async function handleWorkspaceError(cause: unknown, id?: string) {
    showError(cause);
    if (cause instanceof ApiError && cause.status === 409 && id) await refreshAfterConflict(id, cause);
  }

  async function perform(action: () => Promise<unknown>, conflictProjectId = projectRef.current?.id) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (cause) {
      await handleWorkspaceError(cause, conflictProjectId);
    } finally { setBusy(false); }
  }

  async function createProject(assetId: string, title: string) {
    const created = await api.createProject(assetId, title);
    list.created(created);
    open(created);
  }

  async function selectProject(id: string) {
    const latest = await api.project(id);
    updateList(latest);
    open(latest);
  }

  function renameProject(target: Project, title: string) {
    if (canvasBusy || projectRef.current?.id !== target.id) return;
    void perform(async () => {
      const next = await api.renameProject(target.id, target.revision, title);
      if (updateProject(next)) {
        // 仅修改标题不产生新的画布版本，也不应开启空的「编辑前」对比。
        setOriginal((base) => base?.revision === target.revision ? { ...base, revision: next.revision } : base);
      }
    }, target.id);
  }

  function handleDelete(target: Project) {
    if (busy) return;
    void perform(async () => {
      try {
        await api.deleteProject(target.id, target.revision);
      } catch (cause) {
        // 另一窗口可能已经删除了此作品。其他错误仍保留列表，供用户重试。
        if (!(cause instanceof ApiError && cause.status === 404 && cause.code === 'PROJECT_NOT_FOUND')) throw cause;
      }
      list.remove(target.id);
      if (projectRef.current?.id !== target.id) return;
      const neighbor = adjacentProject(list.projects, target.id);
      open(undefined);
      if (neighbor) await selectProject(neighbor.id);
      else {
        const page = await api.projectPage(list.controls.search.trim());
        open(page.items[0]);
      }
    }, target.id);
  }

  function handleUpload(file?: File, layer = false) {
    if (!file || (layer && !project)) return;
    void perform(async () => {
      const asset = await api.upload(file);
      const name = file.name.replace(/\.[^.]+$/, '').slice(0, 80).trim() || '新图片';
      if (layer && project) updateProject(await api.addLayer(project.id, asset.id, project.revision, name));
      else await createProject(asset.id, name);
    });
  }

  function showAssetLibrary(initialAsset?: LibraryAsset) {
    setAssetLibrary({ project: projectRef.current, initialAsset });
  }

  function saveLayerAsset(layer: Layer) {
    void perform(async () => showAssetLibrary(await api.includeLibraryAsset(layer.assetId, layer.name)));
  }

  async function useLibraryAsset(asset: LibraryAsset, mode: 'add' | 'create') {
    if (mode === 'add' && (!libraryTarget || libraryAddBlocked)) {
      throw new Error(libraryAddBlocked ?? '请先打开作品。');
    }
    const target = mode === 'add' ? libraryTarget : undefined;
    const label = asset.originalFilename ? asset.name.replace(/\.(?:jpe?g|png)$/i, '') : asset.name;
    const name = label.slice(0, 120).replace(/[\uD800-\uDBFF]$/, '').trim() || '素材图片';
    const operation = JSON.stringify([target?.id, target?.revision, asset.id, name]);
    const savedKey = libraryRequests.current.get(operation);
    const key = savedKey ?? requestKey();
    // 响应丢失时，手动重试同一次复用沿用幂等键。
    libraryRequests.current.set(operation, key);
    try {
      const signal = AbortSignal.timeout(20_000);
      const result = target
        ? await api.addLayer(target.id, asset.id, target.revision, name, signal, key)
        : await api.createProject(asset.id, name, signal, key);
      const next = savedKey ? await api.project(result.id, AbortSignal.timeout(10_000)) : result;
      libraryRequests.current.delete(operation);
      if (target) {
        if (updateProject(next)) setPanel('tools');
      } else {
        list.created(next);
        open(next);
        setPanel('tools');
      }
      setAssetLibrary(undefined);
    } catch (cause) {
      if (cause instanceof ApiError && cause.status < 500 && cause.status !== 408) libraryRequests.current.delete(operation);
      if (cause instanceof ApiError && cause.status === 401) onSignedOut();
      if (target && cause instanceof ApiError && cause.status === 409) {
        await refreshAfterConflict(target.id, cause);
        throw new Error('画布已更新，请关闭素材库并核对当前作品。');
      }
      if (!(cause instanceof ApiError) || cause.status >= 500 || cause.status === 408) {
        throw new Error('暂时无法确认结果，可使用同一素材重试。');
      }
      throw cause;
    }
  }

  async function checkCandidateResult(projectId: string, cause: unknown) {
    const conflict = cause instanceof ApiError && cause.status === 409;
    if (cause instanceof ApiError && !conflict && cause.status < 500 && cause.status !== 408) throw cause;

    // 超时或断网时服务端可能已经写入。只读回原作品，不重发加层请求。
    let latest: Project;
    try {
      latest = await api.project(projectId, AbortSignal.timeout(10_000));
    } catch (readError) {
      if (readError instanceof ApiError && readError.status === 401) throw readError;
      if (projectRef.current?.id === projectId) {
        setError(conflict ? '画布已变化，暂时无法同步。请重新打开作品后再加入。'
          : '暂时无法确认加入结果，请重新打开作品核对图层，避免重复加入。');
      }
      return;
    }
    if (!updateProject(latest)) return;
    setCompare(false);
    setError(conflict ? '画布已变化，请核对最新内容后再加入。' : '未收到加层确认，请先检查图层，避免重复加入。');
  }

  function handleAddCandidate(assetId: string, candidateNumber: number) {
    if (canvasBusy || !project || addBlocked) return;
    const target = project;
    void perform(async () => {
      let next: Project;
      try {
        next = await api.addLayer(target.id, assetId, target.revision, `生成图 ${candidateNumber}`, AbortSignal.timeout(20_000));
      } catch (cause) {
        return checkCandidateResult(target.id, cause);
      }
      if (updateProject(next)) setPanel('tools');
    });
  }

  function handleTool(layerId: string, tool: ToolId, params: ToolParams) {
    if (!project || canvasBusy) return;
    const layer = project.document.layers.find((item) => item.id === layerId);
    if (!layer || (layer.locked && tool !== 'lock')) return;
    if (tool === 'transform' || tool === 'opacity' || tool === 'move') {
      setPreview({ projectId: project.id, revision: project.revision, layerId, changes: params, saving: true });
    }
    setCompare(false);
    void perform(async () => {
      const run = await api.tool(project.id, project.revision, layerId, tool, params);
      if (projectRef.current?.id === project.id) {
        if (tool === 'crop' || tool === 'cropCanvas') setDraft(undefined);
        setEditRun(run);
      }
    });
  }

  function previewOpacity(value?: number) {
    if (value === undefined || !project || !selected) {
      setPreview((current) => current?.saving ? current : undefined);
      return;
    }
    setCompare(false);
    setPreview({ projectId: project.id, revision: project.revision, layerId: selected, changes: { opacity: value }, saving: false });
  }

  function runAction(kind: 'retry' | 'cancel', generation?: Run, onUpdated?: (run: Run) => void) {
    const run = generation ?? editRun;
    if (!run) return;
    const startProject = projectRef.current?.id;
    void perform(async () => {
      let updated: Run;
      try {
        updated = await api[kind](run.runId);
      } catch (cause) {
        if (!generation || !(cause instanceof ApiError) || cause.status !== 409) throw cause;
        updated = await api.run(run.runId);
        showError(cause);
      }
      if (generation) {
        onUpdated?.(updated);
        setGenerationRun((current) => current && current.runId !== updated.runId && isRunActive(current.status)
          ? current : nextSnapshot(current, updated));
      } else if (projectRef.current?.id === startProject) applyEditSnapshot(updated);
    });
  }

  function handleHistory(action: 'UNDO' | 'REDO') {
    if (project) void perform(async () => updateProject(await api.history(project.id, project.revision, action)));
  }

  async function revisePlan(source: Plan, changes: PlanChange[], key: string) {
    if (canvasBusy || planStale || plan?.id !== source.id || !matchesRevision(source, projectRef.current)) {
      throw new Error('当前计划已不可用，请重新生成。');
    }
    setError(undefined);
    try {
      const next = await api.revisePlan(source, changes, key);
      if (!matchesRevision(next, projectRef.current)) throw new Error('作品已更新，请重新生成计划。');
      setPlan((current) => current?.id === source.id ? next : current);
      return next;
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 409) {
        if (cause.code === 'PLAN_ALREADY_CONFIRMED') {
          setPlan((current) => current?.id === source.id ? undefined : current);
          showError(cause);
        }
        await refreshAfterConflict(source.projectId, cause);
      } else if (cause instanceof ApiError && cause.status === 401) showError(cause);
      throw cause;
    }
  }

  function downloadPng() {
    if (!project || snapshotDisabled || quickExport.current) return;
    const controller = new AbortController();
    quickExport.current = controller;
    void perform(() => exportPng(project, controller.signal)).finally(() => { quickExport.current = null; });
  }

  function showGeneration() {
    setPanel('generation');
    window.requestAnimationFrame(() => document.getElementById('generation')?.focus());
  }

  return <div className="workspace">
    <header className="workspace-head">
      <Brand />
      <div className="workspace-document" aria-live="polite"><h1 title={project?.title}>{project?.title ?? '新建作品'}</h1>
        {project && <button className="icon-button" title="重命名作品" aria-label="重命名作品"
          disabled={canvasBusy || !!crop} onClick={() => setRenaming(project)}><Pencil size={14} /></button>}
        {project && <span>修订 {project.revision}</span>}</div>
      <div className="header-actions">
        <button className="icon-text version-open" title="历史版本" aria-label="历史版本" aria-haspopup="dialog"
          disabled={snapshotDisabled} onClick={() => { setError(undefined); setTimeline(project); }}>
          <History size={17} /><span>历史版本</span>
        </button>
        <button className="icon-button header-icon" title="撤销" aria-label="撤销" disabled={!project?.canUndo || canvasBusy || !!crop} onClick={() => handleHistory('UNDO')}><Undo2 size={17} /></button>
        <button className="icon-button header-icon" title="重做" aria-label="重做" disabled={!project?.canRedo || canvasBusy || !!crop} onClick={() => handleHistory('REDO')}><Redo2 size={17} /></button>
        <div className="export-actions">
          <button className="button primary export" aria-label="导出 PNG" title="按原尺寸导出当前修订的 PNG"
            disabled={snapshotDisabled} onClick={downloadPng}>
            <Download size={16} /> 导出<span> PNG</span>
          </button>
          <button className="button primary export-options" aria-label="导出设置" aria-haspopup="dialog"
            title="导出设置 · 格式、尺寸和质量" disabled={snapshotDisabled} onClick={() => setExporting(project)}>
            <ChevronDown size={16} />
          </button>
        </div>
        <button className="icon-button header-icon" title="账号用量" aria-label="账号用量" aria-haspopup="dialog"
          onClick={() => setShowUsage(true)}><Gauge size={17} /></button>
        <button className="icon-button header-icon account" title={`${username} · 退出登录`} aria-label="退出登录" onClick={() => void perform(async () => { await api.logout(); onSignedOut(); })}><LogOut size={17} /></button>
      </div>
    </header>
    {renaming && <RenameDialog kind="作品" value={renaming.title} busy={canvasBusy}
      stale={project?.id !== renaming.id || project.revision !== renaming.revision}
      onSave={(title) => renameProject(renaming, title)} onClose={() => setRenaming(undefined)} />}
    {exporting && <ExportDialog project={exporting} onClose={() => setExporting(undefined)}
      stale={project?.id !== exporting.id || project.revision !== exporting.revision} />}
    {assetLibrary && <AssetLibraryDialog project={assetLibrary.project} initialAsset={assetLibrary.initialAsset}
      addBlocked={libraryAddBlocked} onUse={useLibraryAsset} onClose={() => setAssetLibrary(undefined)} onUnauthorized={onSignedOut} />}
    {showUsage && <UsageDialog onClose={() => setShowUsage(false)} onUnauthorized={onSignedOut} />}
    {region && <RegionDialog {...region} projects={list.projects} busy={canvasBusy}
      stale={project?.id !== region.project.id || project.revision !== region.project.revision}
      onClose={() => setRegion(undefined)}
      onInvalid={(cause) => {
        setRegion(undefined);
        void perform(() => handleWorkspaceError(cause, region.project.id));
      }}
      onSaved={(result) => {
        setRegion(undefined);
        if (updateProject(result)) {
          setPlan(undefined);
          setEditRun(undefined);
        }
      }} />}
    {cutout && <CutoutDialog {...cutout} projects={list.projects} busy={canvasBusy}
      stale={project?.id !== cutout.project.id || project.revision !== cutout.project.revision}
      onClose={() => setCutout(undefined)}
      onInvalid={(cause) => {
        setCutout(undefined);
        void perform(() => handleWorkspaceError(cause, cutout.project.id));
      }}
      onSaved={(result) => {
        setCutout(undefined);
        if (updateProject(result)) {
          setSelected(appliedSubjectId(cutout.project, result));
          setPlan(undefined);
          setEditRun(undefined);
        }
      }} />}
    {timeline && <VersionDialog project={timeline} busy={canvasBusy} onClose={() => setTimeline(undefined)}
      stale={project?.id !== timeline.id || project.revision !== timeline.revision}
      onInvalid={(cause) => {
        setTimeline(undefined);
        void perform(() => handleWorkspaceError(cause, timeline.id));
      }}
      onSaved={(result, copy) => {
        setTimeline(undefined);
        if (copy) {
          list.created(result);
          open(result);
        } else if (updateProject(result)) {
          setPlan(undefined);
          setEditRun(undefined);
        }
      }} />}
    {offline && <div className="alert workspace-error" role="status">网络已断开，恢复连接后将自动更新任务进度。</div>}
    {error && <div className="alert workspace-error" role="alert"><span>{error}</span><button className="icon-button" aria-label="关闭提示" onClick={() => setError(undefined)}><X size={16} /></button></div>}
    <main className="workspace-body">
      <input ref={upload} type="file" accept="image/png,image/jpeg" hidden onChange={(event) => { handleUpload(event.target.files?.[0]); event.target.value = ''; }} />
      <input ref={append} type="file" accept="image/png,image/jpeg" hidden onChange={(event) => { handleUpload(event.target.files?.[0], true); event.target.value = ''; }} />
      <ProjectSidebar projects={list.projects} controls={list.controls} current={project?.id}
        onSelect={(id) => void perform(() => selectProject(id))}
        onDelete={handleDelete} onUpload={() => upload.current?.click()} onGenerate={showGeneration}
        onLibrary={() => showAssetLibrary()} busy={busy} />
      <CanvasPane key={project?.id ?? 'empty'} current={canvas} revision={project?.revision ?? 0}
        original={project?.revision !== original?.revision ? original?.document : undefined} selected={selected}
        compare={compare} onCompare={setCompare}
        crop={crop} onCrop={(rect) => { if (crop) setDraft({ ...crop, rect }); }}
        onSelect={setSelected} onCommit={(id, next, moveOnly) => moveOnly
          ? handleTool(id, 'move', { x: next.x, y: next.y }) : handleTool(id, 'transform', next)}
        onUpload={() => upload.current?.click()} onGenerate={showGeneration} busy={canvasBusy} />
      <aside className="inspector" aria-label="编辑面板">
        <div className="panel-tabs" aria-label="面板切换">
          <button aria-pressed={panel === 'ai'} onClick={() => setPanel('ai')}><Sparkles size={15} /> AI 修图</button>
          <button aria-pressed={panel === 'tools'} onClick={() => setPanel('tools')}><Layers3 size={15} /> 图层与工具</button>
          {panel === 'generation' && <button className="generated-tab" aria-pressed="true" onClick={() => setPanel('ai')} title="返回 AI 修图">文生图 <X size={13} /></button>}
        </div>
        {panel === 'ai' && <AiPanel project={project} plan={plan} run={editRun} busy={busy || restoring || !!syncing}
          locked={activeLayer?.locked} stale={planStale} onRevise={revisePlan}
          onPlan={(instruction) => project && void perform(async () => {
            const next = await api.plan(project.id, project.revision, instruction, selected);
            if (projectRef.current?.id === project.id) { setEditRun(undefined); setPlan(next); }
          })} onConfirm={() => plan && !canvasBusy && !planStale && matchesRevision(plan, projectRef.current) && void perform(async () => {
            const next = await api.confirm(plan.id);
            if (projectRef.current?.id === plan.projectId) { setCompare(false); setEditRun(next); }
          })}
          onCancel={() => runAction('cancel')} onRetry={() => runAction('retry')} />}
        {crop && <CropPanel draft={crop} onChange={setDraft} busy={canvasBusy} onCancel={() => setDraft(undefined)}
          onApply={() => handleTool(crop.layerId, crop.tool, crop.rect)} />}
        {panel === 'tools' && !crop && <ToolPanel project={project} selected={selected} onSelect={setSelected} onTool={handleTool}
          onCutout={project && !snapshotDisabled ? (layer) => { setError(undefined); setCutout({ project, layer }); } : undefined}
          onRegion={project && !snapshotDisabled ? (layer) => { setError(undefined); setRegion({ project, layer }); } : undefined}
          onSaveAsset={saveLayerAsset}
          onCrop={(value) => { setCompare(false); setDraft(value); }} onOpacity={previewOpacity} opacity={activeLayer?.opacity}
          onAdd={() => append.current?.click()} run={editRun} busy={busy || restoring || !!syncing}
          onCancel={() => runAction('cancel')} onRetry={() => runAction('retry')} />}
        {panel === 'generation' && <GenerationPanel run={generationRun} busy={busy || restoring} projectTitle={project?.title}
          addBlocked={addBlocked} onAdd={handleAddCandidate}
          onGenerate={(prompt, count) => void perform(async () => setGenerationRun(await api.generation(prompt, count)))}
          onCreate={(id, number) => void perform(async () => { await createProject(id, generatedProjectTitle(number)); setPanel('ai'); })}
          onError={showProgressError} onAction={runAction} />}
      </aside>
    </main>
  </div>;
}

export function App() {
  const [username, setUsername] = useState<string>();
  const [checkingSession, setCheckingSession] = useState(true);
  const [error, setError] = useState<string>();
  const signedOut = useCallback(() => setUsername(undefined), []);
  useEffect(() => {
    let alive = true;
    api.session().then((session) => { if (alive) setUsername(session.username); }).catch((cause: unknown) => {
      if (alive && !(cause instanceof ApiError && cause.status === 401)) setError(errorMessage(cause));
    }).finally(() => { if (alive) setCheckingSession(false); });
    return () => { alive = false; };
  }, []);
  return username ? <Workspace username={username} onSignedOut={signedOut} />
    : <Login checkingSession={checkingSession} error={error} onError={setError} onSignedIn={setUsername} />;
}
