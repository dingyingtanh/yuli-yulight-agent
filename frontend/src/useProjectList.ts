import { useCallback, useEffect, useRef, useState } from 'react';
import { api, ApiError } from './api';
import { mergeProjectPage, updateProjectList } from './projects';
import type { Project } from './types';

type Query = { search: string; before?: string };

/** 分页读取本人作品。首次载入恢复上次打开的作品，后续搜索和翻页只更新侧栏。 */
export function useProjectList(username: string, project: Project | undefined, open: (project?: Project) => void,
                               onError: (cause: unknown) => void) {
  const [projects, setProjects] = useState<Project[]>([]);
  const [request, setRequest] = useState<Query>({ search: '' });
  const [cursor, setCursor] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  const initialized = useRef(false);
  const previous = useRef(project);

  // 列表外的旧作品经编辑会移到第一页。名称变化也可能改变搜索命中情况，重查时保留最新关键词。
  useEffect(() => {
    const last = previous.current;
    previous.current = project;
    if (project && last?.id === project.id && project.revision > last.revision
        && (last.title !== project.title || !projects.some((item) => item.id === project.id))) {
      setRequest((current) => ({ search: current.search }));
    }
  }, [project, projects]);

  useEffect(() => {
    const controller = new AbortController();
    const { search, before } = request;
    setLoading(true);
    setFailed(false);
    async function read() {
      try {
        const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)]);
        const page = await api.projectPage(search.trim(), before, signal);
        if (controller.signal.aborted) return;
        if (!initialized.current) {
          const last = localStorage.getItem(`yulight:last-project:${username}`);
          let preferred = page.items.find((item) => item.id === last);
          if (last && !preferred && /^[0-9a-f-]{36}$/i.test(last)) {
            try {
              preferred = await api.project(last, signal);
            } catch (cause) {
              if (!(cause instanceof ApiError && cause.status === 404)) throw cause;
            }
          }
          if (controller.signal.aborted) return;
          initialized.current = true;
          open(preferred ?? page.items[0]);
        }
        setProjects((current) => {
          if (before) return mergeProjectPage(current, page.items);
          const latest = previous.current;
          return latest ? updateProjectList(page.items, latest) : page.items;
        });
        setCursor(page.nextCursor);
      } catch (cause) {
        if (controller.signal.aborted) return;
        if (cause instanceof ApiError && cause.status === 401) onError(cause);
        else setFailed(true);
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    }
    const timer = window.setTimeout(read, search && !before ? 220 : 0);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [request, username, open, onError]);

  const update = useCallback((next: Project) => {
    setProjects((current) => updateProjectList(current, next));
  }, []);

  function search(value: string) {
    setProjects([]);
    setCursor(null);
    setRequest({ search: value });
  }

  function created(project: Project) {
    initialized.current = true;
    setProjects((current) => request.search ? [project] : [project, ...current]);
    setRequest({ search: '' });
  }

  function remove(id: string) {
    setProjects((current) => current.filter((item) => item.id !== id));
    if (loading || projects.length <= 1) setRequest((current) => ({ search: current.search }));
  }

  return {
    projects, update, created, remove,
    controls: {
      search: request.search, loading, failed, initialized: initialized.current, hasMore: !!cursor, onSearch: search,
      onMore: () => { if (cursor && !loading) setRequest({ search: request.search, before: cursor }); },
      onRetry: () => setRequest({ ...request }),
    },
  };
}

/** 作品侧栏的查询状态和操作。切换搜索词时从第一页重新读取。 */
export type ProjectListControls = ReturnType<typeof useProjectList>['controls'];
