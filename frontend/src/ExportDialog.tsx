import { Download, Link2, Link2Off } from 'lucide-react';
import { useEffect, useRef, useState } from 'react';
import { encodeCanvas, exportName, exportSizeError, fileSize, formats, resized, supportedFormats, type ExportFormat } from './imageExport';
import { downloadImage, renderDocument, withBackground } from './rendering';
import type { CanvasDocument, Project } from './types';

type Options = { width: number; height: number; format: ExportFormat; quality: number; background: string };
type Result = { options: Options; file?: { blob: Blob; url: string }; error?: string };

function useExportFile(doc: CanvasDocument, options: Options, enabled: boolean) {
  const [result, setResult] = useState<Result>();
  const cached = useRef<HTMLCanvasElement | null>(null);
  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    const { signal } = controller;
    const { width, height, format, background, quality } = options;
    let url: string | undefined;
    async function prepare() {
      try {
        // 窗口绑定同一作品快照。只改格式、质量或底色时无需再次读取素材。
        let canvas = cached.current;
        if (!canvas || canvas.width !== width || canvas.height !== height) {
          cached.current = null;
          canvas = await renderDocument(doc, width, height, signal);
          if (signal.aborted) return;
          cached.current = canvas;
        }
        const output = format === 'JPEG' ? withBackground(canvas, background) : canvas;
        const blob = await encodeCanvas(output, format, quality);
        if (signal.aborted) return;
        url = URL.createObjectURL(blob);
        setResult({ options, file: { blob, url } });
      } catch (cause) {
        if (!signal.aborted) setResult({ options, error: cause instanceof Error ? cause.message : '无法导出图片，请重试。' });
      }
    }
    const timer = window.setTimeout(prepare, 200);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
      if (url) URL.revokeObjectURL(url);
    };
  }, [doc, options, enabled]);

  // 输入改变后立即禁用旧文件，迟到的编码结果不能触发下载。
  return enabled && result?.options === options ? result : undefined;
}

/** 在浏览器中预览并下载打开窗口时的作品修订。作品发生更新时停止导出，需重新打开。 */
export function ExportDialog({ project, stale, onClose }: {
  project: Project;
  stale: boolean;
  onClose: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const doc = project.document;
  const [supported, setSupported] = useState<ExportFormat[]>();
  const [locked, setLocked] = useState(true);
  const [options, setOptions] = useState<Options>({
    width: doc.width, height: doc.height, format: 'PNG', quality: 90, background: '#ffffff',
  });
  const { width, height, format, quality, background } = options;
  const name = exportName(project.title, format);
  const invalid = stale ? '作品已更新，请关闭窗口并重新导出。' : exportSizeError(options)
    ?? (supported && !supported.includes(format) ? '当前浏览器不支持此格式，请更换格式。' : undefined);
  const result = useExportFile(doc, options, !!supported && !invalid);
  const file = result?.file;

  useEffect(() => {
    dialog.current?.showModal();
    let disposed = false;
    supportedFormats().then((available) => { if (!disposed) setSupported(available); });
    return () => { disposed = true; };
  }, []);

  function update(changes: Partial<Options>) {
    setOptions({ ...options, ...changes });
  }

  return <dialog ref={dialog} className="delete-dialog export-dialog" aria-labelledby="export-title" onClose={onClose}>
    <h2 id="export-title" className="inspector-title">导出图片</h2>
    <div className="export-body">
      <div className="export-preview">
        <div className="export-stage">
          {file ? <img src={file.url} alt="导出预览" /> : <small>{invalid || result?.error ? '暂无预览' : '正在生成预览…'}</small>}
        </div>
        <div className="export-caption"><span title={name}>{name}</span><small>修订 {project.revision}</small></div>
      </div>
      <div className="export-controls">
        <div className="format-options" role="group" aria-label="文件格式">
          {formats.map((value) => {
            const available = supported?.includes(value);
            return <button key={value} className="tool-button" aria-pressed={format === value}
              disabled={!available} title={available === false ? '当前浏览器不支持 ' + value : undefined}
              onClick={() => update({ format: value })}>{value}</button>;
          })}
        </div>
        <div className="export-original">
          <small>画布 {doc.width} × {doc.height} 像素</small>
          <button className="text-button" disabled={width === doc.width && height === doc.height}
            onClick={() => update({ width: doc.width, height: doc.height })}>恢复原尺寸</button>
        </div>
        <div className="export-dimensions">
          <label>宽度 (px)
            <input type="number" min={1} max={8192} step={1} value={Number.isFinite(width) ? width : ''}
              onChange={(event) => update(resized(doc, options, 'width', event.target.valueAsNumber, locked))} />
          </label>
          <button className="icon-text" aria-pressed={locked} aria-label="锁定宽高比" title={locked ? '解锁宽高比' : '锁定画布宽高比'}
            onClick={() => {
              if (!locked) update(resized(doc, options, 'width', width, true));
              setLocked(!locked);
            }}>
            {locked ? <Link2 size={17} /> : <Link2Off size={17} />}
          </button>
          <label>高度 (px)
            <input type="number" min={1} max={8192} step={1} value={Number.isFinite(height) ? height : ''}
              onChange={(event) => update(resized(doc, options, 'height', event.target.valueAsNumber, locked))} />
          </label>
        </div>
        {!locked && <small>宽高比改变时，画面会拉伸。</small>}
        {format !== 'PNG' && <label className="opacity-control">质量
          <input type="range" min={1} max={100} value={quality} aria-label="导出质量"
            onChange={(event) => update({ quality: event.target.valueAsNumber })} />
          <output>{quality}%</output>
        </label>}
        {format === 'JPEG' ? <label className="export-background">透明区域填充
          <input type="color" aria-label="JPEG 底色" value={background}
            onChange={(event) => update({ background: event.target.value })} />
          <span>{background.toUpperCase()}</span>
        </label> : <small>{format === 'PNG' && '无损压缩，'}保留透明区域。</small>}
        {(invalid || result?.error) && <div role="alert" className="export-error">{invalid ?? result?.error}
          {result?.error && <button className="text-button" onClick={() => update({})}>重试</button>}
        </div>}
      </div>
    </div>
    <div className="delete-actions export-footer">
      <small role="status">预计大小 <strong>{file ? fileSize(file.blob.size) : '—'}</strong></small>
      <button className="button outline" onClick={() => dialog.current?.close()}>取消</button>
      <button className="button primary" disabled={!file} onClick={() => {
        if (!file || !dialog.current?.open) return;
        downloadImage(file.blob, project.title, format);
        dialog.current.close();
      }}><Download size={15} />下载 {format}</button>
    </div>
  </dialog>;
}
