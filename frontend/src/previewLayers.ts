import { isValidCrop, type CropBounds, type CropRect } from './crop';
import { geometry, layerCenter, layerMatrix } from './geometry';
import type { Layer, Step, ToolParams } from './types';

/** 预览画布和每张素材均限制在 768 像素长边内，原始尺寸另存用于几何计算。 */
export function previewSize({ width, height }: CropBounds) {
  const scale = Math.min(1, 768 / Math.max(width, height));
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

/** crop 以原始素材为参照。调色按步骤保留，待渲染该层时应用。 */
export type PreviewLayer = Layer & { crop: CropRect; adjustments: ToolParams[] };

/** 按服务端已排序的步骤推演图层。尺寸按素材 ID 索引，非法操作抛出含步骤位置的提示。 */
export function previewLayers(source: Layer[], sizes: ReadonlyMap<string, CropBounds>, steps: Step[]) {
  const layers: PreviewLayer[] = source.map((layer) => {
    const size = sizes.get(layer.assetId);
    return { ...layer, crop: { x: 0, y: 0, width: size?.width ?? 0, height: size?.height ?? 0 }, adjustments: [] };
  });
  steps.forEach(({ layerId, toolId, params }, position) => {
    const label = `第 ${position + 1} 步`;
    const index = layers.findIndex((layer) => layer.id === layerId);
    const layer = layers[index];
    if (!layer) throw new Error(label + '的目标图层不存在或已被移除。');
    if (layer.locked) throw new Error(label + '的目标图层已锁定。');
    const { crop } = layer;
    switch (toolId) {
      case 'crop': {
        const { x, y, width, height } = params as CropRect;
        if (!isValidCrop({ x, y, width, height }, crop, 'free')) {
          throw new Error(`${label}的裁剪区域超出当前图层范围（${crop.width} × ${crop.height} 像素），请检查本步或前面的裁剪参数。`);
        }
        const [a, b, c, d] = layerMatrix(geometry(layer));
        layer.x += a * x + c * y;
        layer.y += b * x + d * y;
        layer.crop = { x: crop.x + x, y: crop.y + y, width, height };
        break;
      }
      case 'rotate': {
        const local = { ...geometry(layer), x: 0, y: 0 };
        const center = layerCenter(local, crop);
        layer.rotation = (layer.rotation + Number(params.degrees)) % 360;
        const next = layerCenter({ ...local, rotation: layer.rotation }, crop);
        layer.x += center.x - next.x;
        layer.y += center.y - next.y;
        break;
      }
      case 'adjust':
        // 裁剪和逐像素调色可交换顺序。保留每次调色的取整和截断，副本只继承复制时的操作。
        layer.adjustments = [...layer.adjustments, params];
        break;
      case 'transform':
        layer.rotation = Number(params.rotation);
        layer.scaleX = Number(params.scaleX);
        layer.scaleY = Number(params.scaleY);
        layer.x = Number(params.x);
        layer.y = Number(params.y);
        break;
      case 'move':
        layer.x = Number(params.x);
        layer.y = Number(params.y);
        break;
      case 'opacity': layer.opacity = Number(params.opacity); break;
      case 'visibility': layer.visible = params.visible === true; break;
      case 'rename': layer.name = String(params.name).trim(); break;
      case 'duplicate': layers.splice(index + 1, 0, { ...layer, id: 'copy-' + position }); break;
      case 'remove': layers.splice(index, 1); break;
      case 'reorder':
        layers.splice(index, 1);
        layers.splice(Number(params.index), 0, layer);
        break;
      default: throw new Error(label + '使用了本地预览不支持的工具。');
    }
    if (!(Math.abs(layer.x) <= 2_000_000 && Math.abs(layer.y) <= 2_000_000)) {
      throw new Error(label + '会使图层坐标超出允许范围，请调整参数。');
    }
  });
  return layers;
}

/** 在预览副本上按 RasterEditor 的亮度和饱和度公式调色，保留透明度。 */
export function adjustPixels(data: Uint8ClampedArray, params: ToolParams) {
  const offset = Number(params.brightness ?? 0) * 255 / 100;
  const chroma = 1 + Number(params.saturation ?? 0) / 100;
  for (let i = 0; i < data.length; i += 4) {
    if (!data[i + 3]) continue;
    const luma = 0.2126 * data[i] + 0.7152 * data[i + 1] + 0.0722 * data[i + 2];
    for (let channel = i; channel < i + 3; channel++) {
      data[channel] = Math.round(luma + (data[channel] - luma) * chroma + offset);
    }
  }
}
