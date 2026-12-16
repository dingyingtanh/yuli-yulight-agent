import test from 'node:test';
import assert from 'node:assert/strict';
import Konva from 'konva';
import { geometry, layerCenter, layerMatrix, scaleAboutCenter, snapCenter, hasChanged } from '../src/geometry.ts';

const legacy = { id: 'base', x: 20, y: 30, rotation: 0, visible: true };
const bounds = { width: 120, height: 60 };
const canvas = { width: 200, height: 140 };

test('legacy layers keep their original size, rotation and visibility', () => {
  assert.deepEqual(geometry(legacy), { x: 20, y: 30, rotation: 0, scaleX: 1, scaleY: 1 });
  assert.equal(hasChanged(geometry(legacy), { ...geometry(legacy), rotation: -360 }), false);
  assert.equal(hasChanged(geometry(legacy), { ...geometry(legacy), x: 21 }), true);
});

test('thumbnail and export matrices match Konva for rotated layers with fractional origins', () => {
  for (const rotation of [0, 90, -135, 43.28]) {
    const layer = { x: 635.75, y: -32.125, scaleX: 0.5, scaleY: 0.75, rotation };
    const image = new Konva.Rect({ ...layer, ...bounds });
    const expected = image.getTransform().getMatrix();
    const actual = layerMatrix(layer);
    assert.equal(actual.length, 6);
    actual.forEach((n, i) => assert.ok(Math.abs(n - expected[i]) < 1e-12));
    image.destroy();
  }
});

test('nonuniform scaling on an already rotated layer keeps its center fixed', () => {
  const layer = { ...geometry(legacy), rotation: 90, scaleY: 2 };
  const center = layerCenter(layer, bounds);
  assert.ok(Math.abs(center.x + 40) < 1e-9);
  assert.ok(Math.abs(center.y - 90) < 1e-9);
  const result = scaleAboutCenter(layer, bounds, 2, 0.5);
  const after = layerCenter(result, bounds);
  assert.ok(Math.abs(after.x - center.x) < 1e-9 && Math.abs(after.y - center.y) < 1e-9);
  assert.equal(result.rotation, 90);
});

test('center guides snap each axis independently at a constant screen distance', () => {
  const layer = { ...geometry(legacy), x: 45, y: 30 };
  assert.deepEqual(snapCenter(layer, bounds, canvas, 1), { x: 40, y: 30, vertical: true, horizontal: false });
  assert.deepEqual(snapCenter(layer, bounds, canvas, 0.5), { x: 40, y: 40, vertical: true, horizontal: true });
  assert.deepEqual(snapCenter(layer, bounds, canvas, 2), { x: 45, y: 30, vertical: false, horizontal: false });
  const rotated = { ...layer, x: 159, y: 10, rotation: 90, scaleY: 2 };
  assert.ok(Math.abs(snapCenter(rotated, bounds, canvas, 1).x - 160) < 1e-8);
});
