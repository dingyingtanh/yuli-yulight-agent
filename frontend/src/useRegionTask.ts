import { useEffect, useEffectEvent, useRef, useState } from 'react';
import { api, ApiError, requestKey } from './api';
import { isRunActive, nextSnapshot } from './runs';
import type { Layer, Project, RegionOptions, RegionRequest, Run } from './types';
import { useRunUpdates } from './useRunUpdates';

type Operation = 'create' | 'cancel' | 'discard' | 'apply';
type Candidate = NonNullable<RegionOptions['latest']>;

/** 只读恢复本修订的最近候选。写操作仅由显式点击发起，同一请求丢失响应时保留幂等键。 */
export function useRegionTask(project: Project, layer: Layer, stale: boolean,
                              onInvalid: (error: ApiError) => void, onSaved: (result: Project) => void) {
  const [options, setOptions] = useState<RegionOptions>();
  const [candidate, setCandidate] = useState<Candidate>();
  const [error, setError] = useState<string>();
  const [loading, setLoading] = useState(true);
  const [pending, setPending] = useState<Operation>();
  const lock = useRef(false);
  const last = useRef<{ body: string; key: string } | undefined>(undefined);
  const [query, setQuery] = useState({ restore: true });
  const { id, revision } = project;

  function failure(cause: unknown, message: string) {
    if (cause instanceof ApiError && (cause.status === 401 || cause.status === 404 || cause.code === 'REVISION_CONFLICT')) {
      onInvalid(cause);
    } else setError(cause instanceof ApiError ? cause.message : message);
  }
  const failed = useEffectEvent(failure);

  useEffect(() => {
    if (stale) return;
    const controller = new AbortController();
    setLoading(true);
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(12_000)]);
    api.regionOptions(id, layer.id, revision, signal).then(result => {
      if (controller.signal.aborted) return;
      setOptions(result);
      if (query.restore) setCandidate(result.latest ?? undefined);
      setError(undefined);
    }).catch(cause => {
      if (!controller.signal.aborted) failed(cause, '无法读取框选记录，请刷新重试。');
    }).finally(() => { if (!controller.signal.aborted) setLoading(false); });
    return () => controller.abort();
  }, [id, revision, layer.id, query, stale]);

  function update(run: Run) {
    if (run.status === 'CONFLICTED') {
      onInvalid(new ApiError(409, '作品已经更新，框选结果未覆盖新版本。', 'REVISION_CONFLICT'));
      return;
    }
    setError(undefined);
    setCandidate(current => current?.run.runId === run.runId
      ? { ...current, run: nextSnapshot(current.run, run) } : current);
  }

  useRunUpdates(candidate?.run, update, cause => failure(cause, '暂时无法查询进度，恢复连接后会继续查询。'));

  function reset() {
    last.current = undefined;
    setCandidate(undefined);
    setOptions(undefined);
    setQuery({ restore: false });
    setError(undefined);
  }

  async function submit(action: Operation, request?: RegionRequest) {
    if (lock.current || stale || loading) return;
    lock.current = true;
    setPending(action);
    setError(undefined);
    const runId = candidate?.run.runId;
    const body = JSON.stringify([action, runId, request]);
    const retry = last.current?.body === body;
    const key = retry ? last.current!.key : requestKey();
    last.current = { body, key };
    try {
      if (action === 'create' && request) {
        const run = await api.createRegion(id, request, key);
        // 幂等回放可能给出最初的排队快照。通过同一任务的订阅读取后续进度。
        setCandidate({ run, request });
      } else if (action === 'apply' && runId) {
        const result = await api.applyRegion(id, runId, revision, key);
        onSaved(retry ? await api.project(id, AbortSignal.timeout(10_000)) : result);
      } else if (action === 'discard' && runId) {
        await api.discardRegion(id, runId);
        reset();
      } else if (action === 'cancel' && runId) {
        const result = await api.cancel(runId, AbortSignal.timeout(15_000));
        if (result.status === 'CANCELLED') reset();
        else update(result);
      }
      last.current = undefined;
    } catch (cause) {
      failure(cause, action === 'create'
        ? '提交结果未知，未自动重发。请先点「查询记录」核对进度。'
        : '未收到操作结果，请重试或刷新作品核对。');
    } finally {
      lock.current = false;
      setPending(undefined);
    }
  }

  return {
    candidate, options, error, loading, pending, reset, submit,
    running: !!candidate && isRunActive(candidate.run.status),
    refresh: () => setQuery({ restore: true }),
  };
}
