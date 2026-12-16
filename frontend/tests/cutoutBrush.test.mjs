import assert from 'node:assert/strict';
import test from 'node:test';
import { brushView, paintSegment, sourcePoint } from '../src/cutoutBrush.ts';

const point = (x, y) => ({ x, y });

test('brush coordinates include fit, zoom, pan and the actual CSS canvas origin', () => {
  const frame = { width: 600, height: 400 };
  const image = { width: 1600, height: 800 };
  const fit = brushView(frame, image, 1, point(100, -400));
  assert.deepEqual(fit, { left: 0, top: 50, width: 600, height: 300, scale: 0.375 });
  const zoom = brushView(frame, image, 2, point(-200, 80));
  assert.deepEqual(zoom, { left: -450, top: -40, width: 1200, height: 600, scale: 0.75 });
  const target = sourcePoint(point(360, 216), { ...zoom, left: -400, top: 96 }, image);
  assert.equal(target.x, 760 / 0.75);
  assert.equal(target.y, 160);
});

test('pan is clamped on oversized sides and remains centered on smaller ones', () => {
  const frame = { width: 400, height: 500 };
  const image = { width: 200, height: 10 };
  assert.equal(brushView(frame, image, 3, point(9999, 9999)).left, 0);
  const other = brushView(frame, image, 3, point(-9999, -9999));
  assert.equal(other.left, -800);
  assert.equal(other.top, 220);
});

test('a tap paints a round anti-aliased dot on the draft, and repeated samples do not compound', () => {
  const source = new Uint8ClampedArray(49).fill(255);
  const draft = source.slice();
  const center = point(3.5, 3.5);
  const region = paintSegment(draft, 7, center, center, 2, 'erase');
  assert.ok(region && region.width < 7 && region.height < 7);
  assert.equal(source[24], 255);
  assert.equal(draft[24], 0);
  assert.equal(draft[25], 0);
  assert.ok(draft[26] > 0 && draft[26] < 255);
  assert.equal(draft[27], 255);
  assert.equal(paintSegment(draft, 7, center, center, 2, 'erase'), undefined);
  paintSegment(draft, 7, center, center, 2, 'restore');
  assert.equal(draft[24], 255);
});

test('sparse diagonal moves cover the full path without holes or writes beyond the brush', () => {
  const mask = new Uint8ClampedArray(100 * 100);
  const reverse = mask.slice();
  const a = point(0.5, 0.5), b = point(99.5, 99.5);
  paintSegment(mask, 100, a, b, 2, 'restore');
  paintSegment(reverse, 100, b, a, 2, 'restore');
  assert.deepEqual(mask, reverse);
  for (let i = 0; i < 100; i++) assert.equal(mask[i * 101], 255);
  assert.equal(mask[27 * 100 + 31], 0);
});

test('leaving the image during capture clips the stroke without wrapping to adjacent rows', () => {
  const mask = new Uint8ClampedArray(20);
  paintSegment(mask, 5, point(-100, 1.5), point(1.5, 1.5), 1, 'restore');
  assert.deepEqual([...mask.slice(5, 10)], [255, 255, 128, 0, 0]);
  assert.equal(mask[4], 0);
  assert.equal(paintSegment(mask, 5, point(-9, -10), point(-4, -7), 2, 'restore'), undefined);
});

test('splitting a long diagonal into local updates leaves no seams or extra edge coverage', () => {
  const mask = new Uint8ClampedArray(512 * 512);
  const whole = mask.slice();
  const start = point(0.25, 0.75);
  paintSegment(whole, 512, start, point(512.25, 512.75), 6, 'restore');
  let from = start;
  for (let i = 1; i <= 4; i++) {
    const to = point(i * 128 + start.x, i * 128 + start.y);
    const region = paintSegment(mask, 512, from, to, 6, 'restore');
    assert.ok(region && region.width <= 141 && region.height <= 141);
    from = to;
  }
  assert.deepEqual(mask, whole);
});
