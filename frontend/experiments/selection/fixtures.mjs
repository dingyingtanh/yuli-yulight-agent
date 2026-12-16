// 原创合成样图。主体在空白透明画布上独立绘制，保留抗锯齿、发丝和透光区域的真实 alpha。
const size = 768;
const turn = 2 * Math.PI;

function gradient(ctx, x, y, endX, endY, ...colors) {
  const paint = ctx.createLinearGradient(x, y, endX, endY);
  colors.forEach((color, index) => paint.addColorStop(index / (colors.length - 1), color));
  return paint;
}

function fill(ctx, paint, thickness) {
  if (thickness) {
    ctx.strokeStyle = paint;
    ctx.lineWidth = thickness;
    ctx.stroke();
  } else {
    ctx.fillStyle = paint;
    ctx.fill();
  }
}

function rect(ctx, paint, x, y, w, h, radius = 0, thickness = 0) {
  ctx.beginPath();
  ctx.roundRect(x, y, w, h, radius);
  fill(ctx, paint, thickness);
}

function ellipse(ctx, paint, x, y, rx, ry = rx, thickness = 0, angle = 0) {
  ctx.beginPath();
  ctx.ellipse(x, y, rx, ry, angle, 0, turn);
  fill(ctx, paint, thickness);
}

// 各段按参数个数分别绘制线段、二次曲线或三次曲线。
function path(ctx, paint, thickness, start, ...segments) {
  ctx.beginPath();
  ctx.moveTo(...start);
  for (const points of segments) {
    if (points.length === 2) ctx.lineTo(...points);
    else if (points.length === 4) ctx.quadraticCurveTo(...points);
    else ctx.bezierCurveTo(...points);
  }
  fill(ctx, paint, thickness);
}

function text(ctx, paint, value, x, y, px, width, weight = 700) {
  ctx.fillStyle = paint;
  ctx.font = `${weight} ${px}px Arial, sans-serif`;
  ctx.textAlign = 'center';
  ctx.fillText(value, x, y, width);
}

function studio(top, bottom) {
  return (ctx) => rect(ctx, gradient(ctx, 0, 0, size, size, top, bottom), 0, 0, size, size);
}

function portrait(ctx) {
  const hair = '#352236';
  const gold = gradient(ctx, 224, 395, 294, 450, '#bd702d', '#ffed96', '#ca7833', '#fff0af');
  const skin = gradient(ctx, 265, 300, 565, 256, '#a64b43', '#ee986e', '#ffc389');
  // 轮廓外的细发保留不同线宽和透明度，供局部放大检查。
  for (let i = 0; i < 24; i++) {
    const y = 154 + i * 12;
    path(ctx, i % 3 ? '#51263fc4' : '#a4433077', 0.65 + (i % 4) * 0.5,
      [236, y], [109 + i * 4, y + 4, 154, y + 185, 45 + i * 4, y + 143 + 58 * Math.cos(i)]);
  }
  for (let i = 0; i < 11; i++) {
    path(ctx, '#402138b0', 0.8 + i % 2, [184, 219], [208, 21 - i * 3, 480, i * 4, 558 + 5 * i, 208]);
  }
  path(ctx, gradient(ctx, 228, 75, 340, 621, '#873d37', hair, '#211e36'), 0,
    [72, 573], [195, 447, 92, 222, 226, 119], [408, -29, 593, 111, 589, 261],
    [581, 412, 635, 483, 670, 562], [554, 644, 237, 684, 72, 573]);
  path(ctx, gradient(ctx, 373, 436, 373, 600, '#7e3841', '#ef9967'), 0,
    [282, 390], [313, 550, 293, 554, 219, 581], [410, 698], [504, 574], [438, 566, 427, 525, 448, 443]);
  path(ctx, skin, 0, [269, 287], [262, 99, 564, 76, 556, 282],
    [566, 372, 503, 509, 425, 510], [349, 501, 266, 423, 269, 287]);
  path(ctx, '#713442', 0, [291, 359], [315, 281, 319, 205, 453, 167],
    [477, 219, 520, 260, 559, 260], [520, 88, 277, 40, 251, 312]);
  path(ctx, hair, 0, [267, 340], [313, 272, 250, 196, 449, 148],
    [471, 210, 513, 233, 575, 256], [536, 52, 252, 51, 212, 245]);
  for (let i = 0; i < 10; i++) {
    path(ctx, '#ef996742', i % 3 + 1, [111 + 9 * i, 529],
      [237 + 12 * i, 451, 78 + 17 * i, 93 + i * 8, 406, 96 + i * 4]);
  }
  ellipse(ctx, '#e78765', 267, 343, 32, 44, 0, -0.38);
  path(ctx, '#9b4646', 5, [248, 338], [251, 311, 279, 343, 273, 356]);
  for (const [x, y, w] of [[374, 299, 33], [507, 292, 24]]) {
    path(ctx, '#fff1da', 0, [x - w, y], [x, y - 23, x + w, y], [x, y + 18, x - w, y]);
    ellipse(ctx, hair, x + 4, y - 1, 10);
    ellipse(ctx, '#fff5d4', x + 7, y - 5, 3);
    path(ctx, hair, 5, [x - w - 5, y - 4], [x - w, y + 2], [x, y - 26, x + w, y]);
    path(ctx, hair, 8, [x - w, y - 26], [x, y - 42, x + w, y - 29]);
  }
  path(ctx, '#b45744', 4, [462, 294], [465, 333, 491, 355, 478, 361], [458, 369]);
  ellipse(ctx, '#ffe4ad', 469, 347, 5, 3);
  path(ctx, '#ad3747', 0, [397, 407], [431, 412, 436, 388, 452, 401], [465, 392, 484, 404],
    [469, 437, 425, 437, 397, 407]);
  path(ctx, '#6b2c40', 2, [399, 406], [439, 421, 482, 404]);
  ellipse(ctx, gold, 266, 386, 10);
  ellipse(ctx, gold, 264, 426, 28, 37, 8);
  path(ctx, gradient(ctx, 140, 561, 617, 758, '#48b7a5', '#146767', '#104458'), 0,
    [34, 768], [63, 584, 165, 607, 275, 552], [380, 628, 462, 550], [625, 590, 674, 662, 698, 768]);
  path(ctx, '#f7cb80', 6, [251, 565], [381, 652, 487, 562]);
}

function glassBackground(ctx) {
  studio('#fff4d6', '#e2b184')(ctx);
  for (let i = 0; i < 7; i++) {
    path(ctx, '#965a332c', 44, [i * 145, 0], [i * 145 - 320, 768]);
  }
  rect(ctx, gradient(ctx, 0, 460, 0, 768, '#c18c63', '#ffdeb0'), 0, 460, 768, 308);
  for (let i = 0; i < 12; i++) ellipse(ctx, '#7d452e0c', 429, 657, 201 + 9 * i, 13 + i * 3);
}

function perfume(ctx) {
  const highlight = '#ffffffb3';
  const rim = gradient(ctx, 186, 0, 582, 0, '#0a565885', '#eeffffe6', '#d1ffff29', '#16565d77', '#faffffcd');
  rect(ctx, rim, 333, 157, 102, 91, 10);
  rect(ctx, gradient(ctx, 0, 228, 0, 665, '#f8ffff3d', '#56c4bb39', '#07697075'), 179, 218, 410, 452, 61);
  rect(ctx, rim, 179, 218, 410, 452, 61, 9);
  rect(ctx, '#0648508f', 202, 242, 364, 394, 41, 3);
  path(ctx, gradient(ctx, 0, 332, 0, 625, '#15c6b22b', '#008b8e75'), 0,
    [210, 332], [558, 332], [558, 591], [558, 626, 523, 626], [245, 626], [210, 626, 210, 591]);
  ellipse(ctx, '#c3ffff80', 384, 332, 174, 6);
  path(ctx, '#21595f70', 5, [374, 189], [379, 527, 315, 620]);
  path(ctx, highlight, 8, [203, 462], [203, 290], [203, 239, 248, 239], [318, 239]);
  path(ctx, '#ffffff68', 14, [221, 532], [221, 304]);
  rect(ctx, highlight, 568, 292, 6, 301, 3);
  ellipse(ctx, '#d4ffff9a', 383, 646, 166, 9);
  const brass = gradient(ctx, 310, 50, 459, 50, '#704026', '#e8b163', '#ffe6a5', '#d19340', '#815125', '#f5c975');
  rect(ctx, brass, 309, 86, 150, 96, 9);
  ellipse(ctx, '#f7d99b', 384, 87, 74, 8);
  rect(ctx, brass, 324, 186, 120, 24, 4);
  text(ctx, '#174546', 'M I S T', 384, 459, 52, 238);
  text(ctx, '#174546', 'EAU DE PARFUM', 384, 495, 16, 207);
}

function desk(ctx) {
  studio('#fff8d7', '#609391')(ctx);
  for (const x of [58, 281, 638]) rect(ctx, '#faf7db', x, 0, 26, 516);
  rect(ctx, '#fffce6', 0, 169, 768, 28);
  for (let i = 0; i < 40; i++) ellipse(ctx, '#fff7cc44', (i * 233) % 768, (i * 71) % 470, 13 + (i % 6) * 5);
  for (let i = 0; i < 7; i++) {
    const x = i * 131 - 35;
    const y = i * 43 % 167;
    path(ctx, '#3c614a', 6, [x, 573], [x - 128, 334, x + 48, y]);
    for (let j = 0; j < 10; j++) {
      const side = j % 2 ? 1 : -1;
      const cx = x + side * 44 - 25 * Math.sin(j);
      const cy = y + 40 * j;
      ellipse(ctx, ['#57935c', '#397558', '#7fa867', '#224e43'][(i + j) % 4], cx, cy, 76, 23, 0, side * -0.64);
      path(ctx, '#e6ffa630', 2, [cx - 58, cy + 43 * side], [cx + 52, cy - 39 * side]);
    }
  }
  rect(ctx, gradient(ctx, 0, 521, 0, 768, '#956747', '#f3c08b'), 0, 521, 768, 247);
  for (let i = 0; i < 29; i++) path(ctx, '#60351c30', 1 + i % 4, [0, 522 + i * 8], [768, 535 + i * 8]);
  for (let i = 0; i < 4; i++) {
    const x = 566 + (i % 2) * 37;
    rect(ctx, ['#744735', '#fdd16c', '#245371', '#e8d495'][i], x, 533 - i * 48, 220, 48, 6);
    rect(ctx, '#faefce', x + 10, 541 - i * 48, 220, 30, 6);
    rect(ctx, '#b59569', x + 22, 556 - i * 48, 205, 2);
  }
  ellipse(ctx, '#47242066', 391, 663, 224, 28);
}

function clock(ctx) {
  const ink = '#282437';
  const red = gradient(ctx, 170, 119, 516, 630, '#ff9b54', '#e63927', '#881c24');
  for (const sign of [-1, 1]) {
    path(ctx, ink, 25, [384 + sign * 113, 546], [384 + sign * 160, 657]);
    path(ctx, ink, 19, [384 + sign * 68, 273], [384 + sign * 154, 139]);
    const x = 384 + sign * 162;
    ellipse(ctx, red, x, 176, 108, 68, 0, 0.63 * sign);
    ellipse(ctx, '#ffbd83', x - 22, 145, 39, 8, 0, 0.63 * sign);
  }
  rect(ctx, ink, 371, 105, 26, 89);
  rect(ctx, ink, 326, 90, 116, 30, 15);
  ellipse(ctx, red, 384, 393, 231);
  ellipse(ctx, '#ff9962', 384, 391, 212, 212, 5);
  ellipse(ctx, '#751d24', 384, 393, 195);
  ellipse(ctx, gradient(ctx, 384, 207, 384, 577, '#d9c7a2', '#fffcdf', '#fff1bc'), 384, 395, 186);
  for (let i = 0; i < 60; i++) {
    const dx = Math.sin(i * turn / 60);
    const dy = -Math.cos(i * turn / 60);
    const r = i % 5 ? 165 : 151;
    path(ctx, ink, i % 5 ? 2 : 8, [384 + r * dx, 395 + r * dy], [384 + 173 * dx, 395 + 173 * dy]);
    if (i % 15 === 0) text(ctx, ink, String(i / 5 || 12), 384 + 126 * dx, 408 + 126 * dy, 37, 54);
  }
  path(ctx, ink, 17, [309, 335], [384, 395], [468, 312]);
  ellipse(ctx, '#ee452b', 384, 395, 16);
  ellipse(ctx, '#fff5ce', 384, 395, 6);
}

function tea(ctx) {
  path(ctx, gradient(ctx, 526, 0, 624, 0, '#0e5644', '#063b35'), 0,
    [538, 145], [622, 92], [622, 600], [538, 666]);
  path(ctx, '#87b061', 0, [170, 145], [254, 92], [622, 92], [538, 145]);
  path(ctx, '#e0eb9b', 2, [213, 118], [579, 118]);
  rect(ctx, gradient(ctx, 170, 145, 538, 666, '#438b4e', '#105547'), 170, 145, 368, 521);
  rect(ctx, '#f9efd2', 200, 187, 309, 395);
  rect(ctx, '#ad8945', 209, 196, 291, 377, 0, 2);
  text(ctx, '#315c3b', 'ORGANIC  /  03', 354, 233, 18, 228);
  text(ctx, '#174b3b', 'VERDE', 354, 307, 70, 271, 900);
  path(ctx, '#568c4a', 0, [347, 463], [257, 442, 271, 366], [357, 365, 347, 463]);
  path(ctx, '#1a5e44', 0, [351, 470], [336, 360, 451, 348], [466, 456, 351, 470]);
  path(ctx, '#f2cb69', 5, [297, 398], [352, 467], [424, 379]);
  text(ctx, '#174b3b', 'MATCHA', 354, 532, 33, 240);
  text(ctx, '#f8edc6', 'POWDERED GREEN TEA     100 g', 354, 632, 17, 310);
  for (let i = 0; i < 15; i++) {
    const x = 552 + 4 * i;
    path(ctx, '#f5e7bf', 1 + i % 3, [x, 546 - i * 3], [x, 602 - i * 3]);
  }
}

function camera(ctx) {
  const dark = '#121627';
  const steel = gradient(ctx, 200, 200, 551, 562, '#b9d5e6', '#395175', '#7898ac', '#233349');
  rect(ctx, dark, 165, 176, 110, 57, 15);
  rect(ctx, steel, 178, 168, 84, 26, 8);
  rect(ctx, gradient(ctx, 317, 205, 317, 594, '#4c6685', '#202f4a', dark), 85, 200, 598, 392, 47);
  rect(ctx, dark, 94, 303, 580, 229, 14);
  for (let i = 0; i < 45; i++) rect(ctx, '#313b52', 106 + 12 * i, 318, 6, 201, 3);
  rect(ctx, dark, 513, 227, 128, 57, 13);
  rect(ctx, '#bedad6', 525, 239, 104, 33, 4);
  for (let i = 0; i < 9; i++) rect(ctx, '#fdfcf2', 531 + 11 * i, 241, 6, 29, 2);
  ellipse(ctx, '#d9432a', 178, 256, 27);
  ellipse(ctx, '#ff9263', 172, 247, 14, 7, 0, -0.45);
  ellipse(ctx, steel, 384, 390, 161);
  ellipse(ctx, dark, 384, 390, 148);
  for (let r = 108; r <= 140; r += 7) ellipse(ctx, '#3a4960', 384, 390, r, r, 2);
  ellipse(ctx, steel, 384, 390, 101);
  ellipse(ctx, dark, 384, 390, 92);
  ellipse(ctx, gradient(ctx, 358, 320, 419, 470, '#4695ac', '#0d142c', '#126a83'), 384, 390, 76);
  ellipse(ctx, '#070f21', 384, 390, 44);
  ellipse(ctx, '#c9f8f6ba', 354, 358, 27, 12, 0, -0.67);
  ellipse(ctx, '#ffffff97', 417, 427, 8);
}

/** 各用例用同尺寸的两个 768×768 空白上下文绘制。旋转用例保留原始素材，变换由评测端施加。 */
export const cases = [
  { id: 'hair', name: '人像发丝', background: studio('#fff2c2', '#ee955e'), subject: portrait },
  { id: 'glass', name: '透明商品', background: glassBackground, subject: perfume },
  { id: 'clutter', name: '复杂背景', background: desk, subject: clock },
  { id: 'package', name: '带文字包装', background: studio('#fbdea0', '#dd9e65'), subject: tea },
  { id: 'rotated', name: '旋转图层', background: studio('#ffe7dc', '#ef9c99'), subject: camera },
];
