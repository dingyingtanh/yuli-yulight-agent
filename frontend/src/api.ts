import type { Asset, Plan, Project, Run, ToolId, ToolParams } from './types';

const base = '/api/v1';

/** 保留 HTTP 状态和服务端业务码，供工作区区分资源已不存在与请求失败。 */
export class ApiError extends Error {
  constructor(readonly status: number, message: string, readonly code?: string) {
    super(message);
  }
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(base + path, { credentials: 'same-origin', ...init });
  if (!response.ok) {
    const body: { code?: string; message?: string; detail?: string } | null = await response.json().catch(() => null);
    const fallback = response.status === 401 ? '请重新登录' : `请求未完成（${response.status}）`;
    throw new ApiError(response.status, body?.message || body?.detail || fallback, body?.code);
  }
  const text = await response.text();
  return text ? JSON.parse(text) as T : undefined as T;
}

async function csrfHeaders() {
  const csrf = await request<{ token: string; headerName: string }>('/auth/csrf');
  return new Headers({ [csrf.headerName]: csrf.token });
}

async function post<T>(path: string, payload?: BodyInit) {
  const headers = await csrfHeaders();
  if (!path.startsWith('/auth/')) {
    const random = globalThis.crypto.getRandomValues(new Uint8Array(16));
    headers.set('Idempotency-Key', Array.from(random, (byte) => byte.toString(16).padStart(2, '0')).join(''));
  }
  if (typeof payload === 'string') headers.set('Content-Type', 'application/json');
  return request<T>(path, { method: 'POST', headers, body: payload });
}

const json = JSON.stringify;

export function assetContent(id: string) {
  return `${base}/assets/${encodeURIComponent(id)}/content`;
}

export const api = {
  /** 查询服务端当前是否开放自助注册。 */
  authOptions: () => request<{ registrationEnabled: boolean }>('/auth/options'),
  session: () => request<{ username: string }>('/auth/session'),
  login: (username: string, password: string) => post<void>('/auth/login', new URLSearchParams({ username, password })),
  /** 创建数据库账号，成功后由用户登录以建立会话。 */
  register: (username: string, password: string) => post<void>('/auth/register', json({ username, password })),
  logout: () => post<void>('/auth/logout'),
  projects: () => request<Project[]>('/projects'),
  project: (id: string) => request<Project>(`/projects/${id}`),
  /** 删除当前账号确认过的作品版本。若版本已变化或作品仍在编辑，服务端返回冲突。 */
  deleteProject: async (id: string, baseRevision: number) =>
    request<void>(`/projects/${encodeURIComponent(id)}?baseRevision=${baseRevision}`, {
      method: 'DELETE', headers: await csrfHeaders(),
    }),
  upload: (file: File) => {
    const data = new FormData();
    data.set('file', file);
    return post<Asset>('/assets', data);
  },
  createProject: (assetId: string, title: string) => post<Project>('/projects', json({ assetId, title })),
  addLayer: (id: string, assetId: string, baseRevision: number, name: string) =>
    post<Project>(`/projects/${id}/layers`, json({ assetId, baseRevision, name })),
  generation: (prompt: string, count: number) => post<Run>('/generations', json({ prompt, count })),
  tool: (id: string, baseRevision: number, layerId: string, toolId: ToolId, params: ToolParams) =>
    post<Run>(`/projects/${id}/tool-runs`, json({ baseRevision, layerId, toolId, params })),
  history: (id: string, baseRevision: number, action: 'UNDO' | 'REDO') =>
    post<Project>(`/projects/${id}/history-actions`, json({ baseRevision, action })),
  plan: (id: string, baseRevision: number, instruction: string, layerId?: string) =>
    post<Plan>(`/projects/${id}/plans`, json({ baseRevision, instruction, layerId })),
  confirm: (id: string) => post<Run>(`/plans/${id}/confirmations`),
  run: (id: string) => request<Run>(`/runs/${id}`),
  events: (id: string, after: number) => new EventSource(`${base}/runs/${id}/events?after=${after}`),
  retry: (id: string) => post<Run>(`/runs/${id}/retries`),
  cancel: (id: string) => post<Run>(`/runs/${id}/cancellations`),
};
