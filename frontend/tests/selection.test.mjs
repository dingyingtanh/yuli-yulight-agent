import test from 'node:test';
import assert from 'node:assert/strict';
import Konva from 'konva';
import { compositeSelection, mapSelection } from '../experiments/selection/selection.ts';

const layer = { x: 0, y: 0, rotation: 0, scaleX: 1, scaleY: 1 };
const view = { x: 0, y: 0, scale: 1 };
const size = { width: 6, height: 4 };
const rect = { x: 1, y: 1, width: 3, height: 2 };

test('screen selection maps to source pixels with pan, zoom and nonuniform layer scale', () => {
  const result = mapSelection(
    { x: 29, y: 7, width: 3, height: 8 },
    { x: 24, y: 9, scale: 2 },
    { ...layer, x: 2, y: -3, scaleX: 0.5, scaleY: 2 }, size,
  );
  assert.deepEqual(result.box, [1, 1, 4, 3]);
  assert.deepEqual(result.mask, Uint8Array.of(
    0,   0,   0,   0, 0, 0,
    0, 255, 255, 255, 0, 0,
    0, 255, 255, 255, 0, 0,
    0,   0,   0,   0, 0, 0,
  ));
});

test('selection clips to the layer and includes centers on top and left edges only', () => {
  const result = mapSelection({ x: -20, y: -2, width: 40, height: 12 }, view, layer, size);
  assert.deepEqual(result.box, [0, 0, 6, 4]);
  assert.ok(result.mask.every((v) => v === 255));
  const pixel = mapSelection({ x: 4.5, y: 1.5, width: 1, height: 1 }, view, layer, size);
  assert.deepEqual(pixel.box, [4, 1, 5, 2]);
  assert.equal(pixel.mask[10], 255);
  assert.equal(pixel.mask.filter(Boolean).length, 1);
});

test('half and full turns keep exact half-pixel boundaries despite trigonometric rounding', () => {
  for (const rotation of [180, -180, 360, -360]) {
    const edge = rotation % 360 === 0 ? 0.5 : -0.5;
    const selected = mapSelection({ x: edge, y: edge, width: 1, height: 1 }, view, { ...layer, rotation }, size);
    assert.deepEqual(selected.box, [0, 0, 1, 1]);
  }
});

test('inverse bounds and exact mask agree with forward projection through Konva at every source pixel', () => {
  const viewport = { x: -14.51, y: 3.62, scale: 1.65 };
  const source = { width: 39, height: 28 };
  const selection = { x: 3, y: 5, width: 14, height: 18 };
  for (const rotation of [0, 23, -38.25, 90, 135, 180, -270]) {
    const transform = { ...layer, x: 13.2, y: 4.56, scaleX: 0.51, scaleY: 1.28, rotation };
    const group = new Konva.Group({ x: viewport.x, y: viewport.y, scaleX: viewport.scale, scaleY: viewport.scale });
    const image = new Konva.Rect({ ...source, ...transform });
    group.add(image);
    const matrix = image.getAbsoluteTransform();
    const { box, mask } = mapSelection(selection, viewport, transform, source);
    const xs = [], ys = [];
    for (let y = 0; y < source.height; y++) {
      for (let x = 0; x < source.width; x++) {
        const p = matrix.point({ x: x + 0.5, y: y + 0.5 });
        const hit = p.x >= 3 && p.y >= 5 && p.x < 17 && p.y < 23;
        assert.equal(mask[y * source.width + x], hit ? 255 : 0);
        if (hit) { xs.push(x); ys.push(y); }
      }
    }
    assert.deepEqual(box, [Math.min(...xs), Math.min(...ys), Math.max(...xs) + 1, Math.max(...ys) + 1]);
    group.destroy();
  }
});

test('rotated selection keeps pixels inside the bounding box but outside the mask byte-for-byte', () => {
  const { box, mask } = mapSelection({ x: 2, y: 2, width: 4, height: 4 }, view,
    { ...layer, rotation: 45, x: 4 }, { width: 8, height: 8 });
  const original = Uint8ClampedArray.from({ length: 8 * 8 * 4 }, (_, i) => i % 4 === 3 ? 0 : i % 90);
  const candidate = new Uint8ClampedArray(original.length).fill(234);
  const saved = original.slice();
  const result = compositeSelection(original, candidate, mask);
  assert.deepEqual(original, saved);
  assert.ok(candidate.every((value) => value === 234));
  assert.notEqual(result, original);
  assert.notEqual(result, candidate);
  const [x1, y1, x2, y2] = box;
  assert.ok(mask.filter(Boolean).length < (x2 - x1) * (y2 - y1));
  for (let i = 0; i < result.length; i++) {
    assert.equal(result[i], mask[Math.floor(i / 4)] ? candidate[i] : saved[i]);
  }
});

test('invalid dimensions, non-invertible transforms and empty selections cannot reach a provider', () => {
  for (const invalid of [{ width: 0 }, { height: NaN }, { x: 6 }, { x: 0, width: 0.49 }]) {
    assert.throws(() => mapSelection({ ...rect, ...invalid }, view, layer, size), RangeError);
  }
  for (const invalid of [{ scale: 0 }, { scale: -1 }, { x: Infinity }]) {
    assert.throws(() => mapSelection(rect, { ...view, ...invalid }, layer, size), RangeError);
  }
  for (const invalid of [{ scaleX: 0 }, { scaleY: -1 }, { rotation: NaN }, { x: Infinity }]) {
    assert.throws(() => mapSelection(rect, view, { ...layer, ...invalid }, size), RangeError);
  }
  for (const invalid of [{ width: 0 }, { width: 8193 }, { height: 5.5 }, { width: 4096, height: 4096 }]) {
    assert.throws(() => mapSelection(rect, view, layer, { ...size, ...invalid }), RangeError);
  }
});

test('composite rejects missing pixels and ambiguous non-binary masks', () => {
  const rgba = new Uint8ClampedArray(8);
  assert.throws(() => compositeSelection(rgba, rgba.subarray(4), Uint8Array.of(255, 0)), RangeError);
  assert.throws(() => compositeSelection(rgba, rgba, Uint8Array.of(255)), RangeError);
  assert.throws(() => compositeSelection(rgba, rgba, Uint8Array.of(255, 64)), RangeError);
  assert.throws(() => compositeSelection(new Uint8ClampedArray(), new Uint8ClampedArray(), new Uint8Array()), RangeError);
});
