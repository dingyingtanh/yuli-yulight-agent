import type { AccountUsagePage, Asset, GenerationPage, InventoryBatch, LibraryAsset, LibraryFilters, LibraryMetadata,
  LibraryPage, OwnUsage, Plan, PlanChange, Project, ProjectPage, ProjectVersion, RegionOptions, RegionRequest,
  Run, ToolId, ToolParams, VersionPage } from './types';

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

async function csrfHeaders(signal?: AbortSignal) {
  const csrf = await request<{ token: string; headerName: string }>('/auth/csrf', { signal });
  return new Headers({ [csrf.headerName]: csrf.token });
}

/** 为一次逻辑提交分配随机标识。网络错误后重试相同内容时可复用该标识。 */
export function requestKey() {
  const random = globalThis.crypto.getRandomValues(new Uint8Array(16));
  return Array.from(random, (byte) => byte.toString(16).padStart(2, '0')).join('');
}

async function post<T>(path: string, payload?: BodyInit, signal?: AbortSignal, key?: string) {
  const headers = await csrfHeaders(signal);
  if (!path.startsWith('/auth/')) {
    headers.set('Idempotency-Key', key ?? requestKey());
  }
  if (typeof payload === 'string') headers.set('Content-Type', 'application/json');
  return request<T>(path, { method: 'POST', headers, body: payload, signal });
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
  /** 读取本人用量、费用估算和素材统计。只接受当前会话，无需提供账号名。 */
  ownUsage: (signal?: AbortSignal) => request<OwnUsage>('/usage', { signal }),
  /** 管理员按账号分页查看用量及容量统计，非管理员返回 403。 */
  accountUsages: (before?: string, signal?: AbortSignal) =>
    request<AccountUsagePage>('/usage/admin/accounts' + (before ? `?before=${encodeURIComponent(before)}` : ''), { signal }),
  /** 管理员盘点目标账号的一批旧素材，读取现有对象元数据并记录字节数。 */
  inventoryStorage: (owner: string, after?: string) =>
    post<InventoryBatch>('/usage/admin/storage-inventory', json({ owner, after }), AbortSignal.timeout(30_000)),
  /** 按名称查找本账号的作品，翻页时使用相同的查询词和上次返回的游标。 */
  projectPage: (query: string, before?: string, signal?: AbortSignal) => {
    const params = new URLSearchParams();
    if (query) params.set('query', query);
    if (before) params.set('before', before);
    return request<ProjectPage>('/projects/page' + (params.size ? '?' + params : ''), { signal });
  },
  /** 修改本人作品的名称。修订号不匹配或有编辑任务占用时返回 409。 */
  renameProject: (id: string, baseRevision: number, title: string) =>
    post<Project>(`/projects/${id}/rename`, json({ baseRevision, title })),
  /** 读取当前账号的作品快照，可通过 signal 限制等待时间。 */
  project: (id: string, signal?: AbortSignal) => request<Project>(`/projects/${id}`, { signal }),
  /** 删除当前账号确认过的作品版本。若版本已变化或作品仍在编辑，服务端返回冲突。 */
  deleteProject: async (id: string, baseRevision: number) =>
    request<void>(`/projects/${encodeURIComponent(id)}?baseRevision=${baseRevision}`, {
      method: 'DELETE', headers: await csrfHeaders(),
    }),
  /** 上传 PNG 或 JPEG 到本账号。重试同一上传可复用 key。 */
  upload: (file: File, signal?: AbortSignal, key?: string) => {
    const data = new FormData();
    data.set('file', file);
    return post<Asset>('/assets', data, signal, key);
  },
  /** 搜索本人素材库。翻页沿用筛选条件和上一页的游标。 */
  assetLibrary: (filters: LibraryFilters, signal?: AbortSignal) => {
    const params = new URLSearchParams();
    if (filters.query) params.set('query', filters.query);
    if (filters.category === null) params.set('uncategorized', 'true');
    else if (filters.category) params.set('category', filters.category);
    if (filters.favoritesOnly) params.set('favoritesOnly', 'true');
    if (filters.before) params.set('before', filters.before);
    return request<LibraryPage>('/asset-library' + (params.size ? '?' + params : ''), { signal });
  },
  /** 纳入本人已有素材。已有条目直接返回，其他账号的图片返回 404。 */
  includeLibraryAsset: (id: string, name: string) =>
    post<LibraryAsset>(`/asset-library/${encodeURIComponent(id)}/include`, json({ name }), AbortSignal.timeout(15_000)),
  /** 修改本人素材的收藏或分类。空分类会清除现有分类。 */
  updateLibraryAsset: (id: string, changes: LibraryMetadata) =>
    post<LibraryAsset>(`/asset-library/${encodeURIComponent(id)}/metadata`, json(changes), AbortSignal.timeout(15_000)),
  createProject: (assetId: string, title: string, signal?: AbortSignal, key?: string) =>
    post<Project>('/projects', json({ assetId, title }), signal, key),
  /** 把本人素材添加到指定作品的顶层。版本冲突返回 409，取消等待不保证服务端取消写入。 */
  addLayer: (id: string, assetId: string, baseRevision: number, name: string, signal?: AbortSignal, key?: string) =>
    post<Project>(`/projects/${id}/layers`, json({ assetId, baseRevision, name }), signal, key),
  generation: (prompt: string, count: number) => post<Run>('/generations', json({ prompt, count })),
  /** 分页读取当前账号的生成记录。before 使用上一页返回的游标，省略时从最新记录开始。 */
  generations: (before?: string, signal?: AbortSignal) =>
    request<GenerationPage>(before ? `/generations?before=${encodeURIComponent(before)}` : '/generations', { signal }),
  /** 只读恢复本账号正在排队或执行的任务，不创建新任务。 */
  activeRuns: (signal?: AbortSignal) => request<Run[]>('/runs/active', { signal }),
  tool: (id: string, baseRevision: number, layerId: string, toolId: ToolId, params: ToolParams) =>
    post<Run>(`/projects/${id}/tool-runs`, json({ baseRevision, layerId, toolId, params })),
  history: (id: string, baseRevision: number, action: 'UNDO' | 'REDO') =>
    post<Project>(`/projects/${id}/history-actions`, json({ baseRevision, action })),
  /** 只读恢复本人当前图层的框选候选与可用额度。 */
  regionOptions: (id: string, layerId: string, baseRevision: number, signal: AbortSignal) =>
    request<RegionOptions>(`/projects/${id}/region-options?layerId=${layerId}&baseRevision=${baseRevision}`, { signal }),
  /** 创建候选。未确认外发时禁止提交云端请求，超限返回 429，网络超时不会自动重发。 */
  createRegion: (id: string, value: RegionRequest, key: string) =>
    post<Run>(`/projects/${id}/region-runs`, json(value), AbortSignal.timeout(25_000), key),
  /** 放弃本人作品的候选，禁止后续采纳，不修改画布。 */
  discardRegion: (id: string, runId: string) =>
    post<Run>(`/projects/${id}/region-runs/${runId}/discard`, undefined, AbortSignal.timeout(15_000)),
  /** 采纳指定候选。作品过期或候选已失效返回 409，重试同一操作复用提交标识。 */
  applyRegion: (id: string, runId: string, baseRevision: number, key: string) =>
    post<Project>(`/projects/${id}/region-runs/${runId}/apply`, json({ baseRevision }), AbortSignal.timeout(20_000), key),
  /** 将原素材分辨率的单通道蒙版采纳到本人作品。背景为纯色或本人素材，旧修订返回 409。 */
  cutout: (id: string, layerId: string, baseRevision: number, width: number, height: number,
    mask: Uint8ClampedArray, background: { color: string } | { assetId: string } | undefined, key: string) => {
    const params = new URLSearchParams({ layerId, baseRevision: String(baseRevision), width: String(width), height: String(height) });
    if (background && 'color' in background) params.set('backgroundColor', background.color);
    if (background && 'assetId' in background) params.set('backgroundAssetId', background.assetId);
    const body = new Blob([new Uint8Array(mask)], { type: 'application/octet-stream' });
    return post<Project>(`/projects/${id}/cutouts?${params}`, body, AbortSignal.timeout(45_000), key);
  },
  /** 按上一页的游标读取本人作品的版本。作品已删除或无权访问时返回 404。 */
  versions: (id: string, before?: string, signal?: AbortSignal) =>
    request<VersionPage>(`/projects/${id}/versions` + (before ? '?before=' + encodeURIComponent(before) : ''), { signal }),
  /** 读取本人作品下指定的快照，用于预览跨页的任务起点。 */
  version: (id: string, versionId: string, signal?: AbortSignal) =>
    request<ProjectVersion>(`/projects/${id}/versions/${versionId}`, { signal }),
  /** 将本人选中的版本另存为新作品，原修订变化时返回 409。同内容重试沿用 key。 */
  copyVersion: (id: string, versionId: string, baseRevision: number, title: string, key: string) =>
    post<Project>(`/projects/${id}/versions/${versionId}/copy`, json({ baseRevision, title }), AbortSignal.timeout(20_000), key),
  /** 在本人原作品上追加可撤销版本，修订变化或任务占用时返回 409。同内容重试沿用 key。 */
  restoreVersion: (id: string, versionId: string, baseRevision: number, key: string) =>
    post<Project>(`/projects/${id}/versions/${versionId}/restore`, json({ baseRevision }), AbortSignal.timeout(20_000), key),
  plan: (id: string, baseRevision: number, instruction: string, layerId?: string) =>
    post<Plan>(`/projects/${id}/plans`, json({ baseRevision, instruction, layerId })),
  /** 基于本人待确认计划的原修订另存草案。修订冲突或计划已提交时返回 409，不执行任何编辑。 */
  revisePlan: (plan: Plan, changes: PlanChange[], key: string) =>
    post<Plan>(`/plans/${plan.id}/drafts`, json({ baseRevision: plan.baseRevision, changes }), AbortSignal.timeout(15_000), key),
  confirm: (id: string) => post<Run>(`/plans/${id}/confirmations`),
  /** 读取本账号的运行快照，可在切换历史记录时中止请求。 */
  run: (id: string, signal?: AbortSignal) => request<Run>(`/runs/${id}`, { signal }),
  events: (id: string, after: number) => new EventSource(`${base}/runs/${id}/events?after=${after}`),
  retry: (id: string) => post<Run>(`/runs/${id}/retries`),
  /** 取消本人任务。已外发的云端框选返回 409，停止等待不保证取消成功。 */
  cancel: (id: string, signal?: AbortSignal) => post<Run>(`/runs/${id}/cancellations`, undefined, signal),
};
