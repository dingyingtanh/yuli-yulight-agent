import type { Plan, PlanChange, Project, Step, ToolId, ToolParams } from './types';

/** 计划摘要、预览和手动编辑使用相同的工具名及参数名。 */
export const toolLabels: Record<ToolId, string> = {
  crop: '裁剪图层', cropCanvas: '裁剪画布', rotate: '旋转', adjust: '调色', move: '移动', visibility: '显隐', reorder: '重排',
  transform: '自由变换', opacity: '不透明度', lock: '图层锁定',
  rename: '重命名图层', duplicate: '复制图层', remove: '移除图层',
};

export const labels: Record<string, string> = {
  x: 'X', y: 'Y', width: '宽度', height: '高度', degrees: '角度', brightness: '亮度', saturation: '饱和度',
  index: '图层位置', visible: '可见', name: '新名称',
  scaleX: '水平缩放', scaleY: '垂直缩放', rotation: '旋转角度', opacity: '不透明度', locked: '锁定',
};

/** 按固定顺序展示计划参数，避免保存到 JSONB 后字段顺序变化。 */
export function describeParams(params: ToolParams) {
  const order = Object.keys(labels);
  return Object.entries(params).sort(([a], [b]) => order.indexOf(a) - order.indexOf(b)).map(([name, value]) => {
    let amount = String(value);
    if (typeof value === 'boolean') amount = value ? '是' : '否';
    else if (typeof value === 'number' && ['scaleX', 'scaleY', 'opacity'].includes(name)) {
      amount = Math.round(value * 10000) / 100 + '%';
    } else if (name === 'degrees' || name === 'rotation') amount += '°';
    else if (name === 'brightness' || name === 'saturation') amount += '%';
    return `${labels[name] ?? name} ${amount}`;
  }).join(' · ');
}

type Field = { key: string; min: number; max: number; unit: string };

/** 只开放三种已有工具的数值参数。裁剪坐标按该步骤执行前的素材像素计算。 */
export const editableFields: Partial<Record<ToolId, Field[]>> = {
  crop: [
    { key: 'x', min: 0, max: 8191, unit: 'px' }, { key: 'y', min: 0, max: 8191, unit: 'px' },
    { key: 'width', min: 1, max: 8192, unit: 'px' }, { key: 'height', min: 1, max: 8192, unit: 'px' },
  ],
  adjust: [{ key: 'brightness', min: -100, max: 100, unit: '%' }, { key: 'saturation', min: -100, max: 100, unit: '%' }],
  rotate: [{ key: 'degrees', min: -360, max: 360, unit: '°' }],
};

/** 仅在原作品的基准修订上允许预览、调整和确认。 */
export function matchesRevision(plan: Plan, project?: Project) {
  return project?.id === plan.projectId && project.revision === plan.baseRevision;
}

/** 每次输入仅复制对应步骤及参数，避免改写仍可取消的原计划。 */
export function editParam(steps: Step[], index: number, key: string, value: number) {
  return steps.map((step, i) => i === index ? { ...step, params: { ...step.params, [key]: value } } : step);
}

/** 按固定步骤顺序提取变化，缺省亮度与饱和度均按零处理。 */
export function changedParams(source: Step[], edited: Step[]): PlanChange[] {
  return source.flatMap((step, index) => {
    const params = edited[index].params;
    const changed = editableFields[step.toolId]?.some(({ key }) => (step.params[key] ?? 0) !== (params[key] ?? 0));
    return changed ? [{ stepId: step.id, params }] : [];
  });
}

/** 预览前检查输入范围。连续裁剪的实际边界由预览器及服务端按执行顺序检查。 */
export function parameterError(steps: Step[]) {
  for (const [index, step] of steps.entries()) {
    for (const { key, min, max, unit } of editableFields[step.toolId] ?? []) {
      const value = step.params[key] ?? (step.toolId === 'adjust' ? 0 : NaN);
      const integer = step.toolId === 'crop';
      if (typeof value !== 'number' || !Number.isFinite(value) || value < min || value > max
          || (integer && !Number.isInteger(value))) {
        const range = integer ? `${min} 到 ${max} 之间的整数像素` : `${min}${unit} 至 ${max}${unit}`;
        return `第 ${index + 1} 步的${labels[key]}须为 ${range}。`;
      }
    }
  }
}
