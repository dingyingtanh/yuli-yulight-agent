import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import test from 'node:test';
import { modelInput, outputMask, side } from '../src/cutout/segmentation.ts';

const size = side * side;
test('bundled U²-NetP matches the weights evaluated on the five samples', () => {
  const bytes = readFileSync(new URL('../src/cutout/u2netp.onnx', import.meta.url));
  assert.equal(createHash('sha256').update(bytes).digest('hex'),
    '309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8');
});

test('normalized planes use the peak RGB value, ignore alpha and handle black input', () => {
  const pixels = new Uint8ClampedArray(size * 4);
  assert.ok(modelInput(pixels).every(Number.isFinite));
  pixels.set([100, 50, 10, 255]);
  const input = modelInput(pixels);
  assert.equal(input.length, 3 * 320 * 320);
  assert.equal(input[0], Math.fround((1 - .485) / .229));
  assert.equal(input[size], Math.fround((.5 - .456) / .224));
  assert.equal(input[2 * size], Math.fround((.1 - .406) / .225));
  assert.throws(() => modelInput(pixels.subarray(1)));
});

test('predictions preserve soft edges, empty or invalid output falls back to manual editing', () => {
  const values = new Float32Array(size).fill(2);
  assert.throws(() => outputMask(values));
  values.set([1, 2, 3]);
  assert.deepEqual([...outputMask(values).slice(0, 3)], [0, 128, 255]);
  assert.throws(() => outputMask(values.subarray(1)));
  values[42] = NaN;
  assert.throws(() => outputMask(values));
});
