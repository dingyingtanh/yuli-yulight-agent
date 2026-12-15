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
