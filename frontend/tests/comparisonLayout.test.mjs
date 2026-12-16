import test from 'node:test';
import assert from 'node:assert/strict';
import { comparisonLayout, fitPreview } from '../src/comparisonLayout.ts';

const landscape = { width: 768, height: 384 };
const portrait = { width: 256, height: 768 };

test('timeline previews and thumbnails fit the available side without dropping a thin dimension', () => {
  assert.deepEqual(fitPreview({ width: 2000, height: 1000 }, 768), landscape);
  assert.deepEqual(fitPreview({ width: 10, height: 30 }, 768), portrait);
  assert.deepEqual(fitPreview({ width: 1, height: 8192 }, 80), { width: 1, height: 80 });
});

test('each version uses its entire frame when viewed alone', () => {
  assert.deepEqual(comparisonLayout(landscape, portrait, 0), {
    ...portrait, left: undefined, right: { sourceX: 0, x: 0, y: 0, ...portrait },
  });
  assert.deepEqual(comparisonLayout(landscape, portrait, 100), {
    ...landscape, left: { sourceX: 0, x: 0, y: 0, ...landscape }, right: undefined,
  });
});

test('a crop that changes aspect ratio centers both previews and leaves transparent margins', () => {
  assert.deepEqual(comparisonLayout(landscape, portrait, 50), {
    width: 768, height: 768,
    left: { sourceX: 0, x: 0, y: 192, width: 384, height: 384 },
    right: { sourceX: 128, x: 384, y: 0, width: 128, height: 768 },
  });
  assert.equal(comparisonLayout(landscape, portrait, 90).right, undefined);
  assert.equal(comparisonLayout(portrait, landscape, 10).left, undefined);
});

test('equal-sized plan previews meet on the same pixel boundary at every divider position', () => {
  const frame = { width: 563, height: 411 };
  for (let split = 1; split < 100; split++) {
    const { left, right } = comparisonLayout(frame, frame, split);
    assert.equal(left.x + left.width, right.x);
    assert.equal(left.width + right.width, frame.width);
    assert.equal(right.sourceX, right.x);
    assert.equal(right.x, Math.round(frame.width * split / 100));
  }
});
