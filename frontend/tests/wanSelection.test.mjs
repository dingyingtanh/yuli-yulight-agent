import assert from 'node:assert/strict';
import test from 'node:test';
import { buildWanRequest } from '../experiments/selection/wan.mjs';

// 自制纯灰 JPEG。每个 8×8 块的直流差和交流结束符各占一个 0 位，不需要照片或外部编码库。
function grayJpeg(width = 768, height = 768) {
  const table = (id) => [id, 1, ...Array(15).fill(0), 0];
  const blocks = Math.ceil(width / 8) * Math.ceil(height / 8);
  return Uint8Array.of(
    0xff, 0xd8,
    0xff, 0xdb, 0, 67, 0, ...Array(64).fill(1),
    0xff, 0xc0, 0, 11, 8, height >> 8, height & 255, width >> 8, width & 255, 1, 1, 0x11, 0,
    0xff, 0xc4, 0, 38, ...table(0), ...table(0x10),
    0xff, 0xda, 0, 8, 1, 1, 0, 0, 63, 0,
    ...Array(Math.ceil(blocks / 4)).fill(0), 0xff, 0xd9,
  );
}

const image = grayJpeg();
const prompt = '把框内的图案换成一片叶子';
const box = [139, 250, 396, 406];

test('the offline Wan payload pairs one JPEG with one original-pixel box and one output', () => {
  const selection = [...box];
  const bytes = Buffer.concat([Buffer.alloc(13), image]).subarray(13);
  const request = buildWanRequest(bytes, selection, prompt);
  selection[0] = 0;
  assert.equal(request.model, 'wan2.7-image');
  assert.deepEqual(request.parameters, {
    bbox_list: [[box]], size: '768*768', n: 1, watermark: false, thinking_mode: false,
  });
  assert.equal(request.input.messages.length, 1);
  const [{ role, content }] = request.input.messages;
  assert.equal(role, 'user');
  assert.equal(content.length, 2);
  assert.equal(content[1].text, prompt);
  assert.ok(content[0].image === 'data:image/jpeg;base64,' + bytes.toString('base64'));
});

test('selection edges span whole pixels inside the source', () => {
  for (const valid of [[0, 0, 768, 768], [767, 767, 768, 768]]) {
    assert.deepEqual(buildWanRequest(image, valid, prompt).parameters.bbox_list, [[valid]]);
  }
  for (const invalid of [null, [], [1, 2, 3], [[box]], [-1, 0, 1, 1], [0, 0, 769, 768],
    [0, 2, 100, 2], [0, 30, 10, 12], [0, 0, 0.5, 1], [1, NaN, 2, 3], [0, 0, , 5]]) {
    assert.throws(() => buildWanRequest(image, invalid, prompt), /选框/);
  }
});

test('a missing, truncated or wrongly sized test image is refused', () => {
  for (const invalid of [null, '', new Uint8Array(), Uint8Array.of(0xff, 0xd8, 0xff, 0xd9),
    image.slice(0, -1), grayJpeg(768, 512), grayJpeg(512, 768)]) {
    assert.throws(() => buildWanRequest(invalid, box, prompt), /JPEG/);
  }
});

test('prompt limit counts Unicode code points and never silently truncates', () => {
  const limit = '🌿'.repeat(5000);
  assert.equal(buildWanRequest(image, box, limit).input.messages[0].content[1].text, limit);
  for (const invalid of [undefined, 1, '  \n', limit + '花']) {
    assert.throws(() => buildWanRequest(image, box, invalid), /提示词/);
  }
});
