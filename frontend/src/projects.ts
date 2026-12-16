import type { Layer, Project } from './types';

/** 列出本账号已加载作品的其他原素材，按素材 ID 去重，隐藏的图层也可以复用。 */
export function existingImages(project: Project, projects: Project[], layer: Layer) {
  const assets = new Map<string, string>();
  for (const item of [project, ...projects.filter(p => p.id !== project.id)]) {
    for (const source of item.document.layers) {
      if (source.assetId === layer.assetId || assets.has(source.assetId)) continue;
      assets.set(source.assetId, (item.id === project.id ? '当前作品' : item.title) + ' · ' + source.name);
    }
  }
  return [...assets];
}

/** 只接受同一作品的当前或更新版本，避免迟到的请求改变画布和选中层。 */
export function canApplyProject(current: Project | undefined, next: Project) {
  return current?.id === next.id && current.revision <= next.revision;
}

/** 返回候选图不能加入画布的原因。作品归属、修订号和图层上限仍由服务端校验。 */
export function candidateLayerBlockReason(project: Project | undefined, editing: boolean) {
  if (!project) return '请先打开作品';
  if (project.document.layers.length >= 32) return '当前画布已达 32 层上限，可选择新建作品。';
  if (editing) return '当前作品正在编辑，请在任务结束后加入。';
}

/** 按图层 ID 识别唯一新增层。多步计划可能合并到一次刷新，修订跨度不能超过本次任务步数。 */
export function addedLayerId(previous: Project, next: Project, steps = 1) {
  const delta = next.revision - previous.revision;
  if (previous.id !== next.id || delta < 1 || delta > steps) return;
  if (next.document.layers.length !== previous.document.layers.length + 1) return;
  const ids = new Set(previous.document.layers.map((layer) => layer.id));
  const added = next.document.layers.filter((layer) => !ids.has(layer.id));
  if (added.length === 1) return added[0].id;
}

/** 同一作品更新后选中新层，移除当前层时优先选中它下方的邻层。 */
export function selectionAfterEdit(previous: Project, next: Project, selected?: string, steps = 1) {
  const added = addedLayerId(previous, next, steps);
  if (added) return added;
  const layers = next.document.layers;
  if (layers.some((layer) => layer.id === selected)) return selected;
  const index = previous.document.layers.findIndex((layer) => layer.id === selected);
  return (index >= 0 ? layers[Math.max(0, index - 1)] : undefined)?.id ?? layers.at(-1)?.id;
}

/** 合并相同搜索条件下的分页结果，保留原顺序和已收到的较新修订。 */
export function mergeProjectPage(current: Project[], page: Project[]) {
  const projects = new Map(current.map((project) => [project.id, project]));
  for (const project of page) {
    const existing = projects.get(project.id);
    if (!existing || canApplyProject(existing, project)) projects.set(project.id, project);
  }
  return [...projects.values()];
}

/** 以本地创建时间和候选序号命名新作品，避免在标题中泄露完整提示词。 */
export function generatedProjectTitle(candidateNumber: number, date = new Date()) {
  const two = (n: number) => String(n).padStart(2, '0');
  const day = [date.getFullYear(), two(date.getMonth() + 1), two(date.getDate())].join('-');
  const time = [date.getHours(), date.getMinutes(), date.getSeconds()].map(two).join(':');
  return `生成图 ${day} ${time} · ${candidateNumber}`;
}

/** 只更新仍在列表内的作品，避免迟到的编辑响应重新插入已删除的作品。 */
export function updateProjectList(current: Project[], next: Project) {
  return current.map((item) => canApplyProject(item, next) ? next : item);
}

/** 删除当前作品时优先打开下一项，删除末项时回到上一项。 */
export function adjacentProject(projects: Project[], id: string): Project | undefined {
  const index = projects.findIndex((item) => item.id === id);
  return index < 0 ? undefined : projects[index + 1] ?? projects[index - 1];
}
