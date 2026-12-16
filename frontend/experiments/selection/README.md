# 第 8 步验证工具

[实测报告和样图](../../../docs/superpowers/specs/2026-12-16-selection-evaluation.md) · [实验场景](fixtures.mjs) · [坐标及合成](selection.ts)

这是独立的 Node 实验，不由编辑器、Agent、应用构建或默认测试调用模型。只使用本目录生成的五张插画。不要用作品目录替换样本。

## 离线复核

从仓库根目录运行。前端测试依赖项目原有的 Konva，Node 版本要求与前端相同。下列命令在 Windows x64、Node 24 上使用，首次安装和下载模型需要联网，评测本身不发请求。

~~~powershell
npm --prefix frontend test
npm --prefix frontend/experiments/selection ci --ignore-scripts --no-audit --no-fund
New-Item -ItemType Directory -Force .build/selection | Out-Null
$model = '.build/selection/u2netp.onnx'
if (!(Test-Path -LiteralPath $model)) {
  Invoke-WebRequest -Uri 'https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx' -OutFile $model
}
npm --prefix frontend/experiments/selection run evaluate
~~~

[本地分割](segment.mjs)在载入前校验模型的 SHA-256。ONNX Runtime 使用 CPU，未启用 CUDA。实验的依赖锁文件与前端分离。机器字体或 Canvas 版本变化可能影响包装文字及输入摘要。

- `.build/selection/results/report.json` 保存坐标、每图耗时、分割指标和已有的框选对照数据。按像素比较的对象为原始缓冲区和无损 PNG，展示用 JPEG 不参加计数。
- 每个场景都有 `-input.png`、`-truth.png` 和 `-cutout.png`。有同一输入的万相记录时，还会生成 `-raw.png` 和 `-strict.png`。对应的总览图为 `segmentation.jpg` 和 `selection.jpg`。
- 模型、原始候选和请求登记只放在本机忽略目录。新检出环境没有万相记录时，评测跳过该部分。不会补发付费请求。原图或参数不匹配、返回尺寸不一致、PNG 回读不同都会中止。

## 单独授权的云端实验

本轮五次额度已经用完。再次发起实验前需要重新确认样图、地域、价格和预算。没有新授权时只使用上面的离线命令。

[提交脚本](submit.mjs)只从进程环境读取 `DASHSCOPE_API_KEY`，固定使用北京域名。按[万相交互式编辑文档](https://help.aliyun.com/zh/model-studio/wan-image-generation-and-editing-api-reference)发送五张完整的自制 JPEG，每张附一条指令和一个像素框，逐张处理，单次只申请一张输出。请先核对[公开单价](https://help.aliyun.com/zh/model-studio/wan2-7-image)。不在文件、命令行参数或日志中写入密钥。

| 模式 | 行为 |
| --- | --- |
| 不带参数 | 退出，不提交 |
| `--resume` | 仅查询本机已登记且有任务编号的请求，不创建任务 |
| `--submit-five` | 会发图并可能扣费。只处理固定集合中没有登记的项目，成功后保留候选。失败时停止 |

每次提交前先在 `.build/selection/wan/` 独占创建对应样本的登记文件。不要清空或复制覆盖这个目录来重试。若缺少任务编号或请求结果未知，需要先在供应商端核对状态和费用。未保存鉴权头、签名地址或完整请求正文。多个检出目录不共享登记，脚本无法代替账号预算控制。
