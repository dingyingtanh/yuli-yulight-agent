import { env, InferenceSession, Tensor } from 'onnxruntime-web/wasm';
import loaderUrl from '../../node_modules/onnxruntime-web/dist/ort-wasm-simd-threaded.mjs?url';
import { modelInput, outputMask, side } from './segmentation';
import type { InferenceRequest } from './recognize';

async function predict({ rgba, files }: InferenceRequest) {
  const [wasm, model] = await Promise.all([files.wasm.arrayBuffer(), files.model.arrayBuffer()]);
  env.wasm.numThreads = 1;
  env.wasm.proxy = false;
  // /wasm 构建仍需动态导入 Emscripten 加载器，Worker 不能按默认文件名猜测带散列的路径。
  env.wasm.wasmPaths = { mjs: new URL(loaderUrl, self.location.href).href };
  env.wasm.wasmBinary = wasm;
  const session = await InferenceSession.create(new Uint8Array(model), { executionProviders: ['wasm'] });
  const input = new Tensor('float32', modelInput(rgba), [1, 3, side, side]);
  const output = session.outputNames[0];
  const result = await session.run({ [session.inputNames[0]]: input }, [output]);
  return outputMask(result[output].data as Float32Array);
}

// 每次识别独占一个 Worker。主线程在完成、取消、失败或超时后直接终止它并释放推理内存。
self.onmessage = ({ data }) => {
  predict(data).then((mask) => self.postMessage(mask), () => self.postMessage(null));
};
