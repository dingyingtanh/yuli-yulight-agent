/** 图层坐标是变换后的左上角。旧快照缺少缩放、不透明度和锁定值时按 1、1、1、false 使用。 */
export type Layer = {
  id: string;
  assetId: string;
  name: string;
  x: number;
  y: number;
  rotation: number;
  visible: boolean;
  scaleX?: number;
  scaleY?: number;
  opacity?: number;
  locked?: boolean;
};

export type CanvasDocument = {
  schemaVersion: number;
  width: number;
  height: number;
  layers: Layer[];
};

export type Project = {
  id: string;
  title: string;
  revision: number;
  document: CanvasDocument;
  canUndo: boolean;
  canRedo: boolean;
};

/** 本账号的一页作品。下一页沿用搜索词并传入 nextCursor，空值表示已经到达末页。 */
export type ProjectPage = { items: Project[]; nextCursor: string | null };

/** 本人作品的不可变快照。旧记录可缺少来源，AI 任务的起点可能在更早的一页。 */
export type ProjectVersion = {
  id: string;
  createdAt: string;
  document: CanvasDocument;
  source?: 'CREATE' | 'ADD_LAYER' | 'MANUAL' | 'AGENT' | 'RESTORE' | 'COPY' | 'CUTOUT'
    | 'REGION_ERASE' | 'REGION_REPLACE' | null;
  toolId?: ToolId | null;
  runId?: string | null;
  stepNumber?: number | null;
  taskBaseVersionId?: string | null;
};

/** 版本按保存时间倒序，撤销后 currentVersionId 可能指向较早一页。 */
export type VersionPage = {
  revision: number;
  currentVersionId: string;
  items: ProjectVersion[];
  nextCursor: string | null;
};

/** 手动和计划编辑共用的工具标识及参数。复制和移除无需额外参数。 */
export type ToolId = 'crop' | 'cropCanvas' | 'rotate' | 'adjust' | 'move' | 'transform' | 'opacity' | 'lock'
  | 'visibility' | 'reorder' | 'rename' | 'duplicate' | 'remove';
export type ToolParams = Record<string, number | boolean | string>;
export type Asset = { id: string; contentType: string; width: number; height: number; contentUrl: string };

/** 本账号素材库中的条目。来源为未知时，原始文件名可能缺失。 */
export type LibraryAsset = Pick<Asset, 'id' | 'width' | 'height' | 'contentUrl'> & {
  name: string;
  originalFilename?: string | null;
  source: 'UPLOAD' | 'GENERATED' | 'UNKNOWN';
  category?: string | null;
  favorite: boolean;
};

/** 素材库的分页条件。category 为空表示仅查看未分类，省略表示所有分类。 */
export type LibraryFilters = { query?: string; category?: string | null; favoritesOnly?: boolean; before?: string };
export type LibraryPage = { items: LibraryAsset[]; nextCursor?: string | null; categories: string[] };
/** 单独更新指定字段。空字符串清除分类。 */
export type LibraryMetadata = Partial<Pick<LibraryAsset, 'favorite'>> & { category?: string };

/** 本账号计量的今日模型额度和近 30 天用量，费用为人民币估算值。 */
export type ModelUsageSummary = {
  enforced: boolean;
  generationToday: number;
  generationDailyLimit: number;
  planToday: number;
  planDailyLimit: number;
  regionToday: number;
  imageCount30Days: number;
  promptTokens30Days: number;
  completionTokens30Days: number;
  estimatedCost30Days: number;
  pending30Days: number;
  unpriced30Days: number;
};

/** 已盘点素材的实际字节数与总素材数量。unknown 记录尚未取得大小的旧素材。 */
export type StorageUsageSummary = {
  bytes: number;
  assets: number;
  unknown: number;
  limitBytes: number;
  enforced: boolean;
};

export type AccountUsage = { owner: string; models: ModelUsageSummary; storage: StorageUsageSummary };
/** admin 由服务端按当前账号判断，用于控制汇总界面的入口。 */
export type OwnUsage = AccountUsage & { admin: boolean };
export type AccountUsagePage = { items: AccountUsage[]; nextCursor?: string | null };
/** 旧素材的一批只读对象元数据盘点，nextCursor 为空表示当前扫描已经结束。 */
export type InventoryBatch = { scanned: number; measured: number; failed: number; nextCursor?: string | null };

export type Step = { id: string; toolId: ToolId; layerId: string; params: ToolParams; dependsOn: string[] };
/** 调整既有步骤时提交该步完整参数，工具、图层和依赖沿用服务端保存的计划。 */
export type PlanChange = { stepId: string; params: ToolParams };
export type Plan = { id: string; projectId: string; baseRevision: number; status: string; steps: Step[]; runId?: string };

export type Run = {
  kind?: string;
  runId: string;
  status: string;
  lastEventSequence: number;
  projectId?: string;
  planId?: string;
  assetIds?: string[];
  message?: string;
  completedSteps?: number;
  totalSteps?: number;
  model?: string | null;
  width?: number | null;
  height?: number | null;
};

/** 选框为画布整数像素。图片替换只传已有素材 ID，云端指令需单独确认。 */
export type RegionRequest = {
  layerId: string;
  baseRevision: number;
  rect: import('./region').RegionRect;
  operation: 'ERASE' | 'REPLACE';
  replacementAssetId?: string;
  cloud: boolean;
  confirmed: boolean;
  prompt?: string;
};

/** 本账号的云端可用性、今日剩余额度和本图层当前修订最近一次框选任务。 */
export type RegionOptions = {
  cloudEnabled: boolean;
  remaining: number;
  cloudBusy: boolean;
  sizeSupported: boolean;
  width: number;
  height: number;
  latest?: { run: Run; request: RegionRequest } | null;
};

/** 本人文生图任务的展示信息。历史记录可能没有当时的模型和尺寸。 */
export type GenerationRecord = Run & {
  createdAt: string;
  prompt: string;
  count: number;
  assetIds: string[];
  model: string | null;
  width: number | null;
  height: number | null;
};

/** 生成记录的分页结果，nextCursor 为空时已到最后一页。 */
export type GenerationPage = { items: GenerationRecord[]; nextCursor: string | null };
