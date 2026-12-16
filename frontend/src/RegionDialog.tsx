import { Eraser, Image, Scan, X } from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { assetContent, type ApiError } from './api';
import { Comparison } from './Comparison';
import { existingImages } from './projects';
import { RegionStage } from './RegionStage';
import type { RegionRect } from './region';
import { runLabels } from './runs';
import type { Layer, Project, RegionRequest } from './types';
import { useRegionTask } from './useRegionTask';
import { useVersionImage } from './VersionPreview';
import './regionDialog.css';

const eraseInstruction = '移除框选区域内的物体，用周围背景自然填补，保持框外内容不变。';

/** 在作品快照上框选。候选仅供本人预览，确认采纳才会生成一个可撤销的作品版本。 */
export function RegionDialog({ project, layer, projects, busy, stale, onClose, onSaved, onInvalid }: {
  project: Project;
  layer: Layer;
  projects: Project[];
  busy: boolean;
  stale: boolean;
  onClose: () => void;
  onSaved: (project: Project) => void;
  onInvalid: (error: ApiError) => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  const [images] = useState(() => existingImages(project, projects, layer));
  const [rect, setRect] = useState<RegionRect>();
  const [operation, setOperation] = useState<RegionRequest['operation']>('ERASE');
  const [replacement, setReplacement] = useState(images[0]?.[0]);
  const [preferCloud, setCloud] = useState(false);
  const [prompt, setPrompt] = useState('');
  const [confirming, setConfirming] = useState(false);
  const [consent, setConsent] = useState(false);
  const [original, setOriginal] = useState<'loading' | 'ready' | 'failed'>('loading');
  const task = useRegionTask(project, layer, stale, onInvalid, onSaved);
  const { candidate, pending, running, options, loading } = task;
  const cloud = preferCloud && !!options?.cloudEnabled;
  const run = candidate?.run;
  const request = candidate?.request;
  const result = run?.status === 'SUCCEEDED' ? run.assetIds?.[0] : undefined;
  const current = project.document;
  const next = useMemo(() => result ? { ...current, layers: current.layers.map(item =>
    item.id === layer.id ? { ...item, assetId: result } : item) } : undefined, [current, layer.id, result]);
  const before = useVersionImage(next ? current : undefined);
  const after = useVersionImage(next);
  const ready = !!before.preview?.image && !!after.preview?.image;
  const failed = before.preview?.error ? before : after.preview?.error ? after : undefined;
  const disabled = !!pending || busy || stale || loading;
  const blocked = !options || disabled || !rect || (cloud
    ? !options.cloudEnabled || options.cloudBusy || !options.remaining || !options.sizeSupported
      || (operation === 'REPLACE' && !prompt.trim())
    : operation === 'REPLACE' && !replacement);
  const error = stale ? '作品已更新，关闭窗口后请重新框选。' : task.error;
  const instruction = operation === 'ERASE' ? eraseInstruction : prompt.trim();

  useEffect(() => { dialog.current?.showModal(); }, []);
  useEffect(() => {
    if (request) {
      setConfirming(false);
      setConsent(false);
      setRect(request.rect);
      setOperation(request.operation);
      if (request.replacementAssetId && images.some(([id]) => id === request.replacementAssetId)) {
        setReplacement(request.replacementAssetId);
      }
      if (request.operation === 'REPLACE') setPrompt(request.prompt ?? '');
    }
  }, [request, images]);

  function back() {
    setConsent(false);
    setConfirming(false);
  }

  function generate() {
    if (blocked || !rect || candidate) return;
    if (cloud && !confirming) {
      setConsent(false);
      setOriginal('loading');
      setConfirming(true);
      return;
    }
    if (confirming && (!cloud || !consent || original !== 'ready')) return;
    void task.submit('create', {
      layerId: layer.id, baseRevision: project.revision, rect, operation, cloud, confirmed: cloud && consent,
      replacementAssetId: !cloud && operation === 'REPLACE' ? replacement : undefined,
      prompt: cloud ? instruction : undefined,
    });
    setConsent(false);
  }

  return <dialog className="delete-dialog plan-dialog region-dialog" ref={dialog} aria-labelledby="region-title"
    onClose={onClose} onCancel={event => {
      if (pending || confirming) event.preventDefault();
      if (!pending) back();
    }}>
    <header>
      <h2 className="inspector-title" id="region-title"><Scan size={18} /> 框选编辑</h2>
      <small title={layer.name}>{layer.name}</small>
      <button className="icon-button" aria-label="关闭框选编辑" disabled={!!pending}
        onClick={() => dialog.current?.close()}><X size={18} /></button>
    </header>
    <div className="plan-dialog-body">
      {result ? <div className="plan-comparison">
        {before.preview?.image && after.preview?.image
          ? <Comparison before={before.preview.image} after={after.preview.image} mode="region" />
          : <div className="comparison-stage"><small role="status">{failed
            ? <button className="button outline" onClick={failed.retry}>重新加载预览</button> : '正在合成对比图…'}</small></div>}
      </div> : confirming ? <div className="region-original">
        <img src={assetContent(layer.assetId)} alt="将发给北京百炼的完整图层"
          onLoad={() => setOriginal('ready')} onError={() => setOriginal('failed')} />
        <small>完整图层 · {options?.width} × {options?.height} px</small>
        {original === 'failed' && <p role="alert">无法显示完整图层，请返回调整后重试。</p>}
      </div> : <RegionStage document={current} layer={layer} rect={rect} onChange={setRect}
        disabled={disabled || !!candidate} />}
      <div className="region-controls">
        {run && request ? <>
          <strong>{request.operation === 'ERASE' ? '框选消除' : '框选替换'} · {request.cloud ? '万相重绘' : '本地编辑'}</strong>
          <small>画布选框　X {request.rect.x}　Y {request.rect.y}　{request.rect.width} × {request.rect.height} px</small>
          {request.prompt && <p className="region-prompt">{request.prompt}</p>}
          {result ? <>
            <p className="region-success">选区外像素校验通过</p>
            <p className="quiet-copy">请检查选框边缘和细节。采纳后只更新所选图层，保留原有位置、变换和不透明度。</p>
            <p className="quiet-copy">原图保留在历史版本里，可撤销此次编辑。</p>
          </> : <>
            <strong role="status">{runLabels[run.status] ?? run.status}</strong>
            <p className="quiet-copy">{running
              ? '关闭窗口后任务会继续。重新打开同一图层的框选编辑可查看结果。' : run.message}</p>
            {run.status === 'NEEDS_RECONCILIATION' && <p className="quiet-copy">提交状态不明，可能已计费。请核对百炼记录，系统不会重新发送。</p>}
            {running && request.cloud && <small>发往百炼后无法撤回，可在生成后放弃候选。</small>}
          </>}
        </> : confirming ? <>
          <strong>确认传输范围和费用</strong>
          {rect && <small>画布选框　X {rect.x}　Y {rect.y}　{rect.width} × {rect.height} px</small>}
          <p className="quiet-copy">向北京百炼 wan2.7-image 发送完整图层的 JPEG、原图选区外接框和下方指令。包含框外、画布外和被遮挡的图像内容。其他图层不会发送。</p>
          <p className="region-prompt">{instruction}</p>
          <p>1 张约 ¥0.20，实际以百炼账单为准。</p>
          <small>每账号同时 1 次，每天 5 次，今日剩 {options?.remaining} 次。排队即占额度，取消、失败或放弃均不返还。</small>
          <label className="region-consent"><input type="checkbox" checked={consent} disabled={disabled || original !== 'ready'}
            onChange={event => setConsent(event.target.checked)} />我同意本次整图传输和费用</label>
        </> : options ? <fieldset disabled={disabled}>
          {options.cloudEnabled && <div className="region-switch" role="group" aria-label="处理方式">
            <button className="icon-text" aria-pressed={!cloud} onClick={() => setCloud(false)}>本地编辑</button>
            <button className="icon-text" aria-pressed={cloud} onClick={() => setCloud(true)}>万相重绘</button>
          </div>}
          <div className="region-switch" role="group" aria-label="框选操作">
            <button className="icon-text" aria-pressed={operation === 'ERASE'} onClick={() => setOperation('ERASE')}>
              <Eraser size={15} />消除</button>
            <button className="icon-text" aria-pressed={operation === 'REPLACE'} onClick={() => setOperation('REPLACE')}>
              <Image size={15} />替换</button>
          </div>
          {cloud ? <>
            {operation === 'ERASE' ? <p className="region-prompt">{eraseInstruction}</p> :
              <label>替换指令<textarea placeholder="例如，把叶片换成橙子" rows={3} maxLength={2000}
                value={prompt} onChange={event => setPrompt(event.target.value)} /></label>}
            <p className="quiet-copy">整张所选图层将发往北京百炼。每次 1 张约 ¥0.20，今日剩 {options.remaining} 次。下一步确认后才会发送。</p>
            <small>{!options.sizeSupported ? '原图尺寸不符合万相要求，请改用本地编辑。'
              : options.cloudBusy ? '已有云端任务在运行，请等待完成。'
              : '仅支持不含透明像素的原图。北京时间零点重置额度。'}</small>
            {(options.cloudBusy || !options.remaining) && <button className="text-button" onClick={task.refresh}>刷新额度</button>}
          </> : <>
            {operation === 'ERASE' ? <p className="quiet-copy">用选区周围的颜色填补框内内容，适合纯色或渐变背景。框选时请在物体周围留一点空隙。</p>
              : images.length ? <>
                <label>替换素材<select value={replacement} onChange={event => setReplacement(event.target.value)}>
                  {images.map(([id, name]) => <option key={id} value={id}>{name}</option>)}
                </select></label>
                <img className="region-source" src={assetContent(replacement)} alt="将铺满选框的素材" />
                <small>使用已加载作品的原素材，居中裁切铺满选框。</small>
              </> : <p className="quiet-copy">暂无其他素材。可先将替换图上传为新作品，再回到这里选择。</p>}
            <small>在编辑器服务内处理，不调用云端模型。</small>
          </>}
          <p className="quiet-copy">只修改当前图层选框内的像素。生成后可左右对比，采纳前画布保持不变。</p>
        </fieldset> : <small role="status">{loading ? '正在读取框选记录…' : '未能读取框选记录'}</small>}
        {error && <div role="alert" className="alert">{error}</div>}
        {error && !stale && <button className="text-button" disabled={disabled} onClick={() => { back(); task.refresh(); }}>查询记录</button>}
      </div>
    </div>
    <footer className="delete-actions">
      <small>{result ? '仅采纳后新增一个版本' : '修订 ' + project.revision}</small>
      {confirming ? <button className="button outline" disabled={!!pending} onClick={back}>返回调整</button>
        : <button className="button outline" disabled={!!pending} onClick={() => dialog.current?.close()}>关闭</button>}
      {result ? <>
        <button className="button outline" disabled={disabled} onClick={() => task.submit('discard')}>放弃候选</button>
        <button className="button primary" disabled={disabled || !ready} onClick={() => task.submit('apply')}>
          {pending === 'apply' ? '正在保存…' : '采纳候选'}</button>
      </> : run ? (running || run.status === 'NEEDS_RECONCILIATION'
        ? <button className="button outline" disabled={disabled || !!(running && request?.cloud && run.model)}
          onClick={() => task.submit('cancel')}>
          {running ? '取消任务' : '结束核对'}</button>
        : <button className="button primary" disabled={disabled} onClick={task.reset}>重新框选</button>)
        : <button className="button primary" disabled={blocked || (confirming && (!consent || original !== 'ready'))} onClick={generate}>
          {pending === 'create' ? '正在提交…' : confirming ? '确认发送并生成' : cloud ? '核对传输与费用' : '生成候选'}
        </button>}
    </footer>
  </dialog>;
}
