import { Buffer } from 'node:buffer';

const side = 768;

// 只读本实验编码器输出的 JPEG 帧头。按段长跳过元数据，避免把内嵌缩略图尺寸当作原图尺寸。
function matchesFixture(jpeg) {
  if (!(jpeg instanceof Uint8Array) || jpeg.length < 4 || jpeg.length > 20 * 1024 * 1024) return false;
  const view = new DataView(jpeg.buffer, jpeg.byteOffset, jpeg.length);
  const end = jpeg.length - 2;
  if (view.getUint16(0) !== 0xffd8 || view.getUint16(end) !== 0xffd9) return false;
  let frame = false;
  for (let pos = 2; pos + 4 <= end;) {
    if (jpeg[pos++] !== 0xff) return false;
    const marker = jpeg[pos++];
    const length = view.getUint16(pos);
    if (length < 2 || pos + length > end) return false;
    if (marker === 0xc0 || marker === 0xc2) {
      if (frame || length < 11 || view.getUint16(pos + 3) !== side || view.getUint16(pos + 5) !== side) return false;
      frame = true;
    }
    if (marker === 0xda) return frame && length >= 8 && pos + length < end;
    pos += length;
  }
  return false;
}

/**
 * 按万相 2.7 交互式编辑协议离线构造单图请求，无网络、鉴权或日志操作。
 * jpeg 为实验生成的 768×768 JPEG 字节，box 为原图整数像素边界 [左, 上, 右, 下]。
 * prompt 为非空提示词，最多 5000 个码点。格式、尺寸或范围不符时抛错。
 * 返回值含完整图片，只用于授权的测试，不应写入报告。
 */
export function buildWanRequest(jpeg, box, prompt) {
  if (!matchesFixture(jpeg)) throw new Error('实验只接受 768×768 JPEG 样图');
  if (!Array.isArray(box) || box.length !== 4 || ![...box].every(Number.isInteger)
      || box[0] < 0 || box[1] < 0 || box[2] > side || box[3] > side
      || box[0] >= box[2] || box[1] >= box[3]) {
    throw new RangeError('选框必须是原图范围内的非空整数像素矩形');
  }
  if (typeof prompt !== 'string' || !prompt.trim() || [...prompt].length > 5000) {
    throw new RangeError('提示词不能为空或超过 5000 个字符');
  }
  const image = 'data:image/jpeg;base64,' + Buffer.from(jpeg).toString('base64');
  return {
    model: 'wan2.7-image',
    input: { messages: [{ role: 'user', content: [{ image }, { text: prompt }] }] },
    parameters: {
      bbox_list: [[[...box]]], size: '768*768', n: 1, watermark: false, thinking_mode: false,
    },
  };
}
