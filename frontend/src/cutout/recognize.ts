import { side } from './segmentation';
import wasmUrl from '../../node_modules/onnxruntime-web/dist/ort-wasm-simd-threaded.wasm?url';
import modelUrl from './u2netp.onnx?url';

type ModelFiles = { wasm: Blob; model: Blob };
/** 发送给本地 Worker 的输入。静态文件按页面复用，图片只在本次识别时传入。 */
export type InferenceRequest = { rgba: Uint8ClampedArray; files: ModelFiles };
let cached: ModelFiles | undefined;

async function localFile(url: string, signal: AbortSignal) {
  const response = await fetch(url, { mode: 'same-origin', redirect: 'error', cache: 'force-cache', signal });
  if (!response.ok) throw new Error('本地识别资源不可用');
  return response.blob();
}

async function loadFiles(signal: AbortSignal) {
  if (cached) return cached;
  const [wasm, model] = await Promise.all([localFile(wasmUrl, signal), localFile(modelUrl, signal)]);
  return { wasm, model };
}

function surface(width: number, height: number) {
  const canvas = document.createElement('canvas');
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext('2d', { willReadFrequently: true });
  if (!ctx) throw new Error('无法创建抠图画布');
  ctx.imageSmoothingQuality = 'high';
  return ctx;
}

function predict(request: InferenceRequest, signal: AbortSignal) {
  return new Promise<Uint8ClampedArray>((resolve, reject) => {
    signal.throwIfAborted();
    const worker = new Worker(new URL('./worker.ts', import.meta.url), { type: 'module' });
    const abort = () => finish();
    function finish(mask?: Uint8ClampedArray) {
      signal.removeEventListener('abort', abort);
      worker.terminate();
      if (mask?.length === side * side) resolve(mask);
      else reject(signal.reason ?? new Error('未能自动识别主体'));
    }
    signal.addEventListener('abort', abort, { once: true });
    worker.onerror = worker.onmessageerror = abort;
    worker.onmessage = event => finish(event.data);
    worker.postMessage(request, [request.rgba.buffer]);
  });
}

/** 仅将缩小后的图片送入同源 Worker。关闭窗口会停止下载与推理，异常可退回手工抠图。 */
export async function recognize(image: HTMLImageElement, cancel: AbortSignal) {
  const controller = new AbortController();
  const signal = AbortSignal.any([cancel, controller.signal, AbortSignal.timeout(60_000)]);
  const small = surface(side, side);
  small.fillStyle = '#fff';
  small.fillRect(0, 0, side, side);
  small.drawImage(image, 0, 0, side, side);
  let prediction: Uint8ClampedArray;
  try {
    const files = await loadFiles(signal);
    prediction = await predict({ rgba: small.getImageData(0, 0, side, side).data, files }, signal);
    signal.throwIfAborted();
    cached = files;
  } catch {
    controller.abort();
    throw new Error('未能自动识别主体，请重试或手动修边。');
  }
  const gray = small.createImageData(side, side);
  for (let i = 0; i < prediction.length; i++) gray.data[4 * i + 3] = prediction[i];
  small.putImageData(gray, 0, 0);
  const { naturalWidth: width, naturalHeight: height } = image;
  const large = surface(width, height);
  large.drawImage(small.canvas, 0, 0, width, height);
  const mask = new Uint8ClampedArray(width * height);
  for (let y = 0; y < height; y += 128) {
    const strip = large.getImageData(0, y, width, Math.min(128, height - y));
    for (let i = 3, j = y * width; i < strip.data.length; i += 4) mask[j++] = strip.data[i];
  }
  large.canvas.width = 0;
  return mask;
}
