// 仅供单独获批的 5 张合成图联调。默认离线评测不导入本文件，不接受作品路径、任意地址或提示词。
import { createHash } from 'node:crypto';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { setTimeout as wait } from 'node:timers/promises';
import { prepare, root, samples } from './samples.mjs';
import { buildWanRequest } from './wan.mjs';

const api = 'https://dashscope.aliyuncs.com/api/v1';
const dir = join(root, 'wan');
const submit = process.argv[2] === '--submit-five';
const key = process.env.DASHSCOPE_API_KEY;
if (!submit && process.argv[2] !== '--resume') throw new Error('需明确选择提交或仅查询已登记的任务。');
if (!key || !/^sk-[a-zA-Z0-9+./_=-]+$/.test(key)) throw new Error('缺少有效的北京地域 DASHSCOPE_API_KEY。');
if (samples.length !== 5 || samples.map(s => s.id).join() !== 'hair,glass,clutter,package,rotated') {
  throw new Error('样图集合有变化，禁止提交。');
}
mkdirSync(dir, { recursive: true });

async function read(url, init, limit) {
  const response = await fetch(url, { ...init, redirect: 'error', signal: AbortSignal.timeout(45_000) });
  const chunks = [];
  let bytes = 0;
  for await (const chunk of response.body) {
    bytes += chunk.length;
    if (bytes > limit) throw new Error('响应过大');
    chunks.push(chunk);
  }
  return { status: response.status, data: Buffer.concat(chunks) };
}

async function call(path, request) {
  const headers = { Authorization: 'Bearer ' + key };
  const init = { headers };
  if (request) {
    headers['Content-Type'] = 'application/json';
    headers['X-DashScope-Async'] = 'enable';
    init.method = 'POST';
    init.body = JSON.stringify(request);
  }
  const { status, data } = await read(api + path, init, 1024 * 1024);
  const result = JSON.parse(data.toString('utf8'));
  if (status !== 200 || !result.output) {
    const code = /^[A-Za-z][A-Za-z.0-9_-]{0,60}$/.test(result.code ?? '') ? result.code : 'Unknown';
    throw new Error('HTTP ' + status + ' / ' + code);
  }
  return result;
}

function imageUrl(output) {
  const images = output.choices?.flatMap(c => c.message.content.map(item => item.image).filter(Boolean));
  if (images?.length !== 1) throw new Error('候选数量异常');
  const url = new URL(images[0]);
  if (url.protocol !== 'https:' || url.port || url.username || url.password || url.hash ||
      !/^dashscope-[a-z0-9-]+\.oss-[a-z0-9-]+\.aliyuncs\.com$/.test(url.hostname)) throw new Error('候选地址异常');
  return url;
}

async function run(sample) {
  const file = join(dir, sample.id + '.json');
  const image = join(dir, sample.id + '.result');
  const { original, box, prompt } = prepare(sample);
  const request = buildWanRequest(original.toBuffer('image/jpeg', 97), box, prompt);
  const digest = createHash('sha256').update(JSON.stringify(request)).digest('hex');
  let state;
  // 先独占登记再发请求。网络超时或进程中断时，即使没有收到任务号也不能重新提交。
  if (!existsSync(file)) {
    if (!submit) return;
    state = { digest, started: Date.now(), status: 'SUBMITTING' };
    writeFileSync(file, JSON.stringify(state), { flag: 'wx' });
    const { output } = await call('/services/aigc/image-generation/generation', request);
    if (!/^[A-Za-z0-9-]{1,100}$/.test(output.task_id ?? '')) throw new Error('未收到有效任务编号');
    state.task = output.task_id;
    state.status = 'ACCEPTED';
    writeFileSync(file, JSON.stringify(state));
  } else {
    state = JSON.parse(readFileSync(file, 'utf8'));
    if (state.digest !== digest || !/^[A-Za-z0-9-]{1,100}$/.test(state.task ?? '')) {
      throw new Error('已登记，输入有变化或提交结果待核对');
    }
    if (state.status === 'SAVED' && existsSync(image)) return;
  }
  for (let n = 0; n < 90; n++) {
    await wait(2000);
    const { output, usage } = await call('/tasks/' + state.task);
    if (['PENDING', 'RUNNING'].includes(output.task_status)) continue;
    if (output.task_status !== 'SUCCEEDED') throw new Error('任务未成功，停止后续提交');
    // 下载只发送签名请求地址，不向对象存储发送 API Key。
    const { status, data } = await read(imageUrl(output), {}, 15 * 1024 * 1024);
    if (status !== 200) throw new Error('无法读取候选');
    writeFileSync(image, data);
    state.elapsedMs = Date.now() - state.started;
    state.status = 'SAVED';
    state.imageCount = usage?.image_count ?? 1;
    writeFileSync(file, JSON.stringify(state));
    console.log(sample.id, state.status, state.elapsedMs + ' ms');
    if (state.imageCount !== 1) throw new Error('计量信息异常');
    return;
  }
  throw new Error('查询超时，请仅恢复查询');
}

for (const sample of samples) {
  try {
    await run(sample);
  } catch (cause) {
    // 不记录第三方响应正文、签名地址或鉴权值。
    const summary = cause.constructor === Error ? cause.message : '请求异常，核对任务后再继续';
    console.error(sample.id, summary);
    process.exitCode = 1;
    break;
  }
}
