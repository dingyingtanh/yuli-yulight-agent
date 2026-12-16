import { ImageOff } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { fitPreview } from './comparisonLayout';
import { renderDocument } from './rendering';
import type { CanvasDocument } from './types';

/** 仅当缩略图可见时合成本账号的画布。version 为作品修订号或不可变快照 ID。 */
export function DocumentThumbnail({ document: doc, version }: { document: CanvasDocument; version: string | number }) {
  const [failedDoc, setFailedDoc] = useState<CanvasDocument>();
  const failed = failedDoc === doc;
  const ref = useRef<HTMLCanvasElement>(null);
  const renderedVersion = useRef<string | number | null>(null);
  useEffect(() => {
    // 列表刷新可能带回同一修订的新对象，无需重新解码已合成的素材。
    if (renderedVersion.current === version) return;
    if (failed) {
      const retry = () => setFailedDoc(undefined);
      window.addEventListener('online', retry);
      return () => window.removeEventListener('online', retry);
    }
    const element = ref.current;
    const ctx = element?.getContext('2d');
    if (!element || !ctx) return;
    const { width, height } = fitPreview(doc, element.width);
    let request: AbortController | undefined;
    // 快速滚动时中止未完成的合成。成功后保留缩略图，滚回时无需再读取原图。
    const observer = new IntersectionObserver((entries) => {
      if (!entries.at(-1)?.isIntersecting) {
        request?.abort();
        request = undefined;
        return;
      }
      if (request) return;
      request = new AbortController();
      const { signal } = request;
      renderDocument(doc, width, height, signal).then((image) => {
        if (signal.aborted) return;
        observer.disconnect();
        ctx.clearRect(0, 0, element.width, element.height);
        ctx.drawImage(image, Math.floor((element.width - width) / 2), Math.floor((element.height - height) / 2));
        renderedVersion.current = version;
      }).catch(() => { if (!signal.aborted) setFailedDoc(doc); });
    });
    observer.observe(element);
    return () => {
      observer.disconnect();
      observer.takeRecords();
      request?.abort();
    };
  }, [doc, failed, version]);
  return !failed
    ? <canvas ref={ref} width={80} height={80} className="project-thumb" aria-hidden="true" />
    : <span className="project-thumb"><ImageOff size={15} aria-hidden="true" /></span>;
}
