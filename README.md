# 郁光 Yulight · AI 图片编辑器

郁光是一款可自托管的多图层图片编辑器。你可以上传照片、用文字生成素材，也可以选中图层，用中文描述想做的修改。**Agent 先列出每一步的目标图层和参数，等你确认后再执行。** 每一步都会单独保存，方便只撤销其中最后一次调整。

[快速启动](#快速启动) · [从源码运行](#从源码运行) · [工作原理](#工作原理) · [启动与配置手册](docs/startup-configuration.md)

![郁离图片工作室中的示例画布，右侧列出裁剪和调亮两步操作，等待用户确认](docs/images/workspace.png)

*本地演示模式下的「郁离 / 图片工作室」。山谷图由内置示例生成器绘制。*

## 试一次两步修图

1. 登录后点「上传图片」，选择 PNG 或 JPEG。也可以打开「文生图」，输入「晨光中的山谷，低饱和度，胶片质感」，从 1–4 张候选图中选一张创建作品。
2. 选中目标图层，在「AI 修图」中输入 **从右侧裁掉 10%，再调亮 15%**，点击「生成编辑计划」。
3. 核对右侧的裁剪范围和亮度参数，点击「确认并执行」。图中的示例将 768 像素宽的图层裁到 692 像素，画布尺寸保持不变。
4. 点一次「撤销」即可保留裁剪、撤回调亮。用「重做」恢复效果，或点击「编辑前」和「显示当前」来回对比。最后点「导出 PNG」，按画布实际尺寸合成可见图层。

### 编辑能力与限制

| 功能 | 可用操作 |
| --- | --- |
| 图层与画布 | 最多 32 层，可新增、拖动、精确定位、调整顺序和显隐。画布支持平移、缩放与适配窗口。 |
| 图片处理 | 裁剪、旋转、调节亮度和饱和度。上传单文件上限 15 MB，边长不超过 8192 像素，总面积不超过 1600 万像素。 |
| 修图计划 | 每份计划包含 1–8 步。若生成计划后画布发生变化，需要按新版本重新生成。 |
| 后台任务 | 页面实时显示进度。可取消正在运行的任务，重试允许重试的失败任务。取消后已完成的步骤仍可逐步撤销。 |
| 作品管理 | 按账号保存作品、素材和版本历史。切换作品后可继续编辑，确认删除作品后无法通过撤销恢复。 |

## 快速启动

需要 Docker 和 Compose v2。首次使用时从仓库根目录复制环境变量模板。已有 `.env` 时请保留原文件。

```sh
git clone https://github.com/dingyingtanh/yuli-yulight-agent.git
cd yuli-yulight-agent
cp .env.example .env
```

在 `.env` 里分别设置数据库密码 `YULIGHT_DB_PASSWORD` 和编辑器初始密码 `YULIGHT_PASSWORD`，再选择一种运行模式。

| 模式 | 如何配置 | 生图和修图计划 |
| --- | --- | --- |
| 本地演示 | 设置 `YULIGHT_PROVIDER=mock`，留空 `DASHSCOPE_API_KEY` | Java2D 生成示例图，规则解析器识别裁剪、旋转和调色指令。无需调用云模型。 |
| 阿里云百炼（默认） | 保留 `YULIGHT_PROVIDER=dashscope`，填写 `DASHSCOPE_API_KEY` | 默认由万相 `wan2.7-image` 生图，千问 `qwen-plus` 规划。需要相应模型权限，调用可能产生费用。 |

```sh
docker compose config --quiet
docker compose up -d --build
docker compose ps
```

打开 [图片工作室](http://127.0.0.1:8080)，使用 `editor` 和刚设置的编辑器密码登录。[健康检查](http://127.0.0.1:8080/api/v1/health) 返回 `{"status":"ok"}` 表示服务能连接数据库。

- Compose 默认只监听本机，数据库和素材分开存放在 `database` 与 `assets` 卷。若本机已占用 5432 端口，可以在 `.env` 设置 `YULIGHT_DB_PORT=5433`。
- 自助注册默认关闭。需要时可设置 `YULIGHT_REGISTRATION_ENABLED=true` 并重新运行 `docker compose up -d editor`。
- 日常停机可用 `docker compose stop`。迁移环境前请同时备份数据库和素材，详见[停机与备份](docs/startup-configuration.md#8-停机重启和保留数据)。

## 工作原理

```mermaid
flowchart LR
    A[选中图层并输入指令] --> B[千问或本地规划器]
    B --> C[校验工具、参数和依赖]
    C --> D[用户核对并确认]
    D --> E[后台逐步执行]
    F[手动编辑] --> G[图层工具]
    E --> G
    G --> H[保存新版本和素材引用]
    H --> I[画布刷新与历史回退]
```

在百炼模式下，文生图会把提示词发给万相。生成修图计划时，后端把指令、画布尺寸、图层名称等元数据和可用工具描述发给千问，规划请求不包含原图像素。后端只执行已注册并通过校验的操作。两处同时编辑同一版本时，后提交的操作会收到冲突提示。

| 模块 | 主要职责 | 代码入口 |
| --- | --- | --- |
| 浏览器工作区 | React 19、TypeScript、Vite 7、Konva 10，管理画布、工具面板和 PNG 导出 | [frontend/src](frontend/src) |
| 服务端 | Java 21、Spring Boot 4、Spring Security，处理登录、作品归属与画布版本 | [web](backend/src/main/java/com/yuli/yulight/web) · [editor](backend/src/main/java/com/yuli/yulight/editor) |
| 模型与工具 | Spring AI 接入千问，万相生成素材，手动操作与 Agent 共享工具定义 | [provider](backend/src/main/java/com/yuli/yulight/provider) · [agent](backend/src/main/java/com/yuli/yulight/agent) · [tool](backend/src/main/java/com/yuli/yulight/tool) |
| 任务与持久化 | PostgreSQL 17 存储账号、版本和任务。SSE 推送进度，浏览器定时同步状态。Flyway 管理表结构。 | [job](backend/src/main/java/com/yuli/yulight/job) · [迁移脚本](backend/src/main/resources/db/migration) |
| 图片存储 | 本地目录、私有 S3 兼容存储或腾讯云 COS。浏览器通过登录后的同源 API 加载素材。 | [asset](backend/src/main/java/com/yuli/yulight/asset) |

## 从源码运行

准备 JDK 21、Maven 3.6.3 或以上版本（推荐 3.9）、Node.js 24 和 PostgreSQL 17。先[创建数据库和应用角色](docs/startup-configuration.md#31-检查工具与准备空库)。新库启动时由 Flyway 自动迁移，无需导入旧版 `yulight-init.sql`。

下面的 PowerShell 7.2+ 示例在本机启动演示模式。直接运行 Java 时需要在启动进程中设置环境变量，根目录的 `.env` 供 Compose 使用。

```powershell
$env:YULIGHT_DB_URL = 'jdbc:postgresql://127.0.0.1:5432/yulight'
$env:YULIGHT_DB_USERNAME = 'yulight'
$env:YULIGHT_DB_PASSWORD = Read-Host '数据库密码' -MaskInput
$env:YULIGHT_USERNAME = 'editor'
$env:YULIGHT_PASSWORD = Read-Host '编辑器初始密码' -MaskInput
$env:SERVER_ADDRESS = '127.0.0.1'
$env:YULIGHT_PROVIDER = 'mock'
$env:YULIGHT_STORAGE_LOCAL_ROOT = Join-Path (Get-Location).Path 'data\assets'
mvn -f backend/pom.xml spring-boot:run
```

另开一个终端，在项目根目录启动前端。访问 [Vite 工作区](http://127.0.0.1:5173)，用上面配置的账号登录。

```powershell
$env:VITE_API_TARGET = 'http://127.0.0.1:8080'
npm --prefix frontend ci
npm --prefix frontend run dev
```

### 配置和升级

- 默认加载[公共配置](backend/src/main/resources/application.yml)和[开发配置](backend/src/main/resources/application-dev.yml)。切换到[生产配置](backend/src/main/resources/application-prod.yml)时设置 `SPRING_PROFILES_ACTIVE=prod` 并提供三个数据库环境变量。模型和存储凭据应由运行环境注入。
- 直接运行后端时默认初始化用户名为 `admin`，上面的示例和 Compose 使用 `editor`。`YULIGHT_PASSWORD` 仅为尚未设置密码的账号初始化密码哈希。升级旧库时按原大小写填写历史用户名，多个账号可逐一启用。
- 更换模型、服务地址或图片存储前，请阅读[百炼配置](docs/startup-configuration.md#51-使用百炼文生图和千问规划)和[素材存储配置](docs/startup-configuration.md#52-使用私有-s3-兼容存储)。改变存储配置不会自动搬迁已有素材。

## 测试与打包

```sh
npm --prefix frontend ci
npm --prefix frontend test
npm --prefix frontend run build
mvn -f backend/pom.xml package
```

Maven 在检测到 `frontend/dist/index.html` 后，会将页面与 API 打包到同一个 JAR。保留后端环境变量并停止开发服务后，运行 `java -jar backend/target/yulight-editor-0.1.0-SNAPSHOT.jar`，从 [8080 端口](http://127.0.0.1:8080) 访问。

数据库和 HTTP 集成测试需要独立测试库。请在运行 Maven 前设置 `YULIGHT_EDITOR_TEST_JDBC`、`YULIGHT_EDITOR_TEST_USERNAME` 和 `YULIGHT_EDITOR_TEST_PASSWORD`。未配置测试 JDBC 地址时，相关用例会跳过。详见[开发测试](docs/startup-configuration.md#63-开发测试)。

[启动排障](docs/startup-configuration.md#7-常见启动故障) · [架构设计](docs/superpowers/specs/2026-12-11-java-ai-picture-editor-design.md) · [实施计划](docs/superpowers/plans/2026-12-11-java-ai-picture-editor.md)
