import test from 'node:test';
import assert from 'node:assert/strict';
import { placedViewport, zoomAt } from '../src/viewport.ts';

test('fit centers the canvas while keeping room for its outline', () => {
  assert.deepEqual(placedViewport({ width: 800, height: 500 }, { width: 1200, height: 600 }), {
    x: 32, y: 66, scale: 184 / 300,
  });
});

test('zoom preserves the canvas point under the cursor', () => {
  const result = zoomAt({ x: 10, y: 20, scale: 2 }, 3, { x: 50, y: 80 });
  assert.deepEqual(result, { x: -10, y: -10, scale: 3 });
});

test('the crop view enlarges a layer scaled down to two pixels without changing normal zoom', () => {
  const view = { width: 800, height: 500 };
  const tiny = { width: 2, height: 2 };
  assert.equal(placedViewport(view, tiny).scale, 1);
  assert.deepEqual(placedViewport(view, tiny, true), { x: 272, y: 122, scale: 128 });
  const rotated = { width: 2, height: 400 };
  assert.equal(placedViewport(view, rotated, true).scale, 1);
  assert.equal(placedViewport({ width: 120, height: 100 }, tiny, true).scale < 50, true);
});
