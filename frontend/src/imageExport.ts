type Size = { width: number; height: number };

/** 浏览器可选的图片格式，实际支持情况由画布编码结果决定。 */
export const formats = ['PNG', 'JPEG', 'WebP'] as const;
export type ExportFormat = typeof formats[number];
const encoding = {
  PNG: { mime: 'image/png', extension: 'png' },
  JPEG: { mime: 'image/jpeg', extension: 'jpg' },
  WebP: { mime: 'image/webp', extension: 'webp' },
};

/** 锁定时始终按作品原比例计算另一边，避免反复取整累积误差。 */
export function resized(source: Size, current: Size, axis: keyof Size, value: number, locked: boolean): Size {
  const next = { width: current.width, height: current.height, [axis]: value };
  if (locked && Number.isInteger(value) && value > 0) {
    const other = axis === 'width' ? 'height' : 'width';
    next[other] = Math.max(1, Math.round(value * source[other] / source[axis]));
  }
  return next;
}

/** 在分配画布前按上传素材的边长和面积上限校验输出像素。 */
export function exportSizeError({ width, height }: Size) {
  if (![width, height].every((n) => Number.isInteger(n) && n > 0 && n <= 8192)) {
    return '宽度和高度须为 1 至 8192 之间的整数。';
  }
  if (width * height > 16_000_000) return '总面积不能超过 1600 万像素，请减小宽度或高度。';
}

/** 从作品名生成下载文件名，替换路径分隔符和非法字符。 */
export function exportName(title: string, format: ExportFormat) {
  return title.replace(/[<>:"/\\|?*]/g, '_') + '.' + encoding[format].extension;
}

/** 按已编码文件的字节数显示大小。 */
export function fileSize(bytes: number) {
  if (bytes < 1024) return bytes + ' B';
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
}

/** 编码合成画布。质量用百分数表示，PNG 忽略质量。空文件或浏览器回退到其他格式时拒绝下载。 */
export function encodeCanvas(canvas: HTMLCanvasElement, format: ExportFormat, quality: number) {
  const { mime } = encoding[format];
  return new Promise<Blob>((resolve, reject) => canvas.toBlob((blob) => {
    if (!blob?.size) reject(new Error('无法生成 ' + format + '，请减小尺寸或更换格式。'));
    else if (blob.type !== mime) reject(new Error('浏览器未能输出 ' + format + '，请更换格式。'));
    else resolve(blob);
  }, mime, format === 'PNG' ? undefined : quality / 100));
}

/** 用小画布试编码，识别静默返回 PNG 的浏览器。 */
export async function supportedFormats() {
  const sample = document.createElement('canvas');
  sample.width = sample.height = 1;
  const results = await Promise.allSettled(formats.map((format) => encodeCanvas(sample, format, 90)));
  return formats.filter((_, index) => results[index].status === 'fulfilled');
}
