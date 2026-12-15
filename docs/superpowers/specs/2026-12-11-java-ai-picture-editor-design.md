# Java 版 AI 图片编辑器设计

## 目标与范围

将参考项目的 Web 工作流设计为 Java 后端。用户可以上传图片或从生成结果中选图，在浏览器中手动编辑，也可以用自然语言生成多步修图计划。用户确认后，服务端执行计划，画布显示每步结果，并支持撤销和导出。

本稿按独立 Web 应用设计，前端技术保留 React、TypeScript 和 Konva，后端以 Spring Boot 实现。HTTP 契约和界面独立设计。部署假设为单区域、单实例起步，支持多用户各自编辑素材。同一项目允许在多个标签页打开，版本冲突有明确反馈。首版容量与真实模型效果须在实现后测量。

## 参考项目核对

| 参考项目 | Java 版设计 |
| --- | --- |
| FastAPI 提供素材、编辑会话、文生图和 SSE。会话包含图层文档、修订号和编辑历史。 | Spring MVC 提供 REST 与 SSE。用 PostgreSQL 保存图层快照、当前版本指针和并发修订号。 |
| 手动调用和 Agent 共用工具定义与参数校验。规划模块检查步骤依赖，并决定哪些步骤可执行。 | 使用 Java `ToolRegistry` 管理工具、参数和能力。模型产出结构化候选计划，服务端校验、持久化并按拓扑顺序执行。 |
| ARQ 执行后台任务，Redis Pub/Sub 传递进度，S3 兼容存储保存图片。 | PostgreSQL 同时保存任务状态与可回放事件。Worker 读取任务，Spring MVC 向前端推送。图片仍保存在 S3 兼容存储。 |

参考实现中的 LangGraph 负责生成和校验候选计划，后续进度由业务服务根据步骤状态推进。参考源码中的普通单步计划可直接执行。首版 Java 设计采用统一的确认步骤，让用户能在任何 Agent 操作前看到目标图层和动作。

[参考项目功能说明](https://github.com/yuyuanweb/ai-picture-editor#readme) · [规划图](https://github.com/yuyuanweb/ai-picture-editor/blob/49f6ad8c96740a68b7e6228a47e8e2be6876eb34/backend/app/agent/graph.py) · [Agent 执行服务](https://github.com/yuyuanweb/ai-picture-editor/blob/49f6ad8c96740a68b7e6228a47e8e2be6876eb34/backend/app/services/agent.py) · [编辑历史实现](https://github.com/yuyuanweb/ai-picture-editor/blob/49f6ad8c96740a68b7e6228a47e8e2be6876eb34/backend/app/services/sessions.py) · [工具目录](https://github.com/yuyuanweb/ai-picture-editor/blob/49f6ad8c96740a68b7e6228a47e8e2be6876eb34/backend/app/tools/__init__.py) · [事件接口](https://github.com/yuyuanweb/ai-picture-editor/blob/49f6ad8c96740a68b7e6228a47e8e2be6876eb34/backend/app/routers/events.py) · [原项目部署](https://github.com/yuyuanweb/ai-picture-editor/blob/49f6ad8c96740a68b7e6228a47e8e2be6876eb34/docker-compose.yml)

## 技术选型

**建议采用方案 A。**

| 方案 | 取舍 |
| --- | --- |
| A. Spring Boot 模块化单体，PostgreSQL 任务表，应用内有界 Worker | 任务提交、状态和事件可以共享事务。本地部署的组件较少。轮询、任务租约和清理需要在应用内实现。 |
| B. 同一套 Java 应用拆成 API 和 Worker 进程，接入 Redis Streams 或独立队列 | 可以独立扩容 Worker。需要额外处理数据库与队列间的一致性、重复投递和事件回放。适合有较多长任务或独立扩容需求后再采用。 |

- **后端**采用 Java 21、Maven、Spring Boot 4.1.x、Spring MVC、Spring Security、Spring JDBC、PostgreSQL 17 和 Flyway。任务认领、版本推进和事件写入需要明确的 SQL 事务边界。[Spring Boot 系统要求](https://docs.spring.io/spring-boot/4.1/system-requirements.html)
- **规划模型**通过 Spring AI 2.0.x 接入，使用 `ChatClient` 将候选计划转换成 Java 类型。后端另行校验工具、参数、步骤依赖和素材权限。固定流程用普通 Java 状态机和 DAG，便于对步骤重试、取消及恢复编写确定性测试。[Spring AI 版本兼容](https://docs.spring.io/spring-ai/reference/getting-started.html) · [结构化输出](https://docs.spring.io/spring-ai/reference/2.0/api/structured-output.html)
- **图像处理**使用 Java2D 和 ImageIO 执行裁剪、旋转、亮度和饱和度等确定性操作。`ImageProvider` 封装异步生图和后续的图像编辑能力，提供 Mock 和百炼两个适配器。规划模型通过独立的 `Planner` 接口接入。百炼模型和地域通过配置选择，接入时验证模型的实际能力。[百炼文生图](https://help.aliyun.com/zh/model-studio/text-to-image) · [百炼图像生成与编辑 API](https://help.aliyun.com/zh/model-studio/wan-image-generation-and-editing-api-reference)
- **前端**使用 React、TypeScript 和 Konva，负责画布缩放、平移、图层编辑和 PNG 导出。用户操作期间在浏览器预览，以后端确认的图层文档及素材为最终保存状态。[Konva 导出 API](https://konvajs.org/docs/react/Canvas_Export.html)

## 模块与数据

```mermaid
flowchart LR
    UI[浏览器 React / Konva] -->|REST| API[Spring MVC / Spring Security]
    API --> Project[素材 / 项目和图层版本]
    API --> Plan[规划 / 计划校验和确认]
    Plan --> Registry[ToolRegistry]
    Plan --> Planner[Planner]
    API --> Run[运行记录 / 任务事件]
    Worker[有界 Worker] --> Run
    Worker --> Registry
    Registry --> Images[Java2D / ImageProvider]
    Worker --> Project
    Project --> Files[(私有 S3 兼容存储)]
    Project --> PG[(PostgreSQL)]
    Plan --> PG
    Run --> PG
    API -->|SSE| UI
```

后端按 `asset`、`editor`、`agent`、`tool`、`job` 和 `provider` 分包。手动工具和 Agent 步骤调用同一个工具提交入口，根据包职责访问素材、画布和任务服务。工具只接收参数、授权后的输入素材及执行上下文，返回新素材或图层编辑结果。

| 数据 | 用途 |
| --- | --- |
| `asset` | 素材归属、对象键、媒体类型、原始宽高和校验值。对象存储保存原图、输出和掩码等二进制内容。 |
| `project`、`project_version` | `project` 保存 `owner_id`、`head_version_id` 和单调递增的 `revision`。版本表保存不可变快照、前序版本引用和来源，JSONB 中保存 `schemaVersion`、画布大小和有序图层。图层记录稳定 ID、素材 ID、变换和可见性。 |
| `edit_plan`、`plan_step` | 保存已校验且不可编辑的计划参数、基础修订号、步骤依赖、明确的输入来源、工具定义版本及各步状态和输出。重新规划会产生新的计划 ID。 |
| `run`、`job`、`run_event` | 一个用户操作对应一个 `run`，单次工具或计划步骤各自进入任务表。运行事件按每个 `run` 的递增序号保存。`job` 同时记录任务租约、尝试次数、结果引用和供应商任务 ID。 |

项目的 `revision` 用于并发校验，切换历史也会递增。撤销和重做移动当前版本指针。撤销后继续编辑时，新版本成为当前分支，原重做分支退出重做路径。版本和历史只引用素材 ID。授权后的同源素材接口提供浏览和导出所需的图片字节，持久化数据中仅保存对象键。

## 关键流程

1. **手动编辑和文生图**。上传素材后创建项目。`ToolRegistry` 暴露工具 ID、参数模式及可用能力。裁剪和调色从图层素材生成新素材，旋转、移动、重排和显隐由服务端更新图层文档。编辑操作可在浏览器预览，确认后由 Java 工具生成持久化结果。文生图先返回 `runId`，完成后提供候选素材，选中一张即可创建项目。
2. **Agent 规划**。模型只读本次项目的画布摘要、工具描述和用户指令。输出的每一步包含步骤 ID、工具 ID、参数、依赖，以及目标图层、素材或上游步骤输出引用。后端检查白名单、参数范围、素材和图层归属、引用合法性、缺失依赖、循环依赖及长度限制。拓扑次序相同时按候选计划的步骤顺序选择。比如用户选中图层后说“从右侧裁掉 10%，然后调亮一点”，调亮步骤引用裁剪步骤的输出，裁剪参数用图层原始像素坐标。需求超出当前能力时，由规划接口返回可展示的说明。
3. **确认与执行**。用户确认已保存的计划时，服务端验证修订号，并在同一事务内占用该项目的计划执行名额、创建运行记录和首个任务。首版按拓扑顺序串行执行。每一步完成时用当前预期 `revision` 比较并更新，依次生成画布版本。执行期间若发生手动编辑、撤销或另一个结果先写入，旧任务进入 `CONFLICTED`，画布保留用户当前版本。相应结果仍可作为素材查看。
4. **失败、重试和取消**。已提交的步骤保留在版本历史中。可重试错误暂停计划并释放执行名额，下游等待。重试沿用原 `runId`，重新检查项目修订号、前序结果和执行名额，仅重新执行失败步骤。取消后停止领取后续任务，运行中的供应商调用若无法中止，其结果回来后跳过画布提交。取消与完成使用同一状态条件更新，先提交的状态决定结果。[百炼异步任务管理](https://help.aliyun.com/zh/model-studio/manage-asynchronous-tasks)
5. **任务恢复与事件回放**。Worker 用 `FOR UPDATE SKIP LOCKED` 在短事务中认领任务并写入执行租约。图像处理在事务之外完成，长时间的本地处理续租。租约过期可重新认领，提交结果时核对本次租约标识，阻止旧 Worker 回写。调用供应商前持久化提交意图。取得供应商任务 ID 后记录下次查询时间并释放 Worker 名额。提交超时或进程退出导致外部结果未知时，显示“待核对”，释放项目执行名额，允许用户取消。恢复执行须先查证原调用，避免自动重发可能计费的请求。单步产物上传成功后，在一个事务中推进画布版本、步骤和计划状态，写入运行事件，并创建后继任务或释放项目执行名额。任务表用运行 ID 和步骤 ID 的唯一约束保护后继创建，失败重试更新同一任务记录。事务失败留下的孤立对象在宽限期后清理。[PostgreSQL 17 锁定子句](https://www.postgresql.org/docs/17/sql-select.html#SQL-FOR-UPDATE-SHARE)
6. **进度推送**。数据库是状态来源。首版由 `SseEmitter` 传送同一 `run` 的已提交事件。服务端按序号读取并推送，使用心跳维持连接。运行快照同时返回与状态一致的 `lastEventSequence`。客户端从快照打开连接时使用 `?after=`，浏览器自动重连时服务端优先采用 `Last-Event-ID`。客户端按序号去重。若游标早于保存范围，服务端通知客户端获取新快照并重新连接。关闭浏览器连接只停止订阅。[Spring MVC SSE](https://docs.spring.io/spring-framework/reference/7.0/web/webmvc/mvc-ann-async.html) · [MDN SSE](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events/Using_server-sent_events)

## 首版接口草案

| 接口 | 输入与结果 |
| --- | --- |
| `POST /api/v1/assets` | 上传 PNG 或 JPEG，成功返回 `201` 和素材 ID。 |
| `GET /api/v1/assets/{assetId}/content` | 登录用户读取自己拥有的素材，供画布和导出使用。 |
| `POST /api/v1/generations` | 提交提示词和候选图数量，默认生成四张。返回 `202`、`runId` 和状态 URL。 |
| `POST /api/v1/projects` | 从已有素材创建项目，返回 `201`、`projectId` 和初始 `revision`。 |
| `GET /api/v1/projects/{projectId}` | 返回当前图层文档、素材引用、`revision` 和撤销重做状态。 |
| `GET /api/v1/tools` | 返回已启用工具的参数模式和能力，供前端表单和规划入口共用。 |
| `POST /api/v1/projects/{projectId}/tool-runs` | 提交 `toolId`、参数和 `baseRevision`，返回 `202` 和 `runId`。 |
| `POST /api/v1/projects/{projectId}/plans` | 提交编辑指令与 `baseRevision`，在有界超时内返回待确认计划 `201`。 |
| `GET /api/v1/plans/{planId}` | 返回计划参数、步骤、确认及执行状态和对应 `runId`。 |
| `POST /api/v1/plans/{planId}/confirmations` | 确认已保存的计划，返回 `202` 和 `runId`。 |
| `POST /api/v1/runs/{runId}/retries`、`POST /api/v1/runs/{runId}/cancellations` | 失败步骤重试或停止未提交步骤，返回新的运行快照。 |
| `POST /api/v1/projects/{projectId}/history-actions` | 提交 `UNDO` 或 `REDO` 及 `baseRevision`，返回新的项目快照。 |
| `GET /api/v1/runs/{runId}`、`GET /api/v1/runs/{runId}/events?after={sequence}` | 读取含最新事件序号的运行快照，或订阅及回放 SSE。快照可恢复成功、失败、冲突和待核对状态。 |

提交类请求使用 `Idempotency-Key`，按用户和接口作用域以唯一约束保护。同键同内容返回已创建的资源，同键不同内容返回 `409`。修订号冲突返回 `409` 和当前 `revision`。无效、无法执行的计划或工具参数返回 `422`。接口返回统一错误结构，包含稳定错误码、展示消息和追踪 ID。首版用预置测试账号完成登录与退出，部署为同源 Web 应用。通过 Cookie 会话认证并保护写接口免受 CSRF，素材、项目、计划、任务和 SSE 订阅都检查归属。

## 实施顺序与验收

| 阶段 | 功能与验收 |
| --- | --- |
| 1. 画布与版本 | 上传一张图，完成裁剪、旋转、调色、图层移动和 PNG 导出。刷新后恢复已保存的图层。撤销、重做后版本校验仍正确。双标签页从同一修订号提交时，只接受第一个画布更新。 |
| 2. Agent 与异步任务 | Mock 模式可跑通文生图、选图、创建项目、输入指令、确认两步计划和查看每步结果。确认前没有图片修改。无效、越权、循环依赖计划创建失败。验证重复提交、SSE 断线补发、Worker 重启、单步重试、取消，以及旧任务回写冲突。 |
| 3. 真实模型 | 使用测试账户验证一次真实文生图和一次真实规划。验证模型结果及时存入私有存储，任务重启后可按供应商任务 ID 继续查询。 |
| 后续扩展 | 按能力接入智能抠图、笔刷与 SAM 点选、选区重绘、图层拆分、OCR、超分、营销图及批量编辑。 |

### 后续能力的扩展点

- **选区与局部修图**。画布将笔刷或点选坐标换算为原始图层像素坐标。服务端持久化掩码及其目标图层、尺寸和创建时的 `revision`。局部工具接受掩码素材 ID 并检查版本。引入具备掩码编辑能力的供应商时，用对照样图验证选区外像素是否保留，可要求后端按掩码合成结果。
- **抠图、拆层和超分**。抠图返回带透明通道的素材。拆层将主体、背景和可选 OCR 文本写入同一个新版本，单独记录各层坐标及素材。换背景、扩图和超分在图像 Provider 中分别声明能力和限制，工具注册表按配置启用。需要本地推理时评估 ONNX Runtime Java 和独立推理服务。
- **营销图和批量处理**。为每张输入图创建独立工作项，聚合显示已经完成、失败和仍在排队的数量。用户可针对失败项重试。结果进入素材库，由用户选取并应用到当前项目。

上线前检查解码后的媒体类型、像素上限和文件大小，限制每用户并发与模型调用次数。需要供应商读取的输入使用该供应商支持的上传方式，或提供作用域受限、时效短且供应商可达的签名 URL。外部结果及时保存到私有存储。记录 `runId`、工具 ID、状态、耗时与供应商任务 ID，监测排队时间、失败率与版本冲突，避免在日志中写入用户图片、密钥或签名地址。

实现时用 JUnit 和 PostgreSQL 集成测试覆盖计划校验及事务边界，用 Mock 模型完成端到端验收。真实模型的地域、账号配额、端到端延迟及当前依赖组合需在开发启动时验证。本稿交付范围为架构设计和验收标准。
