import { useLayoutEffect, useRef, useState } from 'react';
import { fitPreview } from '../comparisonLayout';
import { isolatedSubject } from '../CutoutCanvas';
import { loadImage, renderDocument } from '../rendering';
import type { Project } from '../types';

/** 合成当前采纳效果。先清除旧预览，防止迟到的背景覆盖新选择或用户采纳尚未看到的结果。 */
export function usePreview(project: Project, layerId: string, image: HTMLImageElement | undefined,
                           mask: Uint8ClampedArray | undefined, color?: string, assetId?: string) {
  const frame = useRef<HTMLDivElement>(null);
  const [error, setError] = useState<string>();
  const [ready, setReady] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const subject = useRef<{ mask: Uint8ClampedArray; canvas: HTMLCanvasElement } | undefined>(undefined);

  useLayoutEffect(() => {
    setReady(false);
    setError(undefined);
    if (!image || !mask || !frame.current) {
      subject.current = undefined;
      return;
    }
    const host = frame.current;
    const cancel = new AbortController();
    const { signal } = cancel;
    const { width, height } = fitPreview(project.document, 960);
    async function render(source: HTMLImageElement, current: Uint8ClampedArray) {
      if (subject.current?.mask !== current) {
        subject.current = { mask: current, canvas: isolatedSubject(source, current) };
      }
      const background = assetId ? await loadImage(assetId, signal) : color;
      signal.throwIfAborted();
      const canvas = await renderDocument(project.document, width, height, signal,
        { layerId, subject: subject.current.canvas, background });
      if (!signal.aborted) {
        canvas.setAttribute('aria-label', '抠图效果预览');
        host.replaceChildren(canvas);
        setReady(true);
      }
    }
    void render(image, mask).catch(cause => {
      if (!signal.aborted) setError(cause instanceof Error ? cause.message : '无法预览抠图效果');
    });
    return () => { cancel.abort(); host.replaceChildren(); };
  }, [project, layerId, image, mask, assetId, color, attempt]);

  return { frame, ready, error, retry: () => setAttempt(n => n + 1) };
}
