import assert from 'node:assert/strict';
import test from 'node:test';
import { encodeCanvas, exportName, exportSizeError, fileSize, resized, supportedFormats } from '../src/imageExport.ts';

const source = { width: 1200, height: 800 };

test('locked dimensions always use the original aspect ratio, including after rounded inputs', () => {
  const small = resized(source, source, 'width', 101, true);
  assert.deepEqual(small, { width: 101, height: 67 });
  assert.deepEqual(resized(source, small, 'height', 400, true), { width: 600, height: 400 });
  assert.deepEqual(resized(source, small, 'width', 300, false), { width: 300, height: 67 });
  const narrow = { width: 1, height: 500 };
  assert.deepEqual(resized(narrow, narrow, 'height', 1, true), { width: 1, height: 1 });
});

test('invalid dimensions and excessive pixel counts are rejected before rendering', () => {
  for (const value of [0, -2, NaN, Infinity, 123.45, 8193]) {
    assert.ok(exportSizeError({ width: value, height: 1 }));
    assert.ok(exportSizeError({ width: 1, height: value }));
  }
  assert.ok(exportSizeError({ width: 4001, height: 4000 }));
  assert.equal(exportSizeError({ width: 4000, height: 4000 }), undefined);
  assert.equal(exportSizeError({ width: 8192, height: 1 }), undefined);
});

test('file extensions match the chosen format and titles remain safe filenames', () => {
  assert.equal(exportName('生成图 10:30 / 2', 'PNG'), '生成图 10_30 _ 2.png');
  assert.equal(exportName('a?b', 'JPEG'), 'a_b.jpg');
  assert.equal(exportName('海报', 'WebP'), '海报.webp');
  assert.equal(fileSize(583), '583 B');
  assert.equal(fileSize(1536), '1.5 KB');
  assert.equal(fileSize(2097152), '2.0 MB');
});

test('PNG ignores quality while JPEG and WebP map the slider to a fraction', async () => {
  for (const [format, mime] of [['PNG', 'image/png'], ['JPEG', 'image/jpeg'], ['WebP', 'image/webp']]) {
    const canvas = { toBlob(done, type, quality) {
      assert.equal(type, mime);
      assert.equal(quality, format === 'PNG' ? undefined : 0.73);
      done(new Blob(['encoded'], { type }));
    } };
    const result = await encodeCanvas(canvas, format, 73);
    assert.equal(result.type, mime);
    assert.equal(result.size, 7);
  }
});

test('browser fallback to PNG, missing and empty blobs cannot become downloads', async () => {
  for (const result of [null, new Blob([], { type: 'image/webp' }), new Blob(['png'], { type: 'image/png' })]) {
    await assert.rejects(encodeCanvas({ toBlob: (done) => done(result) }, 'WebP', 90), /WebP/);
  }
});

test('format detection handles both a silent PNG fallback and a throwing encoder', async () => {
  const original = globalThis.document;
  const sample = { toBlob(done, mime) {
    if (mime === 'image/jpeg') throw new Error('unsupported');
    done(new Blob(['png'], { type: 'image/png' }));
  } };
  try {
    globalThis.document = { createElement: () => sample };
    assert.deepEqual(await supportedFormats(), ['PNG']);
  } finally {
    if (original) globalThis.document = original;
    else delete globalThis.document;
  }
});
