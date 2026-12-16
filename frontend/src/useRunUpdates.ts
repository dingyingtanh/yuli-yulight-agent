import { useEffect, useRef } from 'react';
import { api } from './api';
import { isRunActive, nextSnapshot } from './runs';
import type { Run } from './types';

export function useRunUpdates(run: Run | undefined, onUpdate: (run: Run) => void, onError: (error: unknown) => void) {
  const current = useRef(run);
  const update = useRef(onUpdate);
  const error = useRef(onError);
  useEffect(() => { current.current = run; update.current = onUpdate; error.current = onError; }, [run, onUpdate, onError]);

  const id = run?.runId;
  const active = isRunActive(run?.status);
  useEffect(() => {
    if (!id || !active) return;
    let alive = true;
    let fetching = false;
    let pending = false;
    let source: EventSource | undefined;
    let streamVersion = 0;

    function accept(snapshot: Run, reset = false) {
      if (!alive || snapshot.runId !== id) return;
      current.current = reset ? snapshot : nextSnapshot(current.current, snapshot);
      if (!isRunActive(current.current.status)) source?.close();
      update.current(current.current);
    }

    function readEvent(event: Event): Run | undefined {
      try {
        const payload = JSON.parse((event as MessageEvent<string>).data) as Run;
        if (payload.runId === id && Number.isSafeInteger(payload.lastEventSequence)) return payload;
      } catch {
        // The snapshot endpoint can still recover the current state.
      }
      return undefined;
    }

    function subscribe(after: number) {
      if (!id) return;
      source = api.events(id, after);
      source.onmessage = refresh;
      source.onopen = refresh;
      source.addEventListener('run.updated', (event) => {
        const snapshot = readEvent(event);
        if (snapshot) accept(snapshot);
        else void refresh();
      });
      source.addEventListener('run.reset', (event) => {
        const snapshot = readEvent(event);
        if (!snapshot) return;
        source?.close();
        streamVersion += 1;
        accept(snapshot, true);
        if (alive && isRunActive(snapshot.status)) subscribe(snapshot.lastEventSequence);
      });
    }

    async function refresh() {
      if (!alive || !id) return;
      if (fetching) { pending = true; return; }
      fetching = true;
      pending = false;
      const fetchingFrom = streamVersion;
      try {
        const snapshot = await api.run(id, AbortSignal.timeout(10_000));
        if (fetchingFrom === streamVersion) accept(snapshot);
      } catch (cause) {
        if (alive) error.current(cause);
      } finally {
        fetching = false;
        if (pending && alive) void refresh();
      }
    }

    subscribe(current.current?.lastEventSequence ?? 0);
    window.addEventListener('online', refresh);
    const timer = window.setInterval(refresh, 2500);
    void refresh();
    return () => {
      alive = false;
      source?.close();
      window.removeEventListener('online', refresh);
      window.clearInterval(timer);
    };
  }, [id, active]);
}
