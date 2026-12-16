import test from 'node:test';
import assert from 'node:assert/strict';
import { registerHooks } from 'node:module';
import { geometry, layerCenter } from '../src/geometry.ts';

// 源码由 Vite 解析无扩展名的导入。Node 直接运行时仅为这两个本地纯函数模块补齐扩展名。
const hooks = registerHooks({
  resolve(id, context, next) {
    return next(id === './geometry' || id === './crop' ? id + '.ts' : id, context);
  },
});
const { previewSize, previewLayers, adjustPixels } = await import('../src/previewLayers.ts');
hooks.deregister();

const base = { id: 'original', assetId: 'image', name: '原图', x: 30, y: 20, rotation: 0, visible: true };
const bounds = new Map([['image', { width: 640, height: 400 }]]);
const step = (toolId, params = {}, layerId = base.id) => ({ toolId, params, layerId });

test('the preview only downsizes and keeps at least one pixel on either axis', () => {
  assert.deepEqual(previewSize({ width: 640, height: 400 }), { width: 640, height: 400 });
  assert.deepEqual(previewSize({ width: 3200, height: 4800 }), { width: 512, height: 768 });
  assert.deepEqual(previewSize({ width: 8192, height: 1 }), { width: 768, height: 1 });
});

test('successive crops move the transformed origin but keep source pixels relative to the last crop', () => {
  const layer = { ...base, rotation: 90, scaleX: 2, scaleY: 0.5, opacity: 0.75 };
  const crops = [
    step('crop', { x: 20, y: 30, width: 220, height: 100 }),
    step('crop', { x: 10, y: 4, width: 200, height: 80 }),
  ];
  const [cropped] = previewLayers([layer], bounds, crops);
  assert.deepEqual(cropped.crop, { x: 30, y: 34, width: 200, height: 80 });
  assert.ok(Math.abs(cropped.x - 13) < 1e-10 && Math.abs(cropped.y - 80) < 1e-10);
  assert.equal(cropped.opacity, 0.75);
  const [rotated] = previewLayers([layer], bounds, [...crops, step('rotate', { degrees: -60 })]);
  assert.equal(rotated.rotation, 30);
  const before = layerCenter(geometry(cropped), cropped.crop);
  const after = layerCenter(geometry(rotated), rotated.crop);
  assert.ok(Math.abs(before.x - after.x) < 1e-10 && Math.abs(before.y - after.y) < 1e-10);
  assert.equal(layer.rotation, 90);
  const [mixed] = previewLayers([base], bounds, [
    step('transform', { x: 0, y: 0, scaleX: 2, scaleY: 0.5, rotation: 90 }),
    step('move', { x: 30, y: 20 }), ...crops,
  ]);
  assert.deepEqual(geometry(mixed), geometry(cropped));
});

test('an invalid follow-up crop reports its step and available source bounds', () => {
  assert.throws(() => previewLayers([base], bounds, [
    step('crop', { x: 0, y: 0, width: 300, height: 240 }),
    step('crop', { x: 10, y: 0, width: 291, height: 240 }),
  ]), /第 2 步.*300 × 240/);
});

test('copies preserve intermediate adjustments and shared source images stay independent', () => {
  const second = { ...base, id: 'second' };
  const [copy, original, other] = previewLayers([base, second], bounds, [
    step('adjust', { brightness: 15 }), step('duplicate'), step('adjust', { saturation: -100 }),
    step('crop', { x: 0, y: 0, width: 20, height: 20 }), step('opacity', { opacity: 0.6 }),
    step('visibility', { visible: false }, second.id), step('reorder', { index: 1 }),
  ]);
  assert.notEqual(copy.id, original.id);
  assert.equal(copy.adjustments.length, 1);
  assert.equal(copy.crop.width, 640);
  assert.equal(original.crop.width, 20);
  assert.equal(original.adjustments.length, 2);
  assert.equal(original.opacity, 0.6);
  assert.equal(other.visible, false);
  assert.equal(other.adjustments.length, 0);
  assert.equal(second.visible, true);
});

test('preview rejects locked, missing, removed and unsupported targets, and out-of-range positions', () => {
  assert.throws(() => previewLayers([{ ...base, locked: true }], bounds, [step('rotate', { degrees: 30 })]), /第 1 步.*锁定/);
  assert.throws(() => previewLayers([base], bounds, [step('move', { x: 1, y: 1 }, 'missing')]), /第 1 步.*图层/);
  assert.throws(() => previewLayers([base, { ...base, id: 'second' }], bounds, [
    step('remove'), step('adjust', { brightness: 8 }),
  ]), /第 2 步.*图层/);
  assert.throws(() => previewLayers([base], bounds, [step('cropCanvas')]), /第 1 步.*不支持/);
  assert.throws(() => previewLayers([{ ...base, x: 2000000 }], bounds, [step('rotate', { degrees: 180 })]), /第 1 步.*坐标/);
});

test('local color adjustment follows RasterEditor channel rounding, clipping and alpha preservation', () => {
  const pixels = new Uint8ClampedArray([40, 80, 120, 128, 250, 250, 250, 255]);
  adjustPixels(pixels, { brightness: 8 });
  assert.deepEqual([...pixels], [60, 100, 140, 128, 255, 255, 255, 255]);
  adjustPixels(pixels, { brightness: -10, saturation: -100 });
  // As in RasterEditor, the double-precision luma of white is 254.99999999999997.
  assert.deepEqual([...pixels], [69, 69, 69, 128, 229, 229, 229, 255]);
});
