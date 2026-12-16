import { Activity, HardDrive, RefreshCw, Wallet, X } from 'lucide-react';
import { useCallback, useEffect, useEffectEvent, useId, useRef, useState } from 'react';
import { api, ApiError } from './api';
import type { AccountUsage, InventoryBatch } from './types';
import './usageDialog.css';

const number = new Intl.NumberFormat('zh-CN');
const amount = new Intl.NumberFormat('zh-CN', {
  style: 'currency', currency: 'CNY', minimumFractionDigits: 2, maximumFractionDigits: 6,
});
const size = new Intl.NumberFormat('zh-CN', { maximumFractionDigits: 2 });

function formattedBytes(bytes: number) {
  for (const [scale, label] of [[1024 ** 4, 'TiB'], [1024 ** 3, 'GiB'], [1024 ** 2, 'MiB'], [1024, 'KiB']] as const) {
    if (bytes >= scale) return `${size.format(bytes / scale)} ${label}`;
  }
  return `${number.format(bytes)} B`;
}

function formattedMoney(value: number) {
  return value > 0 && value < 0.000001 ? '< ¥0.000001' : amount.format(value);
}

function useUsageRequest<T>(load: (signal: AbortSignal) => Promise<T>, onUnauthorized: () => void) {
  const [query, setQuery] = useState(0);
  const [state, setState] = useState<{ data?: T; loading: boolean; error?: string }>({ loading: true });
  const reportUnauthorized = useEffectEvent(onUnauthorized);

  useEffect(() => {
    const controller = new AbortController();
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)]);
    setState((previous) => ({ data: previous.data, loading: true }));
    void load(signal).then((data) => {
      if (!controller.signal.aborted) setState({ data, loading: false });
    }).catch((cause: unknown) => {
      if (controller.signal.aborted) return;
      if (cause instanceof ApiError && cause.status === 401) reportUnauthorized();
      setState({ loading: false, error: cause instanceof ApiError ? cause.message : '无法读取用量，请重试。' });
    });
    return () => controller.abort();
  }, [load, query]);

  return { ...state, refresh: () => setQuery((value) => value + 1) };
}

function UsageBar({ used, limit }: { used: number; limit: number }) {
  if (limit <= 0) return null;
  return <div className="usage-bar" aria-hidden="true" data-full={used >= limit}>
    <div style={{ width: `${Math.min(100, used / limit * 100)}%` }} />
  </div>;
}

function DailyUsage({ label, used, limit, unit, enforced = true }: {
  label: string;
  used: number;
  limit: number;
  unit: string;
  enforced?: boolean;
}) {
  return <div className="usage-daily-card">
    <dt>{label}</dt>
    <dd><strong>{number.format(used)}</strong> / {number.format(limit)} {unit}
      {enforced && <UsageBar used={used} limit={limit} />}
    </dd>
  </div>;
}

function AccountSummary({ account }: { account: AccountUsage }) {
  const { models, storage } = account;
  const id = useId();
  return <div className="usage-summary">
    <section className="usage-section usage-daily" aria-labelledby={id + '-limits'}>
      <div className="usage-section-heading">
        <h3 id={id + '-limits'}>今日模型用量</h3>
        <small>北京时间每日零点重置</small>
      </div>
      <dl className="usage-daily-grid">
        <DailyUsage label="文生图" used={models.generationToday} unit="张"
          limit={models.generationDailyLimit} enforced={models.enforced} />
        <DailyUsage label="AI 规划" used={models.planToday} unit="次"
          limit={models.planDailyLimit} enforced={models.enforced} />
        <DailyUsage label="云端框选" used={models.regionToday} limit={5} unit="次" />
      </dl>
      {!models.enforced && <p className="quiet-copy">文生图与 AI 规划限额未启用，上方显示配置额度。</p>}
    </section>

    <section className="usage-section" aria-labelledby={id + '-cost'}>
      <div className="usage-section-heading">
        <h3 id={id + '-cost'}><Wallet size={16} aria-hidden="true" /> 模型费用估算</h3><small>近 30 天</small>
      </div>
      <strong className="usage-amount">{formattedMoney(models.estimatedCost30Days)}</strong>
      {(models.imageCount30Days > 0 || models.promptTokens30Days > 0 || models.completionTokens30Days > 0) &&
        <dl className="usage-data">
          {models.imageCount30Days > 0 && <div><dt>已记录生成图片</dt><dd>{number.format(models.imageCount30Days)} 张</dd></div>}
          {models.promptTokens30Days > 0 && <div><dt>输入 Token</dt><dd>{number.format(models.promptTokens30Days)}</dd></div>}
          {models.completionTokens30Days > 0 && <div><dt>输出 Token</dt><dd>{number.format(models.completionTokens30Days)}</dd></div>}
        </dl>}
      {(models.pending30Days > 0 || models.unpriced30Days > 0) &&
        <dl className="usage-data usage-cost-exceptions">
          {models.pending30Days > 0 && <div><dt>待核对</dt><dd>{number.format(models.pending30Days)} 笔</dd></div>}
          {models.unpriced30Days > 0 && <div><dt>无法估价</dt><dd>{number.format(models.unpriced30Days)} 笔</dd></div>}
        </dl>}
      <p className="quiet-copy">金额按配置费率估算，结算以供应商账单为准。</p>
    </section>

    <section className="usage-section" aria-labelledby={id + '-storage'}>
      <div className="usage-section-heading"><h3 id={id + '-storage'}><HardDrive size={16} aria-hidden="true" /> 素材存储</h3>
        <small>{storage.enforced ? '容量限额已启用' : '容量限额未启用'}</small>
      </div>
      <div className="usage-storage-amount">
        <strong className="usage-amount">{formattedBytes(storage.bytes)}</strong><small>已知占用</small>
      </div>
      {storage.enforced && <UsageBar used={storage.bytes} limit={storage.limitBytes} />}
      <dl className="usage-data">
        <div><dt>登记素材</dt><dd>{number.format(storage.assets)} 个</dd></div>
        {storage.enforced && <div><dt>容量上限</dt><dd>{formattedBytes(storage.limitBytes)}</dd></div>}
      </dl>
      {storage.unknown > 0 && <p className="quiet-copy">有 {number.format(storage.unknown)} 个旧素材待盘点，容量尚未计入。
        {storage.enforced && '新增素材前须完成盘点。'}</p>}
      {storage.enforced && storage.bytes >= storage.limitBytes && <p className="quiet-copy">已达到素材容量上限。</p>}
    </section>
  </div>;
}

function UsageFeedback({ loading, error, reload }: { loading: boolean; error?: string; reload: () => void }) {
  if (error) return <div className="alert usage-feedback" role="alert"><span>{error}</span>
    <button type="button" className="text-button" onClick={reload}>重试</button>
  </div>;
  return loading ? <p className="quiet-copy usage-feedback" role="status">正在读取用量…</p> : null;
}

function AdminUsage({ onUnauthorized, onInventoryRunning, onMeasured }: {
  onUnauthorized: () => void;
  onInventoryRunning: (running: boolean) => void;
  onMeasured: (owner: string) => void;
}) {
  const [cursors, setCursors] = useState<string[]>([]);
  const before = cursors.at(-1);
  const readAccounts = useCallback((signal: AbortSignal) => api.accountUsages(before, signal), [before]);
  const accounts = useUsageRequest(readAccounts, onUnauthorized);
  const [selected, setSelected] = useState<string>();
  const [batch, setBatch] = useState<{ owner: string; result: InventoryBatch }>();
  const [inventoryError, setInventoryError] = useState<string>();
  const [running, setRunning] = useState(false);
  const pending = useRef(false);
  const target = accounts.data?.items.find((entry) => entry.owner === selected);
  const previous = batch?.owner === target?.owner ? batch?.result : undefined;

  function select(owner?: string) {
    setSelected(owner);
    setInventoryError(undefined);
    setBatch(undefined);
  }

  async function inventory() {
    if (!target || pending.current || accounts.loading || !target.storage.unknown) return;
    const owner = target.owner;
    pending.current = true;
    setRunning(true);
    onInventoryRunning(true);
    setInventoryError(undefined);
    try {
      const result = await api.inventoryStorage(owner, previous?.nextCursor ?? undefined);
      setBatch({ owner, result });
      accounts.refresh();
      onMeasured(owner);
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 401) onUnauthorized();
      if (cause instanceof ApiError && cause.status === 403) accounts.refresh();
      setInventoryError(cause instanceof ApiError ? cause.message : '未能确认本批盘点结果，请刷新后重试。');
    } finally {
      pending.current = false;
      setRunning(false);
      onInventoryRunning(false);
    }
  }

  return <>
    <div className="usage-admin-heading">
      <p className="quiet-copy">选择账号查看模型和素材用量。</p>
      <button type="button" className="icon-text" disabled={accounts.loading || running} onClick={accounts.refresh}>
        <RefreshCw size={15} aria-hidden="true" />刷新账号用量
      </button>
    </div>
    <UsageFeedback loading={accounts.loading} error={accounts.error} reload={accounts.refresh} />
    {accounts.data && <div className="usage-admin" aria-busy={accounts.loading || running}>
      <div className="usage-account-browser">
        {accounts.data.items.length > 0 ? <ul className="usage-account-list" aria-label="账号列表">
          {accounts.data.items.map((entry) => <li key={entry.owner}>
            <button type="button" className="usage-account-row" aria-label={entry.owner} aria-pressed={selected === entry.owner}
              disabled={running || accounts.loading} onClick={() => { if (selected !== entry.owner) select(entry.owner); }}>
              <strong>{entry.owner}</strong><small>{formattedBytes(entry.storage.bytes)} 已知占用</small>
              {entry.storage.unknown > 0 && <small>{number.format(entry.storage.unknown)} 个待盘点</small>}
            </button>
          </li>)}
        </ul> : <p className="quiet-copy">这一页没有账号。</p>}
        {(cursors.length > 0 || accounts.data.nextCursor) && <div className="usage-account-pagination">
          <button type="button" className="text-button" disabled={!cursors.length || accounts.loading || running} onClick={() => {
            select();
            setCursors((current) => current.at(-1) === before ? current.slice(0, -1) : current);
          }}>上一页</button>
          <button type="button" className="text-button" disabled={!accounts.data.nextCursor || accounts.loading || running} onClick={() => {
            const cursor = accounts.data?.nextCursor;
            if (!cursor) return;
            select();
            setCursors((current) => current.at(-1) === cursor ? current : [...current, cursor]);
          }}>下一页</button>
        </div>}
      </div>
      {target && <section className="usage-account-detail" aria-label={`${target.owner} 的用量`}>
        <h3 className="usage-selected-account">{target.owner}</h3>
        <AccountSummary account={target} />
        {(target.storage.unknown > 0 || previous || inventoryError) && <section className="usage-section usage-inventory"
          aria-label="旧素材盘点">
          <h3>旧素材盘点</h3>
          {target.storage.unknown > 0 && <>
            <p className="quiet-copy">每次读取一批现有对象的大小并补齐计量。</p>
            <button type="button" className="button outline" disabled={running || accounts.loading || accounts.error !== undefined}
              onClick={() => void inventory()}>{running ? '正在盘点…' : previous?.nextCursor ? '继续盘点' : '盘点旧素材'}</button>
          </>}
          {previous && <p className="quiet-copy" role="status">
            本批检查 {number.format(previous.scanned)} 个，完成 {number.format(previous.measured)} 个。
            {previous.failed > 0 && ` ${number.format(previous.failed)} 个暂未取得大小。`}
          </p>}
          {inventoryError && <p className="alert" role="alert">{inventoryError}</p>}
        </section>}
      </section>}
    </div>}
  </>;
}

/** 展示本人用量。按账号汇总和旧素材盘点由服务端管理员权限控制。 */
export function UsageDialog({ onClose, onUnauthorized }: { onClose: () => void; onUnauthorized: () => void }) {
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const locked = useRef(false);
  const [running, setRunning] = useState(false);
  const [adminView, setAdminView] = useState(false);
  const usage = useUsageRequest(api.ownUsage, onUnauthorized);
  const showAdmin = adminView && usage.data?.admin;

  useEffect(() => { dialog.current?.showModal(); }, []);

  return <dialog ref={dialog} className="delete-dialog usage-dialog" aria-labelledby={id}
    onClose={onClose} onCancel={(event) => { if (locked.current) event.preventDefault(); }}>
    <header className="usage-heading">
      <h2 className="inspector-title" id={id}><Activity size={18} aria-hidden="true" /> 账号用量</h2>
      <button type="button" className="icon-button" aria-label="关闭用量" autoFocus disabled={running}
        onClick={() => { if (!locked.current) dialog.current?.close(); }}><X size={18} /></button>
    </header>
    {usage.data?.admin && <nav className="usage-tabs" aria-label="用量视图">
      <button type="button" className="icon-text" disabled={running}
        aria-pressed={!showAdmin} onClick={() => setAdminView(false)}>我的用量</button>
      <button type="button" className="icon-text" disabled={running}
        aria-pressed={!!showAdmin} onClick={() => setAdminView(true)}>按账号汇总</button>
    </nav>}
    <div className="usage-content">
      {showAdmin ? <AdminUsage onUnauthorized={onUnauthorized} onInventoryRunning={(value) => {
        locked.current = value;
        setRunning(value);
      }} onMeasured={(owner) => { if (owner === usage.data?.owner) usage.refresh(); }} /> : <>
        <div className="usage-admin-heading">
          <p className="usage-owner">{usage.data?.owner}</p>
          <button type="button" className="icon-text" disabled={usage.loading} onClick={usage.refresh}>
            <RefreshCw size={15} aria-hidden="true" />刷新用量
          </button>
        </div>
        <UsageFeedback loading={usage.loading} error={usage.error} reload={usage.refresh} />
        {usage.data && <AccountSummary account={usage.data} />}
      </>}
    </div>
  </dialog>;
}
