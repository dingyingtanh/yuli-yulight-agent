import test from 'node:test';
import assert from 'node:assert/strict';
import { addedLayerId, adjacentProject, canApplyProject, candidateLayerBlockReason, generatedProjectTitle,
  mergeProjectPage, selectionAfterEdit, updateProjectList } from '../src/projects.ts';

const projects = ['a', 'b', 'c'].map((id) => ({ id, title: '生成图片', revision: 2 }));
const original = { ...projects[0], document: { layers: [{ id: 'base', assetId: 'image' }] } };
const withCandidate = {
  ...original, revision: 3,
  document: { layers: [...original.document.layers, { id: 'copy', assetId: 'image' }] },
};

test('adding a candidate requires an idle project with room for another layer', () => {
  assert.ok(candidateLayerBlockReason(undefined, false));
  assert.match(candidateLayerBlockReason(original, true), /编辑/);
  const layered = (count) => ({ ...original, document: { layers: Array(count) } });
  assert.equal(candidateLayerBlockReason(layered(31), false), undefined);
  assert.match(candidateLayerBlockReason(layered(32), false), /32/);
});

test('a candidate selects the new top layer even when the same asset was used before', () => {
  assert.equal(addedLayerId(original, withCandidate), 'copy');
  assert.equal(addedLayerId(original, { ...original, revision: 3 }), undefined);
  assert.equal(addedLayerId(original, { ...withCandidate, revision: 4 }), undefined);
  assert.equal(addedLayerId(original, { ...withCandidate, id: 'b' }), undefined);
});

test('only a current response for the open project may change the canvas or selection', () => {
  assert.equal(canApplyProject(original, withCandidate), true);
  assert.equal(canApplyProject(withCandidate, withCandidate), true);
  assert.equal(canApplyProject(withCandidate, original), false);
  assert.equal(canApplyProject(projects[1], withCandidate), false);
  assert.equal(canApplyProject(undefined, withCandidate), false);
});

test('deleting the open project selects its next neighbor, then the previous one, then an empty canvas', () => {
  assert.equal(adjacentProject(projects, 'b'), projects[2]);
  assert.equal(adjacentProject(projects, 'c'), projects[1]);
  assert.equal(adjacentProject([projects[0]], 'a'), undefined);
});

test('a late edit response cannot restore a deleted project or overwrite a newer revision', () => {
  const remaining = projects.slice(1);
  assert.deepEqual(updateProjectList(remaining, projects[0]), remaining);
  assert.deepEqual(updateProjectList(remaining, { ...projects[1], revision: 1 }), remaining);
  const edited = { ...projects[1], revision: 3 };
  assert.deepEqual(updateProjectList(remaining, edited), [edited, projects[2]]);
});

test('a duplicate above the source is selected even below another layer sharing its asset', () => {
  const [base, top] = withCandidate.document.layers;
  const duplicate = { ...base, id: 'middle' };
  const result = { ...withCandidate, revision: 4, document: { layers: [base, duplicate, top] } };
  assert.equal(selectionAfterEdit(withCandidate, result, base.id), duplicate.id);
  assert.equal(selectionAfterEdit(withCandidate, { ...result, revision: 6 }, base.id), base.id);
  assert.equal(selectionAfterEdit(result, { ...result, revision: 5 }, duplicate.id), duplicate.id);
});

test('a single copy in a confirmed plan is selected when its intermediate revision is skipped', () => {
  const renamed = { ...original.document.layers[0], name: '云影' };
  const copy = { ...renamed, id: 'copy', name: '云影 副本' };
  const final = { ...original, revision: 4, document: { layers: [renamed, copy] } };
  assert.equal(selectionAfterEdit(original, final, 'base', 2), 'copy');
  assert.equal(selectionAfterEdit(original, { ...final, revision: 5 }, 'base', 2), 'base');
});

test('removing a layer keeps the nearest remaining layer selected without changing a different selection', () => {
  const [base, top] = withCandidate.document.layers;
  const previous = { ...original, document: { layers: [base, { id: 'middle' }, top] } };
  assert.equal(selectionAfterEdit(previous, withCandidate, 'middle'), base.id);
  assert.equal(selectionAfterEdit(previous, withCandidate, top.id), top.id);
  assert.equal(selectionAfterEdit(withCandidate, { ...original, revision: 4 }, top.id), base.id);
  assert.equal(selectionAfterEdit(withCandidate, { ...original, revision: 4, document: { layers: [top] } }, base.id), top.id);
});

test('project pagination merges overlapping IDs in server order and keeps newer local revisions', () => {
  const edited = { ...projects[1], revision: 4, title: '新标题' };
  assert.deepEqual(mergeProjectPage([projects[0], edited], projects.slice(1)), [projects[0], edited, projects[2]]);
  assert.deepEqual(mergeProjectPage(projects, [edited]), [projects[0], edited, projects[2]]);
});

test('generated project titles distinguish time and candidate number without copying the prompt', () => {
  const date = new Date(2026, 0, 9, 8, 7, 6);
  assert.equal(generatedProjectTitle(3, date), '生成图 2026-01-09 08:07:06 · 3');
  assert.notEqual(generatedProjectTitle(1, date), generatedProjectTitle(2, date));
});
