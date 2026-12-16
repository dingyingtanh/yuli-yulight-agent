import { createCanvas, loadImage } from '@napi-rs/canvas';
import { readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { pixels, prepare, raster, root, samples, size } from './samples.mjs';

const dir = join(root, 'results');
const report = JSON.parse(readFileSync(join(dir, 'report.json'), 'utf8'));
const green = '#d2f184', white = '#edf0e9', gray = '#b1bbaf', dark = '#171a18';
const crops = [[70, 215, 164], [271, 254, 217], [295, 46, 178], [137, 60, 175], [137, 138, 177]];
const targets = ['蓝宝石耳坠', '银色瓶盖', '蓝色表针', '橙子插画', '紫色镜片'];
const percent = n => (100 * n).toFixed(2) + '%';

function sheet(title, subtitle, headings) {
  const ctx = createCanvas(1280, 1140).getContext('2d');
  const text = (value, x, y, fontSize = 18, color = white, weight = 400) => {
    ctx.font = weight + ' ' + fontSize + 'px "Microsoft YaHei", sans-serif';
    ctx.fillStyle = color;
    ctx.fillText(value, x, y);
  };
  ctx.fillStyle = dark;
  ctx.fillRect(0, 0, 1280, 1140);
  text(title, 32, 52, 32, white, 700);
  text('YULIGHT    /    08', 1062, 49, 18, green, 700);
  text(subtitle, 33, 90, 17, gray);
  headings.forEach((value, i) => text(value, [32, 213, 414, 615, 816, 1018][i], 138, 17, gray));
  return { ctx, text };
}

function row(sheet, i, name, subtitle) {
  const y = 163 + i * 194;
  const { ctx, text } = sheet;
  ctx.fillStyle = '#363d37';
  ctx.fillRect(32, y - 9, 1216, 1);
  text('0' + (i + 1), 32, y + 47, 17, green, 600);
  text(name, 32, y + 89, 23, white, 700);
  text(subtitle, 32, y + 124, 18, gray);
  return {
    photo(column, image, [left, top, side] = [0, 0, size]) {
      const x = 213 + column * 201;
      ctx.fillStyle = '#284b63';
      ctx.fillRect(x, y, 176, 176);
      ctx.drawImage(image, left, top, side, side, x, y, 176, 176);
    },
    detail(lines) {
      lines.forEach((line, j) => text(line, 1018, y + 47 + j * 33, 18, j ? white : green));
    },
  };
}

// 红色表示超出选区且任一通道差异至少 16，青色表示实际选区，灰色用于定位。
function changes(source, result, mask) {
  const canvas = createCanvas(size, size);
  canvas.getContext('2d').drawImage(result, 0, 0);
  const a = pixels(source), b = pixels(canvas);
  for (let i = 0; i < mask.length; i++) {
    const j = i * 4;
    let delta = 0;
    for (let k = j; k < j + 4; k++) delta = Math.max(delta, Math.abs(a[k] - b[k]));
    const v = Math.round(20 + 0.3 * a[j + 1]);
    a.set(mask[i] ? [55, 195, 172] : delta >= 16 ? [255, 89, 61] : [v, v, v], j);
  }
  return raster(a);
}

const local = sheet('主体分离   /   换底检查', 'U²-NetP   ·   768 × 768 原图在本地处理，深蓝底用于检查残留、断边与透明度。局部对照采用同一裁切位置。',
  ['测试场景', '输入图', '分离后换底', '局部 · 原始主体', '局部 · 分离结果', '蒙版测量']);
const wan = sheet('框选编辑   /   框外像素核验', '万相 2.7   ·   变化图中青色为选区，红色为选区外任一通道相差至少 16 级的像素。右栏按任一通道变化即计数。',
  ['编辑目标', '原图局部', '万相返回局部', '蒙版合成局部', '变化图 · 合成前', '选区外变化像素']);
const hasCloud = report.cases.every(item => item.wan?.strict);
for (const [i, sample] of samples.entries()) {
  const { original, truth, mask, box } = prepare(sample);
  const { id, name, segmentation: m, wan: w } = report.cases[i];
  const read = key => loadImage(readFileSync(join(dir, id + '-' + key + '.png')));
  const cutout = await read('cutout');
  const a = row(local, i, name, i === 4 ? '变换前的素材' : '独立透明层作真值');
  a.photo(0, original);
  a.photo(1, cutout);
  a.photo(2, truth, crops[i]);
  a.photo(3, cutout, crops[i]);
  a.detail(['软 IoU    ' + percent(m.iou), '主体保留    ' + percent(m.retained), '边缘误差    ' + percent(m.edgeError), '单张    ' + m.medianMs + ' ms']);
  if (!hasCloud) continue;
  const b = row(wan, i, targets[i], name);
  const [x, y, right, bottom] = box;
  const length = Math.max(right - x, bottom - y) + 92;
  const focus = [(x + right - length) / 2, (y + bottom - length) / 2, length];
  const raw = await read('raw');
  b.photo(0, original, focus);
  b.photo(1, raw, focus);
  b.photo(2, await read('strict'), focus);
  b.photo(3, changes(original, raw, mask));
  b.detail(['合成后    ' + w.strict.changedOutside + ' px', '合成前    ' + w.raw.changedOutside + ' px', '占选区外    ' + percent(w.raw.changedOutside / w.raw.outside), '单张    ' + (w.elapsedMs / 1000).toFixed(2) + ' s']);
}
writeFileSync(join(dir, 'segmentation.jpg'), local.ctx.canvas.toBuffer('image/jpeg', 94));
if (hasCloud) writeFileSync(join(dir, 'selection.jpg'), wan.ctx.canvas.toBuffer('image/jpeg', 94));
