import test from 'node:test';
import assert from 'node:assert/strict';
import { isRunActive, mergeGenerations, nextSnapshot, recoverRun } from '../src/runs.ts';

test('an old snapshot cannot reset progress after an out-of-order response', () => {
  const current = { runId: 'one', status: 'SUCCEEDED', lastEventSequence: 4 };
  assert.equal(nextSnapshot(current, { runId: 'one', status: 'RUNNING', lastEventSequence: 3 }), current);
});

test('paused, failed and waiting for reconciliation are not polled as work in progress', () => {
  for (const status of ['PAUSED', 'FAILED', 'NEEDS_RECONCILIATION']) {
    assert.equal(isRunActive(status), false, status);
  }
  assert.equal(isRunActive('PENDING'), true);
  assert.equal(isRunActive('RUNNING'), true);
});

const queued = { runId: 'a', projectId: null, lastEventSequence: 1, status: 'QUEUED', assetIds: [] };
const finished = { ...queued, status: 'SUCCEEDED', lastEventSequence: 3, assetIds: ['img1', 'img2'] };
const item = { ...queued, prompt: '湖面', count: 2, createdAt: '2026-12-12T00:00:00Z' };

test('pending selection previews do not take over the project edit or generation panels', () => {
  const pending = ['REGION_CLOUD', 'REGION_LOCAL'].map(kind => ({ ...queued, kind, projectId: 'p' }));
  assert.equal(recoverRun(pending, undefined, 'p'), undefined);
  const edit = { ...queued, runId: 'edit', projectId: 'p' };
  assert.equal(recoverRun([...pending, edit], undefined, 'p'), edit);
  assert.equal(recoverRun([...pending, queued], undefined), queued);
});

test('generation pages retain their order, prompt and newest status when results overlap', () => {
  const older = { ...item, runId: 'b' };
  const page = mergeGenerations([item], [{ ...item, ...finished }, older]);
  assert.deepEqual(page.map(entry => entry.runId), ['a', 'b']);
  assert.deepEqual(mergeGenerations(page, [item]), page);
  assert.equal(page[0].prompt, item.prompt);
  assert.deepEqual(page[0].assetIds, finished.assetIds);
});

test('recovery distinguishes generation from project-specific runs and ignores finished work', () => {
  const edit = { ...queued, runId: 'edit', projectId: 'p1' };
  const active = [edit, queued, { ...queued, runId: 'older' }];
  assert.equal(recoverRun(active, undefined), queued);
  assert.equal(recoverRun(active, undefined, 'p1'), edit);
  assert.equal(recoverRun(active, undefined, 'p2'), undefined);
  assert.equal(recoverRun([finished, { ...queued, status: 'NEEDS_RECONCILIATION' }], undefined), undefined);
});

test('late recovery cannot replace a new submission or resurrect its own completed task', () => {
  const submitted = { ...queued, runId: 'new' };
  assert.equal(recoverRun([queued], submitted), submitted);
  assert.equal(recoverRun([queued], finished), finished);
  assert.equal(recoverRun([{ ...queued, runId: 'other' }], finished).runId, 'other');
});
