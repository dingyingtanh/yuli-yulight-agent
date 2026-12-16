import type { GenerationRecord, Run } from './types';

const activeStatuses = new Set(['QUEUED', 'PENDING', 'RUNNING', 'WAITING', 'WAITING_PROVIDER', 'POLLING', 'RETRYING']);

export function isRunActive(status?: string) {
  return status === undefined || activeStatuses.has(status.toUpperCase());
}

export function nextSnapshot(previous: Run | undefined, incoming: Run) {
  if (previous?.runId === incoming.runId && previous.lastEventSequence > incoming.lastEventSequence) {
    return previous;
  }
  return incoming;
}

/** 保留正在订阅的任务，否则恢复最新的同类任务。省略作品 ID 时仅匹配文生图。 */
export function recoverRun(active: Run[], current: Run | undefined, projectId?: string) {
  if (current && isRunActive(current.status)) return current;
  // 框选只生成候选，由框选窗口按图层恢复，不能当成已提交的画布编辑。
  return active.find((run) => !run.kind?.startsWith('REGION_')
    && (run.projectId ?? undefined) === projectId && isRunActive(run.status)
    && (run.runId !== current?.runId || run.lastEventSequence > current.lastEventSequence)) ?? current;
}

/** 依照服务端分页顺序去重，避免旧页覆盖较新的进度和候选图。 */
export function mergeGenerations(current: GenerationRecord[], page: GenerationRecord[]) {
  const entries = new Map(current.map((entry) => [entry.runId, entry]));
  for (const entry of page) {
    const previous = entries.get(entry.runId);
    if (!previous || previous.lastEventSequence < entry.lastEventSequence) entries.set(entry.runId, entry);
  }
  return [...entries.values()];
}

export const runLabels: Record<string, string> = {
  PENDING: '等待执行', QUEUED: '等待执行', RUNNING: '正在处理', WAITING: '等待模型',
  WAITING_PROVIDER: '等待模型', POLLING: '等待模型', SUCCEEDED: '已完成', FAILED: '执行失败',
  PAUSED: '已暂停', CANCELLED: '已取消', DISCARDED: '已放弃', CONFLICTED: '画布有更新', NEEDS_RECONCILIATION: '待核对',
};
