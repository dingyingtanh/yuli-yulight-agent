import { useEffect, useState } from 'react';
import { Comparison } from './Comparison';
import { fitPreview } from './comparisonLayout';
import { renderDocument } from './rendering';
import type { CanvasDocument } from './types';

type Preview = { doc: CanvasDocument; image?: HTMLCanvasElement; error?: string };

/** 合成本账号作品快照供只读对比。切换快照时取消旧请求并隐藏过期画面。 */
export function useVersionImage(doc?: CanvasDocument) {
  const [result, setResult] = useState<Preview>();
  const [attempt, setAttempt] = useState(0);
  useEffect(() => {
    if (!doc) {
      setResult(undefined);
      return;
    }
    const controller = new AbortController();
    const { signal } = controller;
    const { width, height } = fitPreview(doc, 768);
    renderDocument(doc, width, height, signal).then((image) => {
      if (!signal.aborted) setResult({ doc, image });
    }).catch((cause) => {
      if (!signal.aborted) setResult({ doc, error: cause instanceof Error ? cause.message : '素材加载失败。' });
    });
    return () => controller.abort();
  }, [doc, attempt]);
  // 切换版本后立即隐藏旧结果，避免新快照标题下短暂出现上一张预览。
  return {
    preview: result?.doc === doc ? result : undefined,
    retry: () => { setResult(undefined); setAttempt((value) => value + 1); },
  };
}

/** 只读合成本账号当前画布与选中的版本，进入确认时重置分隔线，完整展示操作目标。 */
export function VersionPreview({ current, selected, confirming }: {
  current: CanvasDocument;
  selected: CanvasDocument;
  confirming: boolean;
}) {
  const same = current === selected;
  const base = useVersionImage(current);
  const other = useVersionImage(same ? undefined : selected);
  const target = same ? base : other;
  const failed = target.preview?.error ? target : base.preview?.error ? base : undefined;
  return <>
    {target.preview?.image
      ? <Comparison key={confirming ? 'confirm' : 'browse'} mode="version"
        before={same ? undefined : base.preview?.image} after={target.preview.image} />
      : <div className="comparison-stage"><small role="status">{target.preview?.error ? '暂无预览' : '正在读取图层…'}</small></div>}
    {failed && <small role="alert">
      {failed === base ? '当前画布' : '所选版本'}预览失败。{failed.preview?.error}
      <button type="button" className="text-button" onClick={failed.retry}>重新加载预览</button>
    </small>}
  </>;
}
