import test from 'node:test';
import assert from 'node:assert/strict';
import { appendVersions, copyTitle, groupVersions } from '../src/versions.ts';

const snapshot = (id, source, runId, stepNumber) => ({ id, source, runId, stepNumber });
const first = snapshot('a', null);
const crop = snapshot('b', 'AGENT', 'job', 1);
const adjust = snapshot('c', 'AGENT', 'job', 2);
const page = (items, nextCursor = null) => ({ revision: 6, currentVersionId: 'b', items, nextCursor });

test('keep the head distinct from the newest snapshot after undo and group one task across pages', () => {
  const newer = page([adjust], 'next');
  const merged = appendVersions(6, newer, page([crop, first]));
  assert.deepEqual(merged, page([adjust, crop, first]));
  assert.deepEqual(groupVersions(merged.items), [[adjust, crop], [first]]);
  assert.deepEqual(newer, page([adjust], 'next'));
});

test('different tasks, manual edits and snapshots without a reliable source remain distinct', () => {
  const secondJob = snapshot('d', 'AGENT', 'other-job', 1);
  const legacy = snapshot('x', null);
  const manual = snapshot('e', 'MANUAL');
  const entries = [manual, secondJob, adjust, crop, first, legacy];
  assert.deepEqual(groupVersions(entries), [[manual], [secondJob], [adjust, crop], [first], [legacy]]);
});

test('do not mix pages from different revisions or reuse a stale first page', () => {
  const newer = page([adjust], 'next');
  assert.equal(appendVersions(5, undefined, newer), undefined);
  assert.equal(appendVersions(6, newer, { ...page([crop]), revision: 7 }), undefined);
  assert.equal(appendVersions(6, newer, { ...page([crop]), currentVersionId: 'c' }), undefined);
  assert.deepEqual(appendVersions(6, undefined, newer), newer);
});

test('copy titles fit the project limit without splitting emoji or copying control characters', () => {
  assert.equal(copyTitle('  春日海报  '), '春日海报 · 副本');
  assert.equal(copyTitle('海\n报'), '海 报 · 副本');
  assert.equal(copyTitle('云'.repeat(114) + '🌤图'), '云'.repeat(114) + ' · 副本');
  assert.equal(copyTitle('云'.repeat(120)).length, 120);
});
