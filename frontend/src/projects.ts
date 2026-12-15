import type { Project } from './types';

/** 只更新仍在列表内的作品，避免迟到的编辑响应重新插入已删除的作品。 */
export function updateProjectList(current: Project[], next: Project) {
  return current.map((item) => item.id === next.id && item.revision <= next.revision ? next : item);
}

/** 删除当前作品时优先打开下一项，删除末项时回到上一项。 */
export function adjacentProject(projects: Project[], id: string): Project | undefined {
  const index = projects.findIndex((item) => item.id === id);
  return index < 0 ? undefined : projects[index + 1] ?? projects[index - 1];
}
