import assert from 'node:assert/strict';
import test from 'node:test';
import { editMetrics, maskMetrics } from '../experiments/selection/metrics.mjs';

test('the strict check counts even a one-unit difference or a change in the alpha channel', () => {
  const before = new Uint8ClampedArray(16);
  const after = before.slice();
  after[0] = 34;
  after[5] = 1;
  after[11] = 255;
  const diff = editMetrics(before, after, Uint8Array.of(255, 0, 0, 0));
  assert.equal(diff.outside, 3);
  assert.equal(diff.changedOutside, 2);
  assert.equal(diff.visibleOutside, 1);
  assert.equal(diff.visibleInside, 1);
  assert.throws(() => editMetrics(before, after.subarray(0, 8), Uint8Array.of(255, 0)), RangeError);
});

test('soft alpha scores penalize both lost transparency and background leak', () => {
  const truth = Uint8Array.of(0, 127, 255, 0);
  const exact = maskMetrics(truth, truth, 2);
  assert.equal(exact.iou, 1);
  assert.equal(exact.retained, 1);
  assert.equal(exact.edgeError, 0);
  assert.equal(exact.translucentError, 0);
  const result = maskMetrics(truth, Uint8Array.of(100, 255, 155, 0), 2);
  assert.equal(result.retained, (127 + 155) / (127 + 255));
  assert.equal(result.iou, (127 + 155) / (100 + 255 + 255));
  assert.equal(result.edgeError, 328 / (4 * 255));
  assert.equal(result.translucentError, 128 / 255);
});

test('edge evaluation stays within each row and handles a uniform mask', () => {
  const truth = new Uint8Array(12).fill(255);
  const exact = maskMetrics(truth, truth, 6);
  assert.equal(exact.edgeError, null);
  assert.equal(exact.translucentError, null);
  truth[0] = 0;
  const changed = truth.slice();
  changed[5] = 0;
  assert.equal(maskMetrics(truth, changed, 6).edgeError, 0);
  assert.throws(() => maskMetrics(truth, changed, 5), RangeError);
});
