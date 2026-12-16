import assert from 'node:assert/strict';
import test from 'node:test';
import { centerRegion, createRegion, regionPoint } from '../src/region.ts';

const size = { width: 1200, height: 800 };
const frame = { left: 14.5, top: 107.25, width: 401.25, height: 267.25 };

test('client coordinates use both displayed axes without assuming a uniform rounded preview scale', () => {
  const point = regionPoint({ x: 14.5 + frame.width / 4, y: 107.25 + frame.height * .75 }, frame, size);
  assert.deepEqual(point, { x: 300, y: 600 });
  assert.deepEqual(regionPoint({ x: 415.75, y: 374.5 }, frame, size), pointAt(1200, 800));
  assert.equal(regionPoint({ x: 20, y: 30 }, { ...frame, width: 0 }, size), undefined);
});

function pointAt(x, y) {
  return { x, y };
}

test('dragging in any direction uses half-open, integer canvas coordinates and keeps the same area', () => {
  const expected = { x: 1, y: 2, width: 51, height: 29 };
  const a = pointAt(1.4, 1.6), b = pointAt(51.8, 31.49);
  assert.deepEqual(createRegion(size, a, b), expected);
  assert.deepEqual(createRegion(size, b, a), expected);
  assert.deepEqual(createRegion(size, pointAt(b.x, a.y), pointAt(a.x, b.y)), expected);
  assert.deepEqual(createRegion(size, pointAt(a.x, b.y), pointAt(b.x, a.y)), expected);
});

test('pointer capture can leave the canvas without losing edge pixels or creating empty selections', () => {
  const outside = regionPoint(pointAt(-50, 500), frame, size);
  assert.ok(outside.x < 0 && outside.y > size.height);
  assert.deepEqual(createRegion(size, pointAt(1800, -1), outside), { x: 0, y: 0, ...size });
  assert.deepEqual(createRegion(size, pointAt(1199, 799), pointAt(1900, 1050)),
    { x: 1199, y: 799, width: 1, height: 1 });
  assert.equal(createRegion(size, pointAt(10, 10), pointAt(10.4, 200)), undefined);
  assert.equal(createRegion(size, pointAt(1300, 20), pointAt(1800, 70)), undefined);
  assert.equal(createRegion(size, pointAt(30, 4), pointAt(55, NaN)), undefined);
});

test('keyboard selection creates an integral central rectangle on large, odd and one-pixel images', () => {
  for (const bounds of [size, { width: 301, height: 231 }, { width: 1, height: 1 }]) {
    const { x, y, width, height } = centerRegion(bounds);
    assert.ok([x, y, width, height].every(Number.isInteger));
    assert.ok(x >= 0 && y >= 0 && width > 0 && height > 0);
    assert.ok(x + width <= bounds.width && y + height <= bounds.height);
    assert.ok(Math.abs(bounds.width - width - 2 * x) <= 1);
    assert.ok(Math.abs(bounds.height - height - 2 * y) <= 1);
  }
});
