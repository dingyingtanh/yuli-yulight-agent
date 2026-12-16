import test from 'node:test';
import assert from 'node:assert/strict';
import Konva from 'konva';
import { cropCorner, fitCrop, isValidCrop, moveCrop, resizeCrop } from '../src/crop.ts';

const bounds = { width: 101, height: 80 };
const rect = { x: 10, y: 20, width: 40, height: 20 };
const opposite = { nw: 'se', ne: 'sw', se: 'nw', sw: 'ne' };

test('the largest exact integer crop is centered with odd padding on the right or bottom', () => {
  assert.deepEqual(fitCrop(bounds, 'free'), { x: 0, y: 0, ...bounds });
  assert.deepEqual(fitCrop(bounds, '1:1'), { x: 10, y: 0, width: 80, height: 80 });
  assert.deepEqual(fitCrop(bounds, '3:4'), { x: 20, y: 0, width: 60, height: 80 });
  assert.deepEqual(fitCrop({ width: 22, height: 53 }, '9:16'), { x: 2, y: 10, width: 18, height: 32 });
});

test('an unavailable ratio on a tiny image never becomes a zero-size or approximate crop', () => {
  const tiny = { width: 8, height: 16 };
  const fallback = fitCrop(tiny, '9:16');
  assert.deepEqual(fallback, { x: 0, y: 0, ...tiny });
  assert.equal(isValidCrop(fallback, tiny, '9:16'), false);
  assert.equal(isValidCrop(fallback, tiny, 'free'), true);
  assert.equal(isValidCrop(fitCrop(tiny, '3:4'), tiny, '3:4'), true);
  assert.deepEqual(fitCrop({ width: 1, height: 1 }, '1:1'), { x: 0, y: 0, width: 1, height: 1 });
});

test('validation checks integer coordinates, positive size, bounds and exact ratio', () => {
  assert.equal(isValidCrop({ ...rect, x: 61, y: 60 }, bounds, 'free'), true);
  for (const change of [{ x: -1 }, { y: -1 }, { width: 0 }, { height: -1 }, { x: 62 }, { y: 61 },
    { x: 0.1 }, { y: NaN }, { width: 2.5 }, { height: Infinity }]) {
    assert.equal(isValidCrop({ ...rect, ...change }, bounds, 'free'), false);
  }
  assert.equal(isValidCrop(rect, { width: 101, height: 80.5 }, 'free'), false);
  assert.equal(isValidCrop({ ...rect, width: 34, height: 60 }, bounds, '9:16'), false);
});

test('moving rounds to source pixels and stops at each edge without changing size', () => {
  assert.deepEqual(moveCrop(rect, bounds, { x: 4.8, y: 7.2 }), { ...rect, x: 5, y: 7 });
  assert.deepEqual(moveCrop(rect, bounds, { x: -8, y: 90 }), { ...rect, x: 0, y: 60 });
  assert.deepEqual(moveCrop(rect, bounds, { x: 120, y: -1 }), { ...rect, x: 61, y: 0 });
});

test('free resize handles independent axes and cannot invert a corner', () => {
  assert.deepEqual(resizeCrop(rect, bounds, 'free', 'nw', { x: 7.4, y: 15.6 }),
    { x: 7, y: 16, width: 43, height: 24 });
  assert.deepEqual(resizeCrop(rect, bounds, 'free', 'ne', { x: -90, y: 99 }),
    { x: 10, y: 39, width: 1, height: 1 });
});

test('locked resize uses the visually closest point under nonuniform layer scaling', () => {
  const square = { ...rect, width: 20, height: 20 };
  const point = { x: 30, y: 30 };
  const drag = (sx, sy) => resizeCrop(square, bounds, '1:1', 'se', point, sx, sy);
  assert.deepEqual(drag(1, 1), { ...square, width: 15, height: 15 });
  assert.deepEqual(drag(2, 1), { ...square, width: 18, height: 18 });
  assert.deepEqual(drag(1, 2), { ...square, width: 12, height: 12 });
  assert.deepEqual(drag(0.5, 0.25), drag(2, 1));
});

test('a drag on a rotated layer resolves to original image pixels at half zoom', () => {
  const view = new Konva.Group({ x: 60, y: 45, scaleX: 0.5, scaleY: 0.5 });
  const layer = new Konva.Group({ x: 42, y: 67, rotation: 90, scaleX: 2, scaleY: 0.5 });
  const handle = new Konva.Circle({ ...cropCorner(rect, 'se'), scaleX: 1, scaleY: 4 });
  view.add(layer);
  layer.add(handle);
  const start = handle.getAbsolutePosition();
  handle.setAbsolutePosition({ x: start.x - 3, y: start.y + 5 });
  assert.deepEqual(resizeCrop(rect, bounds, 'free', 'se', handle.position(), 2, 0.5),
    { ...rect, width: 45, height: 32 });
  view.destroy();
});

test('all four handles keep the opposite corner fixed and stay in bounds under extreme drags', () => {
  for (const ratio of ['free', '1:1', '3:4', '9:16']) {
    const initial = fitCrop(bounds, ratio);
    for (const [corner, fixed] of Object.entries(opposite)) {
      for (const x of [-500, 44.67, 1000]) {
        for (const y of [-1000, 15.4, 200]) {
          const result = resizeCrop(initial, bounds, ratio, corner, { x, y }, 2, 0.5);
          assert.deepEqual(cropCorner(result, fixed), cropCorner(initial, fixed));
          assert.equal(isValidCrop(result, bounds, ratio), true);
        }
      }
    }
  }
});
