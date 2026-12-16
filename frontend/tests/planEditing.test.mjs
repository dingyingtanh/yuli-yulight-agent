import test from 'node:test';
import assert from 'node:assert/strict';
import { changedParams, describeParams, editParam, parameterError, matchesRevision } from '../src/planEditing.ts';

const steps = [
  { id: 'crop1', toolId: 'crop', layerId: 'base', params: { x: 0, y: 0, width: 120, height: 80 }, dependsOn: [] },
  { id: 'color', toolId: 'adjust', layerId: 'base', params: { brightness: 15 }, dependsOn: ['crop1'] },
  { id: 'spin', toolId: 'rotate', layerId: 'base', params: { degrees: -90 }, dependsOn: ['color'] },
  { id: 'opacity', toolId: 'opacity', layerId: 'base', params: { opacity: 0.5 }, dependsOn: ['spin'] },
];

test('only changed parameters are submitted and the original steps and dependencies stay frozen', () => {
  const source = structuredClone(steps);
  const next = editParam(source, 1, 'brightness', 8);
  assert.deepEqual(source, steps);
  assert.deepEqual(changedParams(source, next), [{ stepId: 'color', params: { brightness: 8 } }]);
  assert.deepEqual(next[1].dependsOn, ['crop1']);
  const more = editParam(next, 0, 'width', 60);
  assert.deepEqual(changedParams(source, more)[0], { stepId: 'crop1', params: { x: 0, y: 0, width: 60, height: 80 } });
  assert.equal(describeParams(next[1].params), '亮度 8%');
  assert.equal(describeParams(steps[2].params), '角度 -90°');
  assert.equal(describeParams(steps[3].params), '不透明度 50%');
  assert.equal(describeParams({ y: 20, width: 3, height: 5, x: 2 }), 'X 2 · Y 20 · 宽度 3 · 高度 5');
});

test('omitted color controls default to zero and reverting all changes needs no draft', () => {
  const bright = editParam(steps, 1, 'brightness', 0);
  const both = editParam(bright, 1, 'saturation', 5.5);
  assert.deepEqual(changedParams(steps, both), [{ stepId: 'color', params: { brightness: 0, saturation: 5.5 } }]);
  assert.deepEqual(changedParams(steps, editParam(editParam(both, 1, 'saturation', 0), 1, 'brightness', 15)), []);
});

test('validation identifies the first invalid step and allows fractional rotation and color adjustments', () => {
  for (const [i, key, invalid] of [[0, 'x', -1], [0, 'width', NaN], [0, 'height', 1.25], [0, 'y', 8192],
    [1, 'brightness', -101], [1, 'saturation', Infinity], [2, 'degrees', 361]]) {
    assert.match(parameterError(editParam(steps, i, key, invalid)), new RegExp('第 ' + (i + 1) + ' 步'));
  }
  for (const [i, key, valid] of [[0, 'height', 8192], [1, 'brightness', -100], [1, 'saturation', 0.1],
    [2, 'degrees', -360], [2, 'degrees', 90.5]]) {
    assert.equal(parameterError(editParam(steps, i, key, valid)), undefined);
  }
});

test('a preview or draft belongs only to its exact project and revision', () => {
  const plan = { projectId: 'A', baseRevision: 3 };
  assert.equal(matchesRevision(plan, { id: 'A', revision: 3 }), true);
  assert.equal(matchesRevision(plan, { id: 'B', revision: 3 }), false);
  assert.equal(matchesRevision(plan, { id: 'A', revision: 4 }), false);
  assert.equal(matchesRevision(plan, undefined), false);
});
