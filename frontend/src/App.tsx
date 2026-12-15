import { Download, Layers3, LogOut, Redo2, Sparkles, Undo2, X } from 'lucide-react';
import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { api, ApiError, assetContent } from './api';
import { CanvasPane, exportPng } from './CanvasPane';
import { AiPanel, Brand, ProjectSidebar, RunStatus, ToolPanel } from './Panels';
import { adjacentProject, updateProjectList } from './projects';
import { isRunActive } from './runs';
import type { CanvasDocument, Plan, Project, Run, ToolId, ToolParams } from './types';
import { useRunUpdates } from './useRunUpdates';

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

function GenerationPanel({ run, onGenerate, onUse, onRetry, onCancel, busy }: {
  run?: Run;
  onGenerate: (prompt: string, count: number) => void;
  onUse: (id: string) => void;
  onRetry: () => void;
  onCancel: () => void;
  busy: boolean;
}) {
  const [prompt, setPrompt] = useState('');
  const [count, setCount] = useState(4);
  return <div className="panel-body">
    <h2 className="inspector-title">文生图</h2>
    <p className="quiet-copy">用文字描述你想生成的素材。</p>
    <form className="prompt-form" onSubmit={(event) => { event.preventDefault(); onGenerate(prompt.trim(), count); }}>
      <label htmlFor="generation" className="field-label">图片描述</label>
      <textarea id="generation" maxLength={1200} rows={5} value={prompt} onChange={(event) => setPrompt(event.target.value)}
        placeholder="例如：晨光中的山谷，低饱和度，胶片质感" />
      <label className="select-label">候选数量 <select value={count} onChange={(event) => setCount(Number(event.target.value))}>
        <option value={1}>1 张</option><option value={2}>2 张</option><option value={3}>3 张</option><option value={4}>4 张</option>
      </select></label>
      <button className="button primary full" disabled={busy || !prompt.trim() || !!(run && isRunActive(run.status))}><Sparkles size={16} /> 生成图片</button>
    </form>
    <RunStatus run={run} onCancel={onCancel} onRetry={onRetry} submitting={busy} />
    {!!run?.assetIds?.length && <section className="candidates" aria-label="生成结果">
      <h3>选择一张开始编辑</h3>
      <div className="candidate-grid">{run.assetIds.map((id, index) => <button key={id} title={`使用候选图 ${index + 1}`}
        onClick={() => onUse(id)} disabled={busy}><img src={assetContent(id)} alt={`候选图 ${index + 1}`} /></button>)}</div>
    </section>}
  </div>;
}

function Workspace({ username, onSignedOut }: { username: string; onSignedOut: () => void }) {
  const [projects, setProjects] = useState<Project[]>([]);
  const [project, setProject] = useState<Project>();
  const [original, setOriginal] = useState<{ document: CanvasDocument; revision: number }>();
  const [selected, setSelected] = useState<string>();
  const [plan, setPlan] = useState<Plan>();
  const [editRun, setEditRun] = useState<Run>();
  const [generationRun, setGenerationRun] = useState<Run>();
  const [panel, setPanel] = useState<'ai' | 'tools' | 'generation'>('ai');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string>();
  const upload = useRef<HTMLInputElement>(null);
  const append = useRef<HTMLInputElement>(null);
  const projectRef = useRef<string | undefined>(undefined);
  const refreshed = useRef('');

  const showError = useCallback((cause: unknown) => {
    if (cause instanceof ApiError && cause.status === 401) onSignedOut();
    else setError(errorMessage(cause));
  }, [onSignedOut]);

  const updateProject = useCallback((next: Project) => {
    setProjects((current) => updateProjectList(current, next));
    if (projectRef.current !== next.id) return;
    setProject((current) => current?.id === next.id && current.revision > next.revision ? current : next);
    setSelected((id) => next.document.layers.some((layer) => layer.id === id) ? id : next.document.layers.at(-1)?.id);
  }, []);

  const open = useCallback((next?: Project) => {
    projectRef.current = next?.id;
    setOriginal(next && { document: next.document, revision: next.revision });
    setPlan(undefined);
    setEditRun(undefined);
    setSelected(next?.document.layers.at(-1)?.id);
    const key = `yulight:last-project:${username}`;
    if (next) {
      updateProject(next);
      localStorage.setItem(key, next.id);
    } else {
      setProject(undefined);
      localStorage.removeItem(key);
    }
  }, [updateProject, username]);

  const openFromList = useCallback((items: Project[], preferredId?: string | null) => {
    setProjects(items);
    open(items.find((item) => item.id === preferredId) ?? items[0]);
  }, [open]);

  useEffect(() => {
    let alive = true;
    api.projects().then((items) => {
      if (alive) openFromList(items, localStorage.getItem(`yulight:last-project:${username}`));
    }).catch((cause: unknown) => { if (alive) showError(cause); });
    return () => { alive = false; };
  }, [openFromList, showError, username]);

  const applyEditSnapshot = useCallback((snapshot: Run) => {
    const target = snapshot.projectId ?? projectRef.current;
    if (!target || target !== projectRef.current) return;
    setEditRun(snapshot);
    const version = `${snapshot.runId}:${snapshot.lastEventSequence}`;
    if (refreshed.current !== version) {
      refreshed.current = version;
      void api.project(target).then(updateProject).catch((cause) => {
        if (target === projectRef.current) showError(cause);
      });
    }
  }, [showError, updateProject]);
  useRunUpdates(generationRun, setGenerationRun, showError);
  useRunUpdates(editRun, applyEditSnapshot, showError);

  async function perform(action: () => Promise<unknown>, conflictProjectId = projectRef.current) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (cause) {
      showError(cause);
      if (cause instanceof ApiError && cause.status === 409 && conflictProjectId) {
        await api.project(conflictProjectId).then(updateProject).catch(showError);
      }
    } finally { setBusy(false); }
  }

  async function createProject(assetId: string, title: string) {
    const created = await api.createProject(assetId, title);
    setProjects((current) => [created, ...current]);
    open(created);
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
      setProjects((current) => current.filter((item) => item.id !== target.id));
      if (projectRef.current !== target.id) return;
      const neighbor = adjacentProject(projects, target.id);
      open(undefined);
      openFromList(await api.projects(), neighbor?.id);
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

  function handleTool(layerId: string, tool: ToolId, params: ToolParams) {
    if (!project || (editRun && isRunActive(editRun.status))) return;
    void perform(async () => {
      const run = await api.tool(project.id, project.revision, layerId, tool, params);
      if (projectRef.current === project.id) setEditRun(run);
    });
  }

  function runAction(kind: 'retry' | 'cancel', isGeneration = false) {
    const run = isGeneration ? generationRun : editRun;
    if (!run) return;
    const startProject = projectRef.current;
    void perform(async () => {
      const updated = await api[kind](run.runId);
      if (isGeneration) setGenerationRun(updated);
      else if (projectRef.current === startProject) applyEditSnapshot(updated);
    });
  }

  function handleHistory(action: 'UNDO' | 'REDO') {
    if (project) void perform(async () => updateProject(await api.history(project.id, project.revision, action)));
  }

  function showGeneration() {
    setPanel('generation');
    window.requestAnimationFrame(() => document.getElementById('generation')?.focus());
  }

  return <div className="workspace">
    <header className="workspace-head">
      <Brand />
      <div className="workspace-document" aria-live="polite"><h1>{project?.title ?? '新建作品'}</h1>
        {project && <span>修订 {project.revision}</span>}</div>
      <div className="header-actions">
        <button className="icon-button header-icon" title="撤销" aria-label="撤销" disabled={!project?.canUndo || busy} onClick={() => handleHistory('UNDO')}><Undo2 size={17} /></button>
        <button className="icon-button header-icon" title="重做" aria-label="重做" disabled={!project?.canRedo || busy} onClick={() => handleHistory('REDO')}><Redo2 size={17} /></button>
        <button className="button primary export" disabled={!project || busy} onClick={() => project && void perform(() => exportPng(project))}><Download size={16} /> 导出<span> PNG</span></button>
        <button className="icon-button header-icon account" title={`${username} · 退出登录`} aria-label="退出登录" onClick={() => void perform(async () => { await api.logout(); onSignedOut(); })}><LogOut size={17} /></button>
      </div>
    </header>
    {error && <div className="alert workspace-error" role="alert"><span>{error}</span><button className="icon-button" aria-label="关闭提示" onClick={() => setError(undefined)}><X size={16} /></button></div>}
    <main className="workspace-body">
      <input ref={upload} type="file" accept="image/png,image/jpeg" hidden onChange={(event) => { handleUpload(event.target.files?.[0]); event.target.value = ''; }} />
      <input ref={append} type="file" accept="image/png,image/jpeg" hidden onChange={(event) => { handleUpload(event.target.files?.[0], true); event.target.value = ''; }} />
      <ProjectSidebar projects={projects} current={project?.id} onSelect={(id) => void perform(async () => open(await api.project(id)))}
        onDelete={handleDelete} onUpload={() => upload.current?.click()} onGenerate={showGeneration} busy={busy} />
      <CanvasPane key={project?.id ?? 'empty'} current={project?.document}
        original={project?.revision !== original?.revision ? original?.document : undefined} selected={selected}
        onSelect={setSelected} onMove={(id, x, y) => handleTool(id, 'move', { x, y })}
        onUpload={() => upload.current?.click()} onGenerate={showGeneration} busy={busy || !!(editRun && isRunActive(editRun.status))} />
      <aside className="inspector" aria-label="编辑面板">
        <div className="panel-tabs" aria-label="面板切换">
          <button aria-pressed={panel === 'ai'} onClick={() => setPanel('ai')}><Sparkles size={15} /> AI 修图</button>
          <button aria-pressed={panel === 'tools'} onClick={() => setPanel('tools')}><Layers3 size={15} /> 图层与工具</button>
          {panel === 'generation' && <button className="generated-tab" aria-pressed="true" onClick={() => setPanel('ai')} title="返回 AI 修图">文生图 <X size={13} /></button>}
        </div>
        {panel === 'ai' && <AiPanel project={project} plan={plan} run={editRun} busy={busy}
          onPlan={(instruction) => project && void perform(async () => {
            const next = await api.plan(project.id, project.revision, instruction, selected);
            if (projectRef.current === project.id) { setEditRun(undefined); setPlan(next); }
          })} onConfirm={() => plan && void perform(async () => { const next = await api.confirm(plan.id); if (projectRef.current === plan.projectId) setEditRun(next); })}
          onCancel={() => runAction('cancel')} onRetry={() => runAction('retry')} />}
        {panel === 'tools' && <ToolPanel project={project} selected={selected} onSelect={setSelected} onTool={handleTool}
          onAdd={() => append.current?.click()} run={editRun} busy={busy} onCancel={() => runAction('cancel')} onRetry={() => runAction('retry')} />}
        {panel === 'generation' && <GenerationPanel run={generationRun} busy={busy}
          onGenerate={(prompt, count) => void perform(async () => setGenerationRun(await api.generation(prompt, count)))}
          onUse={(id) => void perform(async () => { await createProject(id, '生成图片'); setPanel('ai'); })}
          onCancel={() => runAction('cancel', true)} onRetry={() => runAction('retry', true)} />}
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
