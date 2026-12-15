import type { Run } from './types';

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

export const runLabels: Record<string, string> = {
  PENDING: '等待执行', QUEUED: '等待执行', RUNNING: '正在处理', WAITING: '等待模型',
  WAITING_PROVIDER: '等待模型', POLLING: '等待模型', SUCCEEDED: '已完成', FAILED: '执行失败',
  PAUSED: '已暂停', CANCELLED: '已取消', CONFLICTED: '画布有更新', NEEDS_RECONCILIATION: '待核对',
};
