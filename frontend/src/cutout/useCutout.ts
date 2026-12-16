import { useEffect, useState } from 'react';
import { type MaskHistory, pushMask } from '../cutout';
import { exportSizeError } from '../imageExport';
import { loadImage } from '../rendering';
import { recognize } from './recognize';

/** 自动识别和手工修边共用原素材坐标。窗口关闭、作品过期或重新识别时中止上次任务。 */
export function useCutout(assetId: string, stale: boolean) {
  const [attempt, setAttempt] = useState(0);
  const [image, setImage] = useState<HTMLImageElement>();
  const [initial, setInitial] = useState<Uint8ClampedArray>();
  const [history, setHistory] = useState<MaskHistory>({ steps: [], index: -1 });
  const [failure, setFailure] = useState<string>();
  const mask = history.steps[history.index];

  function start(next: Uint8ClampedArray) {
    setInitial(next);
    setHistory({ steps: [next], index: 0 });
    setFailure(undefined);
  }

  useEffect(() => {
    if (stale) return;
    const controller = new AbortController();
    const { signal } = controller;
    async function run() {
      setFailure(undefined);
      setImage(undefined);
      try {
        const source = await loadImage(assetId, signal);
        signal.throwIfAborted();
        const error = exportSizeError({ width: source.naturalWidth, height: source.naturalHeight });
        if (error) throw new Error(error);
        setImage(source);
        const prediction = await recognize(source, signal);
        if (!signal.aborted) start(prediction);
      } catch (cause) {
        if (!signal.aborted) setFailure(cause instanceof Error ? cause.message : '无法识别主体');
      }
    }
    void run();
    return () => controller.abort();
  }, [assetId, attempt, stale]);

  return {
    image, mask, failure, retry: () => setAttempt(n => n + 1),
    manual: () => {
      if (image) start(new Uint8ClampedArray(image.naturalWidth * image.naturalHeight).fill(255));
    },
    canUndo: history.index > 0, canRedo: history.index + 1 < history.steps.length,
    undo: () => setHistory({ ...history, index: history.index - 1 }),
    redo: () => setHistory({ ...history, index: history.index + 1 }),
    reset: () => { if (initial && initial !== mask) setHistory(pushMask(history, initial)); },
    canReset: !!initial && initial !== mask,
    stroke: (next: Uint8ClampedArray) => setHistory(current => pushMask(current, next)),
  };
}
