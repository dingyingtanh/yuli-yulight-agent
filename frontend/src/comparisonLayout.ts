type Size = { width: number; height: number };

/** 在正方形预览区域内等比放大或缩小画布，极窄的一边至少保留一个像素。 */
export function fitPreview({ width, height }: Size, side: number) {
  const scale = side / Math.max(width, height);
  return { width: Math.max(1, Math.round(width * scale)), height: Math.max(1, Math.round(height * scale)) };
}

/** split 为左图占比（0 至 100）。单看时使用该图尺寸，对比时把两张预览居中对齐到同一像素网格。 */
export function comparisonLayout(before: Size, after: Size, split: number) {
  const width = split === 0 ? after.width : split === 100 ? before.width : Math.max(before.width, after.width);
  const height = split === 0 ? after.height : split === 100 ? before.height : Math.max(before.height, after.height);
  const cut = Math.round(width * split / 100);

  function region(image: Size, start: number, end: number) {
    const x = Math.floor((width - image.width) / 2);
    const y = Math.floor((height - image.height) / 2);
    const left = Math.max(start, x);
    const right = Math.min(end, x + image.width);
    if (left >= right) return;
    return { sourceX: left - x, x: left, y, width: right - left, height: image.height };
  }

  return { width, height, left: region(before, 0, cut), right: region(after, cut, width) };
}
