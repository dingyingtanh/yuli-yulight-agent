import { ImageOff, ImagePlus, Images, Plus, Search, Star, Upload, X } from 'lucide-react';
import { useEffect, useEffectEvent, useId, useRef, useState } from 'react';
import { api, ApiError, assetContent, requestKey } from './api';
import type { LibraryAsset, LibraryFilters, LibraryMetadata, Project } from './types';
import './assetLibrary.css';

const sourceLabels = { UPLOAD: '上传', GENERATED: '文生图', UNKNOWN: '来源未知' };

type Props = {
  project?: Project;
  initialAsset?: LibraryAsset;
  addBlocked?: string;
  onUse: (asset: LibraryAsset, mode: 'add' | 'create') => Promise<void>;
  onClose: () => void;
  onUnauthorized?: () => void;
};

type UploadAttempt = { file: File; key: string };

function AssetImage({ asset, thumbnail = false }: { asset: LibraryAsset; thumbnail?: boolean }) {
  const [failed, setFailed] = useState(false);
  if (failed) {
    return thumbnail ? <span className="asset-library-image-failure" aria-hidden="true"><ImageOff size={18} /></span>
      : <button type="button" className="text-button" onClick={() => setFailed(false)}>
        <ImageOff size={17} />重新加载预览
      </button>;
  }
  return <img src={assetContent(asset.id)} alt={thumbnail ? '' : asset.name}
    loading={thumbnail ? 'lazy' : 'eager'} decoding="async" onError={() => setFailed(true)} />;
}

function CategoryEditor({ asset, categories, disabled, onSave }: {
  asset: LibraryAsset;
  categories: string[];
  disabled: boolean;
  onSave: (value: string) => void;
}) {
  const [draft, setDraft] = useState(() => asset.category ?? '');
  const suggestions = useId();
  const category = draft.trim();
  const canSave = !disabled && category !== (asset.category ?? '');

  return <form className="asset-library-category" onSubmit={(event) => {
    event.preventDefault();
    if (canSave) onSave(category);
  }}>
    <label>
      分类
      <input list={suggestions} maxLength={40} placeholder="未分类" value={draft} disabled={disabled}
        onChange={(event) => setDraft(event.target.value)} />
    </label>
    <datalist id={suggestions}>{categories.map((value) => <option key={value} value={value} />)}</datalist>
    <button type="submit" className="button outline" disabled={!canSave}>保存分类</button>
  </form>;
}

/** 浏览本账号的素材。作品写入与版本校验由工作区完成。 */
export function AssetLibraryDialog({ project, initialAsset, addBlocked, onUse, onClose, onUnauthorized }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const uploadInput = useRef<HTMLInputElement>(null);
  const pending = useRef(false);
  const wantedId = useRef<string | undefined>(undefined);
  const [uploadAttempt, setUploadAttempt] = useState<UploadAttempt>();
  const [selected, setSelected] = useState(initialAsset);
  const [items, setItems] = useState<LibraryAsset[]>([]);
  const [categories, setCategories] = useState<string[]>([]);
  const [cursor, setCursor] = useState<string>();
  const [filters, setFilters] = useState<LibraryFilters>({});
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string>();
  const [actionError, setActionError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const reportUnauthorized = useEffectEvent(() => onUnauthorized?.());

  useEffect(() => {
    dialog.current?.showModal();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    const timer = window.setTimeout(async () => {
      try {
        const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(12_000)]);
        const page = await api.assetLibrary({ ...filters, query: filters.query?.trim() }, signal);
        if (controller.signal.aborted) return;
        setItems((previous) => filters.before
          ? [...new Map([...previous, ...page.items].map((asset) => [asset.id, asset])).values()]
          : page.items);
        setCategories(page.categories);
        setCursor(page.nextCursor ?? undefined);
        const id = wantedId.current;
        wantedId.current = undefined;
        setSelected((previous) => page.items.find((asset) => asset.id === (id ?? previous?.id)) ?? previous);
      } catch (cause) {
        if (controller.signal.aborted) return;
        if (cause instanceof ApiError && cause.status === 401) reportUnauthorized();
        setLoadError(cause instanceof ApiError ? cause.message : '无法读取素材，请重试。');
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    }, filters.query && !filters.before ? 200 : 0);
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [filters]);

  function requestPage(next: LibraryFilters, reset: boolean) {
    if (reset) {
      setItems([]);
      setCursor(undefined);
    }
    setLoadError(undefined);
    setLoading(true);
    setFilters(next);
  }

  function changeFilters(next: Partial<LibraryFilters>) {
    wantedId.current = undefined;
    setSelected(undefined);
    setActionError(undefined);
    requestPage({ ...filters, ...next, before: undefined }, true);
  }

  async function act(action: () => Promise<void>, fallback: string, attempt?: UploadAttempt) {
    if (pending.current) return;
    pending.current = true;
    setBusy(true);
    setActionError(undefined);
    setUploadAttempt(attempt);
    try {
      await action();
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) onUnauthorized?.();
      setActionError(cause instanceof Error && !['TypeError', 'TimeoutError', 'AbortError'].includes(cause.name)
        ? cause.message : fallback);
    } finally {
      pending.current = false;
      setBusy(false);
    }
  }

  function upload(attempt: UploadAttempt) {
    void act(async () => {
      const asset = await api.upload(attempt.file, AbortSignal.timeout(45_000), attempt.key);
      setUploadAttempt(undefined);
      setSelected(undefined);
      wantedId.current = asset.id;
      requestPage({}, true);
    }, '未收到上传结果，请重试。', attempt);
  }

  function saveMetadata(asset: LibraryAsset, changes: LibraryMetadata) {
    void act(async () => {
      const updated = await api.updateLibraryAsset(asset.id, changes);
      const matchesCategory = filters.category === undefined || (updated.category ?? null) === filters.category;
      if (matchesCategory && (!filters.favoritesOnly || updated.favorite)) {
        setSelected(updated);
        setItems((previous) => previous.map((item) => item.id === updated.id ? updated : item));
      } else {
        setSelected(undefined);
        setItems((previous) => previous.filter((item) => item.id !== updated.id));
      }
      // 重新读取分类清单，最后一张图移出某分类时会同步移除该筛选项。
      if (changes.category !== undefined || filters.favoritesOnly) {
        requestPage({ ...filters, before: undefined }, false);
      }
    }, '未能保存素材信息，请重试。');
  }

  const categoryValue = filters.category === undefined ? 'all' : filters.category === null ? 'none' : 'category:' + filters.category;
  const filtered = !!filters.query?.trim() || filters.category !== undefined || !!filters.favoritesOnly;
  const restricted = loading || busy;

  return <dialog ref={dialog} className="delete-dialog asset-library-dialog" aria-labelledby="asset-library-title"
    onClose={onClose} onCancel={(event) => { if (pending.current) event.preventDefault(); }}>
    <header className="asset-library-heading">
      <h2 id="asset-library-title" className="inspector-title"><Images size={18} />素材库</h2>
      <button type="button" className="icon-button" aria-label="关闭素材库" disabled={busy}
        onClick={() => dialog.current?.close()}><X size={18} /></button>
    </header>

    <div className="asset-library-toolbar">
      <div className="asset-library-search">
        <Search size={15} aria-hidden="true" />
        <input type="search" aria-label="搜索素材" placeholder="搜索素材名称" maxLength={120} value={filters.query ?? ''}
          disabled={busy} onChange={(event) => changeFilters({ query: event.target.value })} />
      </div>
      <select aria-label="筛选分类" disabled={busy} value={categoryValue} onChange={(event) => {
        const value = event.target.value;
        changeFilters({ category: value === 'all' ? undefined : value === 'none' ? null : value.slice('category:'.length) });
      }}>
        <option value="all">全部分类</option>
        <option value="none">未分类</option>
        {filters.category && !categories.includes(filters.category) &&
          <option value={categoryValue}>{filters.category}</option>}
        {categories.map((value) => <option key={value} value={'category:' + value}>{value}</option>)}
      </select>
      <button type="button" className="icon-text asset-library-filter" aria-pressed={!!filters.favoritesOnly}
        disabled={busy} onClick={() => changeFilters({ favoritesOnly: !filters.favoritesOnly })}>
        <Star size={15} />仅看收藏
      </button>
      <button type="button" className="button outline" disabled={busy} onClick={() => uploadInput.current?.click()}>
        <Upload size={15} />上传素材
      </button>
      <input type="file" ref={uploadInput} aria-label="上传素材" accept="image/png,image/jpeg" hidden
        onChange={(event) => {
          const file = event.target.files?.[0];
          event.target.value = '';
          if (file) upload({ file, key: requestKey() });
        }} />
    </div>

    {actionError && <div className="alert asset-library-error" role="alert">
      <span>{actionError}</span>
      {uploadAttempt && <button type="button" className="text-button" onClick={() => upload(uploadAttempt)}>重试上传</button>}
    </div>}

    <div className="asset-library-body">
      <section className="asset-library-results" aria-label="素材列表" aria-busy={loading}>
        {!!items.length && <ul className="asset-library-grid">
          {items.map((item) => <li key={item.id}>
            <button type="button" className="asset-library-item" title={item.name} aria-label={item.name}
              aria-pressed={selected?.id === item.id} disabled={busy} onClick={() => {
                setSelected(item);
                setActionError(undefined);
                setUploadAttempt(undefined);
              }}>
              <span className="asset-library-thumb">
                <AssetImage asset={item} thumbnail />
                {item.favorite && <span className="asset-library-item-star" title="已收藏">
                  <Star size={13} fill="currentColor" aria-label="已收藏" />
                </span>}
              </span>
              <strong>{item.name}</strong>
              <small>{item.category ?? sourceLabels[item.source]}</small>
            </button>
          </li>)}
        </ul>}
        {loading ? <p className="quiet-copy asset-library-status" role="status">正在读取素材…</p>
          : loadError ? <div className="asset-library-status" role="alert">
            <p className="quiet-copy">{loadError}</p>
            <button type="button" className="text-button" onClick={() => requestPage({ ...filters }, false)}>重新加载</button>
          </div> : !items.length && <p className="quiet-copy asset-library-status">
            {filtered ? '没有符合条件的素材。' : '素材库还没有图片。可上传 PNG 或 JPEG。'}
          </p>}
        {cursor && !loading && !loadError && <button type="button" className="button outline asset-library-more"
          disabled={busy} onClick={() => requestPage({ ...filters, before: cursor }, false)}>加载更多素材</button>}
      </section>

      <section className="asset-library-detail" aria-label="素材详情">
        {selected ? <>
          <div className="asset-library-preview"><AssetImage key={selected.id} asset={selected} /></div>
          <div className="asset-library-summary">
            <h3 title={selected.name}>{selected.name}</h3>
            <button type="button" className="icon-button asset-library-favorite"
              aria-label={selected.favorite ? '取消收藏' : '收藏素材'}
              title={selected.favorite ? '取消收藏' : '收藏素材'}
              aria-pressed={selected.favorite} disabled={restricted}
              onClick={() => saveMetadata(selected, { favorite: !selected.favorite })}>
              <Star size={19} fill={selected.favorite ? 'currentColor' : 'none'} />
            </button>
          </div>
          <small>{sourceLabels[selected.source]} · {selected.width} × {selected.height} 像素</small>
          {selected.originalFilename && selected.originalFilename !== selected.name && <small className="asset-library-filename"
            title={selected.originalFilename}>{selected.originalFilename}</small>}
          <CategoryEditor key={JSON.stringify([selected.id, selected.category])} asset={selected} categories={categories}
            disabled={restricted} onSave={(category) => saveMetadata(selected, { category })} />
          <div className="asset-library-use">
            {project && <>
              <small title={project.title} className="asset-library-target">当前作品 · {project.title}</small>
              {addBlocked && <small role="status">{addBlocked}</small>}
              <button type="button" className="button primary" disabled={busy || !!addBlocked}
                onClick={() => void act(() => onUse(selected, 'add'), '未收到加入结果，请核对作品后重试。')}>
                <ImagePlus size={15} />加入当前作品
              </button>
            </>}
            <button type="button" className={project ? 'button outline' : 'button primary'} disabled={busy}
              onClick={() => void act(() => onUse(selected, 'create'), '未收到新建结果，请核对作品后重试。')}>
              <Plus size={15} />新建作品
            </button>
          </div>
        </> : !!items.length && <p className="quiet-copy asset-library-detail-empty">选择一张素材查看详情。</p>}
      </section>
    </div>
  </dialog>;
}
