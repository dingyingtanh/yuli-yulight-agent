import assert from 'node:assert/strict';
import test from 'node:test';
import { appliedSubjectId, applyMask, backgroundFit, cutoutBlock, pushMask } from '../src/cutout.ts';

test('subject alpha multiplies source alpha, preserves color and rejects an empty subject', () => {
  const source = Uint8ClampedArray.of(24, 60, 108, 180, 98, 81, 71, 0, 45, 99, 64, 255);
  assert.equal(applyMask(source, Uint8ClampedArray.of(90, 255, 255)), true);
  assert.deepEqual([...source], [24, 60, 108, 64, 98, 81, 71, 0, 45, 99, 64, 255]);
  assert.equal(applyMask(source, Uint8ClampedArray.of(0, 255, 0)), false);
  assert.throws(() => applyMask(source, Uint8ClampedArray.of(255)), RangeError);
});

test('cover centers the background without squashing portrait or landscape images', () => {
  const target = { width: 400, height: 300 };
  assert.deepEqual(backgroundFit({ width: 200, height: 400 }, target), { x: 0, y: -250, width: 400, height: 800 });
  assert.deepEqual(backgroundFit({ width: 300, height: 100 }, target), { x: -250, y: 0, width: 900, height: 300 });
  assert.deepEqual(backgroundFit({ width: 800, height: 600 }, target), { x: 0, y: 0, width: 400, height: 300 });
});

test('cutout availability follows visibility, lock, opacity and the number of layers to insert', () => {
  const layer = { id: 'subject', visible: true };
  for (const state of [{ locked: true }, { visible: false }, { opacity: 0 }]) {
    assert.ok(cutoutBlock({ ...layer, ...state }, 1, false));
  }
  assert.ok(cutoutBlock(layer, 32, false));
  assert.ok(cutoutBlock(layer, 31, true));
  assert.equal(cutoutBlock(layer, 31, false), undefined);
  assert.equal(cutoutBlock(layer, 30, true), undefined);
});

test('select the newly created subject between existing layers even with a new background', () => {
  const project = (...ids) => ({ document: { layers: ids.map(id => ({ id })) } });
  const prior = project('bottom', 'origin', 'top');
  assert.equal(appliedSubjectId(prior, project('bottom', 'origin', 'new', 'top')), 'new');
  assert.equal(appliedSubjectId(prior, project('bottom', 'origin', 'bg', 'new', 'top')), 'new');
  assert.equal(appliedSubjectId(prior, prior), undefined);
});

test('brush history discards redo on a new stroke and bounds retained full-size masks', () => {
  const mask = n => Uint8ClampedArray.of(n);
  const current = { steps: [mask(1), mask(2), mask(3)], index: 1 };
  const next = pushMask(current, mask(4));
  assert.deepEqual(next, { steps: [mask(1), mask(2), mask(4)], index: 2 });
  assert.equal(current.steps[2][0], 3);
  let history = current;
  for (let n = 5; n <= 40; n++) history = pushMask(history, mask(n));
  assert.ok(history.steps.length <= 20);
  assert.equal(history.steps[history.index][0], 40);
});
