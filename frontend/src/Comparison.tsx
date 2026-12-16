import { ChevronsLeftRight } from 'lucide-react';
import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { comparisonLayout } from './comparisonLayout';

/** 计划默认左右对比，时间线默认展示所选版本。省略 before 时仅显示一张预览。 */
export function Comparison({ before, after, mode = 'plan' }: {
  before?: HTMLCanvasElement;
  after: HTMLCanvasElement;
  mode?: 'plan' | 'version' | 'region';
}) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const [position, setPosition] = useState(mode === 'plan' ? 50 : 0);
  const split = before ? position : 0;
  const beforeLabel = mode === 'version' ? '当前画布' : '修改前';
  const afterLabel = mode === 'version' ? '所选版本' : '修改后';
  const label = mode === 'region' ? '框选效果对比' : mode === 'plan' ? '计划效果对比' : '历史版本预览';
  const { width, height, left, right } = useMemo(
    () => comparisonLayout(before ?? after, after, split), [before, after, split],
  );
  useLayoutEffect(() => {
    const ctx = canvas.current?.getContext('2d');
    if (!ctx) return;
    ctx.clearRect(0, 0, width, height);
    if (before && left) ctx.drawImage(before, left.sourceX, 0, left.width, left.height, left.x, left.y, left.width, left.height);
    if (right) ctx.drawImage(after, right.sourceX, 0, right.width, right.height, right.x, right.y, right.width, right.height);
  }, [before, after, width, height, left, right]);

  return <>
    <div className="comparison-stage">
      <div className="comparison-frame">
        <canvas ref={canvas} width={width} height={height} aria-label={label} />
        {split > 0 && split < 100 && <div className="comparison-divider" style={{ left: split + '%' }}>
          <ChevronsLeftRight size={26} />
        </div>}
        {before && <input type="range" value={split} min={0} max={100} aria-label="前后对比分隔线"
          aria-valuetext={`${beforeLabel}占 ${split}%`} onChange={(event) => setPosition(event.target.valueAsNumber)} />}
      </div>
    </div>
    {before && <div className="comparison-modes" role="group" aria-label="预览模式">
      <button className="tool-button" type="button" aria-pressed={split === 100} onClick={() => setPosition(100)}>{beforeLabel}</button>
      <button className="tool-button" type="button" aria-pressed={split > 0 && split < 100} onClick={() => setPosition(50)}>左右对比</button>
      <button className="tool-button" type="button" aria-pressed={split === 0} onClick={() => setPosition(0)}>{afterLabel}</button>
    </div>}
  </>;
}
