import type { ProjectVersion, VersionPage } from './types';

/** 仅拼接打开窗口时同一修订的快照。返回空值表示需要先重新同步作品。 */
export function appendVersions(revision: number, previous: VersionPage | undefined, page: VersionPage) {
  if (revision !== page.revision || (previous && previous.currentVersionId !== page.currentVersionId)) return;
  return previous ? { ...page, items: [...previous.items, ...page.items] } : page;
}

/** 保留服务端时间顺序，只归并明确属于同一次 AI 编辑的连续步骤。 */
export function groupVersions(items: ProjectVersion[]) {
  const groups: ProjectVersion[][] = [];
  for (const item of items) {
    const last = groups.at(-1);
    if (item.source === 'AGENT' && item.runId && last?.[0].source === 'AGENT' && last[0].runId === item.runId) {
      last.push(item);
    } else groups.push([item]);
  }
  return groups;
}

/** 为副本后缀预留长度，避免在服务端 120 个 UTF-16 码元的上限处截断表情。 */
export function copyTitle(original: string) {
  const suffix = ' · 副本';
  const name = original.replace(/[\u0000-\u001f\u007f-\u009f]/g, ' ').trim() || '未命名作品';
  return name.slice(0, 120 - suffix.length).replace(/[\uD800-\uDBFF]$/, '').trimEnd() + suffix;
}
