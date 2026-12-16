import { Check, Crop, Scan, X } from 'lucide-react';
import { useEffect } from 'react';
import { fitCrop, isValidCrop, type CropBounds, type CropRatio, type CropRect } from './crop';

/** 仅用于当前修订的裁剪草稿。图层按素材像素，画布按作品像素计算。 */
export type CropDraft = {
  projectId: string;
  revision: number;
  layerId: string;
  tool: 'crop' | 'cropCanvas';
  bounds: CropBounds;
  rect: CropRect;
  ratio: CropRatio;
};

const ratios: CropRatio[] = ['free', '1:1', '3:4', '9:16'];
const fields = [['x', 'X'], ['y', 'Y'], ['width', '宽度'], ['height', '高度']] as const;

/** 控制本地裁剪框，只有确认后才提交本次操作。 */
export function CropPanel({ draft, busy, onChange, onApply, onCancel }: {
  draft: CropDraft;
  busy: boolean;
  onChange: (draft: CropDraft) => void;
  onApply: () => void;
  onCancel: () => void;
}) {
  const { tool, bounds, rect, ratio } = draft;
  const canvas = tool === 'cropCanvas';
  const title = canvas ? '裁剪画布' : '裁剪图层';
  const valid = isValidCrop(rect, bounds, ratio);
  const changed = rect.width !== bounds.width || rect.height !== bounds.height;
  useEffect(() => {
    if (busy) return;
    function escape(event: KeyboardEvent) {
      if (event.key === 'Escape') onCancel();
    }
    window.addEventListener('keydown', escape);
    return () => window.removeEventListener('keydown', escape);
  }, [onCancel, busy]);

  return <section className="panel-body crop-panel" aria-label={title}>
    <div className="layer-heading">
      <h2 className="inspector-title">{canvas ? <Scan size={17} /> : <Crop size={17} />} {title}</h2>
      <button className="icon-button" aria-label="取消裁剪" disabled={busy} onClick={onCancel}><X size={16} /></button>
    </div>
    <p className="quiet-copy">{canvas ? '保留框内画布，所有图层随画布原点移动。' : '按原图像素裁剪所选图层，保留缩放和旋转，画布尺寸不变。'}</p>
    <div className="ratio-options" role="group" aria-label="裁剪比例">
      {ratios.map((value) => {
        const fit = fitCrop(bounds, value);
        return <button className="tool-button" key={value} aria-pressed={ratio === value}
          disabled={busy || !isValidCrop(fit, bounds, value)}
          onClick={() => onChange({ ...draft, ratio: value, rect: isValidCrop(rect, bounds, value) ? rect : fit })}>
          {value === 'free' ? '自由' : value}
        </button>;
      })}
    </div>
    <p className="quiet-copy">拖动四角缩放，拖动框内移动。{ratio !== 'free' && '切到自由比例可直接输入宽高。'}</p>
    <form className="tool-form" onSubmit={(event) => { event.preventDefault(); if (valid && changed && !busy) onApply(); }}>
      <div className="parameter-grid">{fields.map(([key, label]) => {
        const size = key === 'width' || key === 'height';
        return <label key={key}>{label}
          <input type="number" name={key} required step={1} min={size ? 1 : 0} disabled={busy}
            max={key === 'x' || key === 'width' ? bounds.width : bounds.height}
            readOnly={size && ratio !== 'free'} value={Number.isFinite(rect[key]) ? rect[key] : ''}
            onChange={(event) => onChange({ ...draft, rect: { ...rect, [key]: event.target.valueAsNumber } })} />
        </label>;
      })}</div>
      {valid ? <small>{bounds.width} × {bounds.height} → {rect.width} × {rect.height} 像素</small>
        : <small role="alert">请使用整数像素，并将裁剪框保持在图片范围内。</small>}
      <div className="crop-actions">
        <button type="button" className="button outline" disabled={busy} onClick={onCancel}>取消</button>
        <button className="button primary" disabled={busy || !valid || !changed}><Check size={15} />应用{title}</button>
      </div>
    </form>
  </section>;
}
