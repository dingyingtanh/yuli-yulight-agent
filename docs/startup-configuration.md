# 郁光 AI 图片编辑器启动与配置手册

首次体验时，可以用 Docker Compose 启动数据库和编辑器，图片保存在本地素材存储。开发时可以用 **PostgreSQL + Spring Boot + Vite**，让前后端分别运行。需要用一个进程同时提供网页和 API 时，先构建前端，再打包运行 JAR。三种方式均默认使用阿里云百炼。

| 启动方式 | 需要准备 | 浏览器入口 |
| --- | --- | --- |
| [Docker Compose](#2-docker-compose-启动) | Docker Engine 或 Docker Desktop、Compose v2 | [127.0.0.1:8080](http://127.0.0.1:8080) |
| [PowerShell / IDEA 源码开发](#3-windows-源码启动) | JDK 21、Maven、Node.js 24、PostgreSQL 17 | [127.0.0.1:5173](http://127.0.0.1:5173) |
| [单 JAR 运行](#4-构建并运行单-jar) | 构建需要 JDK 21、Maven、Node.js 24，运行需要 Java 21 和 PostgreSQL 17 | [127.0.0.1:8080](http://127.0.0.1:8080) |

## 1. 开始前

以下命令使用 PowerShell 7.2 或更新版本，从包含 `compose.yml` 的项目根目录执行。本文以百炼模式为例。仅试用工作区时，可将 `YULIGHT_PROVIDER` 改为 `mock`，跳过 API Key 的准备和输入步骤。该模式用本地示例图和规则解析器演示编辑流程。

首次构建需要能访问镜像、Maven 和 npm 的依赖源。启动前准备可调用 `wan2.7-image` 和 `qwen-plus` 的百炼按量付费 API Key，并确认后端能访问对应地域的百炼服务。启动顺序是 **PostgreSQL 可连接 → 后端完成 Flyway 迁移与账号初始化 → 访问网页 → 登录并验收**。 [获取百炼 API Key](https://help.aliyun.com/zh/model-studio/get-api-key)

- Windows 容器启动只需准备 Docker Desktop，安装后启动 Linux 容器引擎。 [Docker Desktop Windows 安装](https://docs.docker.com/desktop/setup/install/windows-install/)
- 源码启动请选择 JDK 21、Maven 3.9、Node.js 24 和 PostgreSQL 17。Maven 与 PostgreSQL 命令行工具需要在 `PATH` 中。 [OpenJDK 下载](https://learn.microsoft.com/zh-cn/java/openjdk/download) · [Maven 安装](https://maven.apache.org/install.html) · [Node.js 下载](https://nodejs.org/en/download) · [PostgreSQL Windows 安装](https://www.postgresql.org/download/windows/)

PostgreSQL 17 保存账号、作品、版本、素材目录、任务和用量记录，素材文件保存到本地目录或私有 S3 存储。新库可让 Flyway 在启动时执行 V1–V11，也可手动导入同一版本的完整初始化脚本。已有库由 Flyway 接续升级，升级前一起备份数据库和素材。 [完整初始化 SQL](../yulight-init.sql)

[V8 迁移](../backend/src/main/resources/db/migration/V8__version_timeline.sql) 给版本表增加可空的来源、工具、任务和步骤字段及查询索引，原有画布文档保持不变。新任务按运行记录分组。升级前已完成首步的任务可能缺少起点，仍可逐个查看和恢复已保存的版本。

## 2. Docker Compose 启动

### 2.1 准备配置

启动 Docker 后检查引擎与 Compose 命令。`docker version` 应显示 Server 信息。首次运行从模板复制配置，已有 `.env` 时直接编辑。

~~~powershell
docker version
docker compose version
if (-not (Test-Path -LiteralPath '.env')) {
    Copy-Item -LiteralPath '.env.example' -Destination '.env'
}
~~~

编辑项目根目录的 `.env`，设置数据库密码、首次登录密码和百炼 API Key。按实际情况填写下列值，凭据仅保存在本机。

~~~dotenv
YULIGHT_DB_PASSWORD='替换为数据库密码'
YULIGHT_USERNAME=editor
YULIGHT_PASSWORD='替换为编辑器登录密码'
YULIGHT_REGISTRATION_ENABLED=false
YULIGHT_HTTP_PORT=8080
YULIGHT_DB_PORT=5432
YULIGHT_PROVIDER=dashscope
DASHSCOPE_API_KEY='替换为对应地域的 API Key'
YULIGHT_STORAGE_TYPE=local
~~~

若本机已有服务监听 5432，可以在 `.env` 设 `YULIGHT_DB_PORT=5433`。变量只改变宿主机映射，容器内仍使用 `jdbc:postgresql://db:5432/yulight`。8080 被占用时，可设 `YULIGHT_HTTP_PORT=8081`，后续入口和健康检查也使用 8081。已有同名 PowerShell 环境变量可能覆盖 `.env` 中的值。 [Docker Compose 环境变量插值](https://docs.docker.com/compose/how-tos/environment-variables/variable-interpolation/)

### 2.2 启动与检查

先校验配置，返回成功后再启动服务。

~~~powershell
docker compose config --quiet
docker compose up -d --build
docker compose ps
docker compose logs --tail 100 editor
docker compose exec db pg_isready -U yulight -d yulight
~~~

Compose 会等 db 达到 healthy 再启动 editor。等后端启动完成后打开 [编辑器](http://127.0.0.1:8080)，用配置的用户名和首次登录密码进入。数据库接受连接后，再执行[启动验收](#6-启动验收)中的 HTTP 和功能检查。 [Compose 配置校验](https://docs.docker.com/reference/cli/docker/compose/config/)

首次初始化会把数据库密码应用到 PostgreSQL 角色，并为编辑器账号保存密码哈希。以后改 .env 中的 YULIGHT_DB_PASSWORD，需要同步修改已有库的角色密码。YULIGHT_PASSWORD 只给尚无密码的对应账号初始化，现有账号继续使用原密码。需要自助注册时，把 YULIGHT_REGISTRATION_ENABLED 改为 true，再运行 docker compose up -d editor 应用配置。

## 3. Windows 源码启动

### 3.1 检查工具与准备空库

~~~powershell
java -version
mvn -v
node -v
npm.cmd -v
psql --version
pg_isready -h 127.0.0.1 -p 5432
~~~

后端 POM 目标为 Java 21，应同时确认 java -version 和 mvn -v 显示 Java 21。README 要求 Maven 3.6.3 及以上，建议与容器构建保持一致使用 Maven 3.9。前端建议 Node.js 24，package.json 声明最低 Node.js 22.18。Windows 下用 npm.cmd 可直接运行 npm 命令。

若本机仍默认执行 Java 8，可在每个需要运行 Maven 或 Java 的 PowerShell 窗口切换到已安装的 JDK 21。若 mvn 未加入 PATH，可同步加入 Maven 的 bin。

~~~powershell
$env:JAVA_HOME = 'D:\jdk\jdk-21.0.2'
$env:Path = "$env:JAVA_HOME\bin;D:\apache-maven-3.6.3\bin;$env:Path"
java -version
mvn -v
~~~

启动 PostgreSQL 17 服务。仅在尚未创建应用角色和数据库时，使用有建角色、建库权限的管理员账号执行以下命令。createuser 会提示输入新角色密码，管理员连接也可能提示输入管理员密码。

~~~powershell
createuser -h 127.0.0.1 -p 5432 -U postgres --pwprompt yulight
createdb -h 127.0.0.1 -p 5432 -U postgres --owner=yulight yulight
~~~

若已创建角色或数据库，使用现有应用账号、数据库和密码，并先验证角色能实际连接。

~~~powershell
psql -h 127.0.0.1 -p 5432 -U yulight -d yulight -W -v ON_ERROR_STOP=1 -c 'SELECT current_database(), current_user;'
~~~

如果希望手动建表，在项目根目录以应用数据库角色对空库执行整份 SQL。图形化客户端也可以连接同一空库，使用 UTF-8 执行整个文件。脚本包含索引、外键、自增序列和 Flyway 迁移记录，导入后可直接启动应用。账号首次启用仍使用启动配置中的账号和密码。 [yulight-init.sql](../yulight-init.sql)

~~~powershell
psql -h 127.0.0.1 -p 5432 -U yulight -d yulight -W -v ON_ERROR_STOP=1 -f .\yulight-init.sql
~~~

也可使用已配置 .env 的 Compose，仅启动数据库。JDBC 端口使用 .env 中的宿主映射端口，数据库名称和用户名均为 yulight。 [PostgreSQL 17 的 psql 参数](https://www.postgresql.org/docs/17/app-psql.html)

~~~powershell
docker compose up -d db
~~~

### 3.2 启动 Spring Boot

公共配置在 `application.yml`，默认加载 `application-dev.yml`。如需使用 `application-prod.yml`，在启动前设置 `$env:SPRING_PROFILES_ACTIVE = 'prod'`，或在 IDEA 的 Active profiles 中填写 `prod`。生产配置从环境变量读取 `YULIGHT_DB_URL`、`YULIGHT_DB_USERNAME` 和 `YULIGHT_DB_PASSWORD`，请在启动前提供全部三项。

在 PowerShell 的后端窗口设置变量后运行。若使用了非默认 PostgreSQL 端口，请在 JDBC URL 中同步修改。使用已有数据库时，用户名和密码也替换为该库的应用账号。

~~~powershell
$env:YULIGHT_DB_URL = 'jdbc:postgresql://127.0.0.1:5432/yulight'
$env:YULIGHT_DB_USERNAME = 'yulight'
$env:YULIGHT_DB_PASSWORD = Read-Host '数据库密码' -MaskInput
$env:SPRING_PROFILES_ACTIVE = 'dev'
$env:SERVER_ADDRESS = '127.0.0.1'
$env:YULIGHT_REGISTRATION_ENABLED = 'true'
$env:YULIGHT_PROVIDER = 'dashscope'
$env:DASHSCOPE_API_KEY = Read-Host '百炼 API Key' -MaskInput
$env:YULIGHT_STORAGE_TYPE = 'local'
$env:YULIGHT_STORAGE_LOCAL_ROOT = Join-Path (Get-Location).Path 'data\assets'
$env:PORT = '8080'
mvn -f backend/pom.xml spring-boot:run
~~~

上面的示例将服务绑定到 127.0.0.1，并开放自助注册。用注册方式首次登录时，另取一个用户名，例如 local-editor。开发环境默认初始化用户名为 admin，若要登录该账号，在启动前设置 YULIGHT_PASSWORD。相对存储路径取决于 Java 进程的工作目录，示例使用绝对路径，便于在 IDEA、Maven 和 JAR 之间复用同一目录。

**IDEA 启动。** 将 backend/pom.xml 导入为 Maven 模块，Project SDK 和运行配置的 JRE 均选 JDK 21。运行主类 com.yuli.yulight.YulightApplication，classpath 选择后端模块，工作目录选择项目根目录。在本地 Run Configuration 中填写与上面一致的环境变量，包括 `DASHSCOPE_API_KEY`，或从已设置环境变量的进程启动 IDEA。根目录的 `.env` 用于 Compose，直接运行 Java 时需显式提供这些变量。

### 3.3 启动 Vite

另开一个 PowerShell 窗口，在项目根目录运行以下命令。若后端通过 PORT 使用其他端口，同步修改 VITE_API_TARGET。

~~~powershell
$env:VITE_API_TARGET = 'http://127.0.0.1:8080'
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run dev -- --strictPort
~~~

打开 [开发工作区](http://127.0.0.1:5173)，使用注册或初始化账号登录。Vite 会把同源的 /api 请求转发给后端。可在第三个窗口检查代理和注册开关。

~~~powershell
Invoke-RestMethod 'http://127.0.0.1:5173/api/v1/health'
Invoke-RestMethod 'http://127.0.0.1:5173/api/v1/auth/options'
~~~

## 4. 构建并运行单 JAR

先完成第 3.1 节并在 JAR 启动窗口设置第 3.2 节的后端环境变量。若已运行源码后端，按 Ctrl+C 释放端口，可直接在同一窗口沿用这些变量。从项目根目录先构建前端，Maven 才会检测到 `frontend/dist/index.html` 并将前端资源放入 JAR。

~~~powershell
npm.cmd --prefix frontend ci
npm.cmd --prefix frontend run build
mvn -f backend/pom.xml clean package
jar tf backend/target/yulight-editor-0.1.0-SNAPSHOT.jar |
    Select-String 'BOOT-INF/classes/static/index.html'
~~~

使用同一数据库和素材目录。以下示例在本机运行，明确关闭注册，并用于初始化有密码的 editor 账号。

~~~powershell
Remove-Item Env:SPRING_PROFILES_ACTIVE -ErrorAction SilentlyContinue
$env:SERVER_ADDRESS = '127.0.0.1'
$env:YULIGHT_REGISTRATION_ENABLED = 'false'
$env:YULIGHT_USERNAME = 'editor'
$env:YULIGHT_PASSWORD = Read-Host '编辑器登录密码，首次初始化时使用' -MaskInput
java -jar backend/target/yulight-editor-0.1.0-SNAPSHOT.jar
~~~

打开 [编辑器](http://127.0.0.1:8080)并执行验收，此时网页和 API 均由 Spring Boot 提供。升级已有账号时，将 YULIGHT_USERNAME 设为历史用户名原样，并为尚无密码的账号在启动时补齐密码。若两个历史用户名仅大小写不同，登录时保留原有大小写。

## 5. 可选配置

| 配置 | 变量与默认行为 |
| --- | --- |
| PostgreSQL | 非容器运行时显式提供 YULIGHT_DB_URL、YULIGHT_DB_USERNAME、YULIGHT_DB_PASSWORD。Compose 内固定数据库和用户名为 yulight，密码从 .env 传入。 |
| HTTP 与代理 | Compose 用 YULIGHT_HTTP_PORT，非容器后端用 PORT，默认均为 8080。开发前端用 VITE_API_TARGET 指向后端。 |
| 本地主体抠图 | 默认启用。开发启动或前端构建前设置 `VITE_CUTOUT_ENABLED=false` 可隐藏入口。已打包的 JAR 需要重新构建前端再打包。已保存的主体和背景仍按普通图片层打开。 |
| 框选编辑 | 默认在编辑器服务内处理。开发启动或前端构建前设置 `VITE_REGION_ENABLED=false` 可隐藏整个入口。后端独立控制外发，`YULIGHT_REGION_CLOUD_ENABLED` 默认为 `false`。 |
| 账号与注册 | 开发配置默认用户名为 admin，Compose 默认传入 editor。YULIGHT_PASSWORD 用于首次设定该账号的密码。自助注册默认关闭，开发示例通过 YULIGHT_REGISTRATION_ENABLED 显式开启。 |
| 模型 | YULIGHT_PROVIDER 默认 dashscope。启动前通过 DASHSCOPE_API_KEY 提供百炼密钥。 |
| 本地素材 | YULIGHT_STORAGE_TYPE=local。原生 Java 可用 YULIGHT_STORAGE_LOCAL_ROOT 指定路径，默认是工作目录下的 ./data/assets。Compose 固定容器目录 /app/data/assets。 |
| 队列与 Cookie | 直接运行 Java 时 YULIGHT_JOBS_ENABLED 默认 true。YULIGHT_SECURE_COOKIES 默认 false，本机 HTTP 沿用此值，HTTPS 部署时可设 true。当前 compose.yml 未透传这两个变量。 |

「主体抠图」独立于 `YULIGHT_PROVIDER`。浏览器首次使用时从同源加载 [U²-NetP 模型](../frontend/src/cutout/u2netp.onnx) 和 ONNX Runtime Web 1.22.0，两个二进制文件共约 15 MiB，同一页面成功加载后复用。模型来源、散列及许可见[第三方说明](../frontend/public/assets/licenses/NOTICE.txt)。发布时保留完整的 `dist/assets`，包括 Web Worker、`.mjs`、`.wasm` 和 `.onnx`。浏览器无法运行 WebAssembly 时可手动修边。

识别、修边和下载主体均在浏览器内进行。只有采纳时才会向本站 `POST /api/v1/projects/{projectId}/cutouts`，请求体为原素材分辨率的单通道蒙版，每像素 1 字节，最多 16,000,000 字节。反向代理需能转发该大小的请求。服务端用本账号已存素材合成 PNG 并保存一个版本。无需新增数据库迁移或云端权限。

框选编辑复用已有的素材、任务和历史版本，无需额外迁移。生成候选时保存选框、原修订和独立的候选图片，回读 PNG 逐像素核对原图层选区外的颜色与透明度。只有「采纳候选」会改动作品，旧图仍可从历史版本找回。「放弃候选」会阻止再采纳，不删除存储中的素材。

### 5.1 使用百炼文生图和千问规划

百炼同时提供文生图和修图计划。Compose 在根目录的 `.env` 中读取下面的配置，修改后运行 `docker compose up -d editor`。源码或 JAR 可在启动窗口设置同名环境变量并重启 Java，通过 `Read-Host -MaskInput` 输入 API Key。IDEA 在后端运行配置中设置这些变量。

~~~dotenv
YULIGHT_PROVIDER=dashscope
DASHSCOPE_API_KEY='替换为对应地域的 API Key'
YULIGHT_PROVIDER_BASE_URL=https://dashscope.aliyuncs.com
YULIGHT_PROVIDER_IMAGE_MODEL=wan2.7-image
YULIGHT_PROVIDER_CHAT_MODEL=qwen-plus
YULIGHT_REGION_CLOUD_ENABLED=false
~~~

缺少 `DASHSCOPE_API_KEY` 时，后端会提示配置密钥并拒绝启动。将 API Key 保存在本机启动配置中。若使用北京业务空间专属域名，将 `YULIGHT_PROVIDER_BASE_URL` 改为对应的 HTTPS 根地址，例如 `https://<业务空间ID>.cn-beijing.maas.aliyuncs.com`，客户端会拼接接口路径。密钥的地域、业务空间权限和配额须与服务地址和模型匹配。 [百炼服务地址](https://help.aliyun.com/zh/model-studio/base-url)

#### 可选的万相框选重绘

仅配置百炼密钥不会开启云端框选。管理员需使用北京地域 HTTPS 地址、`wan2.7-image` 和已启用的后台任务，显式设置 `YULIGHT_REGION_CLOUD_ENABLED=true` 后重启后端。Mock 服务不会显示万相入口。关闭时改回 `false` 并重启，已采纳版本和本地编辑仍可用。已经发出的请求无法撤回。

- 每次生成前，用户都要查看原图并确认传输范围和费用。服务端将所选图层的完整原素材重新编码为无原文件元数据的 JPEG，连同原图像素坐标下的选区外接框和指令发送至北京百炼。包括框外、画布外和被其他图层遮挡的部分。其他图层不外发。
- 限不含透明像素的原图，每边 240–8000 像素，宽高比 1∶8 至 8∶1。为保持相同输出尺寸，面积限 768² 至 2048² 像素。应用限制替换指令最多 2000 字。返回尺寸不符时拒绝合成。详见[万相交互式编辑参数](https://help.aliyun.com/zh/model-studio/wan-image-generation-and-editing-api-reference)。
- 每次只请求一张，按[北京地域公开价](https://help.aliyun.com/zh/model-studio/wan2-7-image)估算约 0.20 元，实际以账单为准。每账号跨作品同时最多 1 个排队或运行中的云端框选任务，北京时间每日最多 5 次。入队即计数，取消、失败、结果未知或放弃均不退还。额度与实际计费分开计算。
- 关闭窗口或刷新后，重新打开同一修订、同一图层可查看最近的候选。响应丢失时点「查询记录」。取得任务编号后只查询原任务，临时断线也不重发图片。提交结果不明或持票查询满 30 分钟时进入「待核对」。先核对百炼记录，再决定是否结束核对并另行提交。

### 5.2 使用私有 S3 兼容存储

预先创建私有 bucket，授权应用读、写和删除素材对象。设置下列变量并重启对应进程。使用 AWS 默认服务地址时可留空 ENDPOINT，指定 S3 兼容服务地址后会启用 path-style。ACCESS_KEY 和 SECRET_KEY 应成对配置，两项都留空时使用 AWS SDK 默认凭证链。

~~~dotenv
YULIGHT_STORAGE_TYPE=s3
YULIGHT_STORAGE_BUCKET=yulight-assets
YULIGHT_STORAGE_REGION=us-east-1
YULIGHT_STORAGE_ENDPOINT=
YULIGHT_STORAGE_ACCESS_KEY=
YULIGHT_STORAGE_SECRET_KEY=
~~~

切换存储前先迁移对应素材对象并核对作品能读到原图。数据库中的素材引用继续使用原对象键，修改存储类型本身不会复制对象。

### 5.3 使用腾讯云 COS

直接运行 Java 时，设置 `COS_CLIENT_HOST`（如 `https://cos.ap-guangzhou.myqcloud.com`）、`COS_CLIENT_REGION` 和 `COS_CLIENT_BUCKET`（包含 APPID 后缀的完整桶名）。用 `YULIGHT_STORAGE_ACCESS_KEY` 和 `YULIGHT_STORAGE_SECRET_KEY` 提供凭据。`YULIGHT_COS_FOLDER` 指定新素材的相对目录，默认是 `yulight-assets`。

只要 `COS_CLIENT_HOST` 非空，就会优先使用 COS。需要改回本地或常规 S3 存储时，先清空该变量。当前 Compose 配置只透传常规 S3 和本地存储选项。

### 5.4 配置多人用量

右上角「账号用量」供每个登录账号自查。管理汇总默认关闭。部署者可用 `YULIGHT_USAGE_ADMINS` 指定已启用的管理员账号，多个账号用逗号分隔，填写账号原名。管理员可查看按账号汇总的用量及盘点结果。普通账号仅能读取自己的数据。

| 环境变量 | 启用或填写后的行为 |
| --- | --- |
| `YULIGHT_USAGE_MODEL_ENFORCED=true` | 拦截超额的文生图和修图规划。默认关闭。 |
| `YULIGHT_USAGE_GENERATION_DAILY_LIMIT=20` | 每账号每天 20 张文生图请求额度。按请求张数计入，重新提交新任务时再次占用，继续查原任务不重复占用。 |
| `YULIGHT_USAGE_PLAN_DAILY_LIMIT=30` | 每账号每天最多 30 次模型规划。调整已有方案的参数和执行本地步骤不计入。 |
| `YULIGHT_USAGE_STORAGE_ENFORCED=true` | 按账号拦截超额的新增文件。默认关闭。已有作品仍可打开、导出，复用既有素材不会增加已用字节。 |
| `YULIGHT_USAGE_STORAGE_LIMIT_BYTES=1073741824` | 每账号 1 GiB。以实际写入的文件字节计量，历史版本和候选中保留的素材也占用空间。 |
| `YULIGHT_USAGE_IMAGE_COST_CNY`、`YULIGHT_USAGE_REGION_COST_CNY` | 文生图和框选重绘每张图的人民币估算单价。 |
| `YULIGHT_USAGE_PLAN_INPUT_COST_CNY_PER_MILLION`、`YULIGHT_USAGE_PLAN_OUTPUT_COST_CNY_PER_MILLION` | 规划模型输入和输出每百万 Token 的人民币估算单价。 |

额度按北京时间自然日计算，万相框选仍采用原有每日 5 次、同时 1 次的限制。费用从升级后登记的提交开始统计，已提交而金额未确认的记录会单独提示。按供应商返回的张数或 Token 数量与配置单价估算，实际收费以供应商账单为准。模拟供应商计为 0 元。 [百炼图像模型价格](https://help.aliyun.com/zh/model-studio/wan2-7-image)

启用存储限额前，先由管理员在「按账号汇总」为有旧素材的账号分批盘点，通过本地文件大小或对象存储元数据补齐字节数。待盘点对象会单独计数。开启限额后，容量已满或仍有待盘点对象的账号无法新增文件。模型提交前检查剩余空间，候选保存时再核对实际大小。若候选返回时容量不足，模型调用仍可能产生费用。

修改这些配置后重启编辑器。将两个 `ENFORCED` 开关设为 `false` 可恢复新增操作，清空管理员名单可关闭汇总入口。统计记录继续保留。

## 6. 启动验收

### 6.1 服务与数据库

~~~powershell
$studioUrl = 'http://127.0.0.1:8080' # Vite 开发模式改为 5173，其他端口按实际配置填写
Invoke-RestMethod "$studioUrl/api/v1/health"
Invoke-RestMethod "$studioUrl/api/v1/auth/options"
~~~

健康接口返回 HTTP 200，JSON 为 {"status":"ok"}，证明 Web 服务能查询数据库。注册状态应与当前配置一致。使用 Compose 时，可查迁移版本，原生 PostgreSQL 则用应用账号在 psql 中执行同一条查询。

~~~powershell
docker compose exec db psql -U yulight -d yulight -v ON_ERROR_STOP=1 -c 'SELECT version, description, success FROM public.flyway_schema_history ORDER BY installed_rank;'
~~~

当前新库应看到 1–7 的迁移记录均成功。

### 6.2 浏览器业务流程

1. 从同一个浏览器入口打开应用。注册开启时可点「注册账号」，成功后返回登录。账号须为 3–32 位，首位为英文字母或数字，可包含英文字母、数字、点、下划线和短横线。注册密码至少 8 个字符，且最多 72 个 UTF-8 字节。
2. 登录后上传一张小型 PNG 或 JPEG。确认「我的作品」出现作品、画布能显示图片。上传单文件上限 15 MB。
3. 在「AI 修图」输入「从右侧裁掉 10%，然后调亮 15%」，点击「生成编辑计划」。打开「预览与调整」，对比前后效果，把亮度改为 8% 并「保存为新草案」。确认计划显示 8% 且作品修订号不变。点击「确认并执行」后应显示「已完成」，画布修订增加两次。
4. 点「撤销」恢复上一版，再试「重做」及「导出 PNG」，确认可打开导出文件。
5. 在「文生图」输入「三色几何山谷」，选择 2 张并点击「生成图片」。在排队或生成时刷新，确认能接续进度。任务已经完成时可通过「最近生成」找回结果。
6. 重新登录同一账号，打开「文生图」→「最近生成」。选中记录，检查提示词和两张候选图。点「复用提示词」后应回填原描述和数量，且不会创建新任务。
7. 重新打开这条记录，试用「加入当前画布」与「新建作品」。换另一账号登录，确认看不到原账号的生成记录和作品。
8. 在「图层与工具」中重命名图层并复制，移动副本，检查原层位置。移除副本，撤销，刷新后检查图层名称和顺序。
9. 用作品名旁的铅笔图标重命名，在「我的作品」输入部分名称。搜索、清空和加载更多时，画布应保持原作品。刷新后应恢复上次选中的作品，即使它不在第一页。
10. 拖动角点缩放，按 Esc 取消，检查修订号不变。再拖动一次，松手后只增加一个修订。撤销、重做后拖到中心看吸附线，缩小视图并拖动圆点旋转，将不透明度调到 50%。
11. 锁定图层后刷新，确认不能移动、发起该层的 AI 编辑或裁剪画布。解锁后选择「裁剪图层」和 1:1，拖动选框并应用。检查所选素材改变，画布尺寸不变。
12. 复制图层，选择「裁剪画布」和 3:4。确认后检查两层相对位置保持不变，导出的 PNG 与新画布尺寸一致，不含选框和参考线。若已有旧版作品，检查首次打开、编辑、撤销回原始记录和再次导出。
13. 用带透明区域的图片作底图，叠加旋转后的半透明图层，再隐藏另一层。检查「我的作品」缩略图和「导出 PNG」均只包含可见内容。点导出按钮旁的箭头，在「导出设置」中调整宽高，检查比例锁定和恢复原尺寸。
14. 预览并下载浏览器支持的格式。核对文件大小、像素尺寸、PNG 和 WebP 的透明区域、JPEG 的填充底色。调节质量后再下载，确认修订号未变。浏览器不支持的格式应置灰。
15. 在本地演示模式下输入「右侧裁掉 10%，再从左侧裁掉 10%」。预览时将第一步宽度改为原图的一半，确认提示第 2 步越界并禁止保存。重置后取消，不应新增作品版本。另一窗口先改名后，本窗口的旧计划应无法另存或确认。
16. 在新作品上完成一次两步 AI 编辑。打开「历史版本」，应看到当前标记、同一任务的两步和最初的画布。选择最初的画布，拖动「左右对比」的分隔线。关闭再打开，修订号应保持不变。
17. 选择「恢复此版本」并确认，刷新后撤销一次，应回到两步编辑完成后的画布。再试「回到任务前」，确认预览的是整次任务开始前的画布，取消时作品应保持不变。
18. 对任意版本点「另存副本」，改名后保存。确认新作品从修订 1 开始，原作的修订、画布和历史均不变。另一窗口先编辑原作时，旧窗口的恢复应提示冲突。其他账号不能读取或恢复该作品的版本。
19. 在「图层与工具」对一张背景清晰的商品图点「主体抠图」。确认首次打开才加载模型。尝试擦除、恢复、撤销修边和纯色预览，下载「透明 PNG」，检查透明区域与主体边缘。取消后作品修订号应保持不变。
20. 再次打开，选择另一件作品的图片作背景，采纳后原图层隐藏，背景在主体下方，历史仅多一条「主体抠图」。刷新后撤销一次应恢复原画布。另一个窗口先改名时，过期的抠图不得覆盖新修订。
21. 保持云端开关关闭，在「图层与工具」选择「框选编辑」，确认没有「万相重绘」。框住纯色背景上的小图案，点「消除」「生成候选」，对比前后效果。刷新后从原图层找回候选并放弃，修订号和原图应不变。
22. 用已加载作品的另一张素材做框选替换，采纳后历史只增加一条。撤销、重做并核对图层位置。另一窗口改名后，旧窗口的采纳应被拒绝。用独立测试库运行 `RegionCloudIntegrationTest` 验证模拟供应商、并发额度和断线恢复，常规验收无需启用真实云端开关。
23. 在「素材库」上传 PNG，搜索原文件名，设为收藏并填写分类。刷新后按分类与收藏查找。将同一素材加入当前作品，再用它新建作品，并确认两件作品分别使用该素材。已有旧图层可通过「存入素材库」手动收录。
24. 在测试环境中，用普通账号和已指定的管理员分别打开「账号用量」。普通账号只应看到自己。管理员可以盘点一批旧素材。用模拟供应商验证文生图和规划触顶后返回 429。启用存储额度后验证上传触顶返回 507，并确认原作品仍可打开。

### 6.3 开发测试

~~~powershell
mvn -f backend/pom.xml test
npm.cmd --prefix frontend test
npm.cmd --prefix frontend run build
~~~

需要运行 PostgreSQL 和 HTTP 集成测试时，先准备独立测试库和可创建 schema 的测试账号，再为 Maven 窗口设置以下变量。未设置测试 JDBC 地址时，相关数据库用例会跳过。HTTP 集成用例显式使用 Mock，真实模型验收走上面的浏览器流程。

~~~powershell
$env:YULIGHT_EDITOR_TEST_JDBC = 'jdbc:postgresql://127.0.0.1:5432/yulight_test'
$env:YULIGHT_EDITOR_TEST_USERNAME = 'yulight_test'
$env:YULIGHT_EDITOR_TEST_PASSWORD = Read-Host '测试库密码' -MaskInput
mvn -f backend/pom.xml test
~~~

## 7. 常见启动故障

| 现象 | 检查和处理 |
| --- | --- |
| UnsupportedClassVersionError 或 release version 21 not supported | 同时核对 java -version 与 mvn -v。将两者切换到 JDK 21，IDEA 的运行 JRE 也需同步。 |
| 地址已被占用 | 用 Get-NetTCPConnection -State Listen -LocalPort 5432,8080,5173 查看。Compose 改宿主映射端口，原生应用改 PORT，Vite 可追加 --port 5174。联动更新对应 URL 和代理。 |
| 数据库连接拒绝或密码错误 | 先用 pg_isready 查监听，再用 psql 的显式 TCP 参数验证角色、库名与密码。Compose 内走 db:5432，宿主工具走 127.0.0.1 和映射端口。 |
| 后端提示必须配置 DASHSCOPE_API_KEY | 在实际启动后端的环境中填写百炼 API Key，然后重启。IDEA 使用运行配置，Compose 使用项目根目录的 .env。 |
| Flyway 校验失败、提示缺表或历史不匹配 | 核对 JDBC 指向的库、flyway_schema_history 和迁移文件。先保留数据库及素材备份，再根据实际库版本处理。 |
| Vite 页面能开，API 返回 502 | 先测后端 health，核对 VITE_API_TARGET，必要时把 localhost 改成 127.0.0.1，重启 Vite。 |
| 打开 JAR 的 8080 出现 404 | 检查 JAR 是否包含 BOOT-INF/classes/static/index.html。重新构建 frontend/dist，再执行 Maven clean package。 |
| 登录失败、注册入口缺失或写请求 403 | 通过 /api/v1/auth/options 核对注册状态。确认账号已初始化或注册成功，使用同一入口重新登录，避免在 localhost 与 127.0.0.1 间切换。API 调试时保留会话 Cookie，登录前请求 /api/v1/auth/csrf，按返回的 headerName 附带令牌，登录后写操作前重新取令牌。 |
| 上传失败或重启后图片空白 | 核对格式、尺寸和大小。单边最大 8192 像素，总面积最大 1600 万像素。确认启动前后使用同一素材目录、数据卷或 S3 bucket，应用具备读写权限。 |
| 生图卡住或计划不可用 | 先确认 Worker 已启用，再查 editor 或后端日志。百炼模式核对密钥、地域、权限、模型和配额，遇到「待核对」先确认供应商任务状态再决定是否重试。 |

### 首次登录返回 401

如果健康接口返回 200、登录接口返回 `INVALID_CREDENTIALS`，先确认使用的是已设置密码的应用账号。开发配置和生产配置的默认账号是 `admin`，Compose 默认传入 `editor`。若初始化时密码为空，后端只创建一个暂时无法登录的账号记录。

继续使用当前后端所连的数据库。如果要首次启用 `admin`，在原后端的 PowerShell 窗口按 Ctrl+C 停止服务，保留已有数据库和存储变量，再运行以下命令。

~~~powershell
$env:YULIGHT_USERNAME = 'admin'
$env:YULIGHT_PASSWORD = Read-Host '为 admin 设置登录密码' -MaskInput
mvn -f backend/pom.xml spring-boot:run
~~~

用 IDEA 启动时，在当前 Java 运行配置中填写相同的两个环境变量并重启后端。如果前端仍在运行，直接刷新原页面，用 `admin` 和刚设置的密码登录。该方式只初始化尚无密码的账号，已有密码的账号仍使用原密码。

## 8. 停机、重启和保留数据

~~~powershell
docker compose stop        # 暂停运行，保留容器
docker compose up -d       # 恢复运行，并应用 .env 变更
docker compose down        # 移除容器和网络，保留项目命名卷
~~~

日常停机用 stop 或不带卷删除参数的 down。Compose 的 database 卷保存 PostgreSQL，assets 卷保存本地素材。执行备份时先暂停应用写入，再备份数据库和素材，尤其是在升级或把项目搬到另一台机器之前。源码和 JAR 运行时分别在 Vite 和 Java 窗口按 Ctrl+C，数据库服务可按需保留。 [Compose down 的卷保留规则](https://docs.docker.com/reference/cli/docker/compose/down/)

自带 PostgreSQL 客户端时，可用如下命令备份数据库，并在相近时点复制素材目录或备份 S3 对象。源端口按实际数据库或 Compose 映射配置填写。 [PostgreSQL 17 的 pg_dump 参数](https://www.postgresql.org/docs/17/app-pgdump.html)

~~~powershell
New-Item -ItemType Directory -Path '.\backup' -Force | Out-Null
$backupFile = ".\backup\yulight-$(Get-Date -Format 'yyyyMMdd-HHmmss').dump"
pg_dump -h 127.0.0.1 -p 5432 -U yulight -d yulight -W -Fc -f $backupFile
~~~

## 验证记录

2026-12-16，多人用量管理通过前端 87 项、后端 114 项测试，无跳过。生产构建和隔离模板 JAR 打包成功。用独立 PostgreSQL 17 验证 V9→V11 升级、并发额度、费用估算、按账号汇总及旧对象盘点。打包版在 Edge 通过 320 像素宽幅及权限检查，使用本地存储和模拟供应商。

2026-12-16，独立素材库通过前端 87 项、后端 106 项测试，无跳过。用独立 PostgreSQL 17 验证全新建库和 V8→V9 升级。打包版在 Edge 中通过旧图层补录、上传、搜索、收藏、分类、跨作品复用以及重复点击、响应丢失和旧修订保护。窄屏、主体抠图和框选编辑回归均通过。测试使用本地模拟供应商和本地素材存储。

2026-12-16，框选编辑通过前端 87 项、后端 100 项测试，无跳过。生产构建及隔离配置的 JAR 打包成功。独立 PostgreSQL 17、Mock 服务和无界面 Edge 下核对了选区内外像素、候选恢复与放弃、采纳、历史、双窗口冲突和网络响应丢失。模拟供应商覆盖未授权、每日限额、跨作品并发、查询超时用原任务编号恢复、未知状态不重发。确认页仅在本机模拟，整图无法加载时不可确认。未连接现用数据库或调用真实模型。详见[第 9 步验收记录](superpowers/plans/2026-12-15-yulight-editor-roadmap.md)。

2026-12-16，本地抠图通过前端 82 项、后端 71 项测试，无跳过。生产构建及独立目录中的 JAR 打包成功，打包使用仓库原始配置模板。独立 PostgreSQL 17、Mock 服务和无界面 Edge 下，五张自制样图均完成本地推理。开发模式和 JAR 各连续抠图两次，两个大文件各请求一次。验证了加载失败后手动修边、中途取消、放大平移、透明主体导出、两种换底、图层与历史、响应丢失后重试、双窗口冲突和窄屏。集成测试显式禁用 COS 地址，避免覆盖测试目录设置。未调用云端模型或连接现用数据库。

2026-12-16，[主体分离与框选编辑实验](superpowers/specs/2026-12-16-selection-evaluation.md)使用五张自制样图验证本地 U²-NetP 和北京百炼万相 2.7。获授权的五次请求各返回一张，按公开价估算合计 1 元，未核对账单。前端 68 项测试、生产构建及独立 PostgreSQL 17、Mock 服务和无界面 Edge 回归通过。实验依赖独立安装，不影响现有应用启动和工具列表。

2026-12-16，完成历史版本时间线。前端 54 项、后端 65 项测试通过，无跳过，生产构建和 JAR 打包成功。在独立 PostgreSQL 17 上验证 V1–V8 全新建库和带旧快照的 V7 结构升级。使用 Mock 服务和无界面 Edge 验证历史对比、恢复后刷新及撤销、跨页任务回退、另存副本、重复提交、丢失响应后的重试、双窗口冲突与账号隔离。未连接现用数据库或真实百炼。

2026-12-15，完成计划预览和参数调整后，前端 46 项、后端 60 项测试通过，无跳过。生产构建和 JAR 打包成功。使用独立 PostgreSQL 17、Mock 服务和无界面 Edge，核对调整前后的亮度像素、草案与原计划隔离、逐步撤销、连续裁剪范围、重复点击和网络恢复。两个窗口之间的过期草案无法保存或执行。未连接现用数据库或真实百炼。

2026-12-15，完成多格式导出和合成缩略图后，前端 36 项、后端 57 项测试通过，无跳过。生产构建和 JAR 打包成功。使用独立 PostgreSQL 17、Mock 服务和无界面 Edge，验证 PNG、JPEG、WebP 的输出尺寸、文件类型、底色、透明度与大小，检查侧栏合成、窄屏、刷新、重复点击、跨窗口更新和退出登录后取消下载。未连接现用数据库或真实百炼。

2026-12-15，完成自由变换和可视化裁剪后，前端 30 项、后端 57 项测试通过，无跳过。生产构建和 JAR 打包成功。使用独立 PostgreSQL 17、Mock 服务和无界面 Edge，验证旧版作品编辑与撤销、缩放和旋转、中心吸附、锁定、透明度、图层与画布裁剪、请求被拒后保留选框，以及 PNG 像素一致性。未连接现用数据库或真实百炼。旧历史保留原格式，新快照使用版本 2，回退时需保留兼容的读写和渲染能力。

2026-12-15，完成图层和作品管理后，前端 17 项、后端 47 项测试全部通过，生产构建和 JAR 打包成功。使用独立 PostgreSQL 17、Mock 服务和 Edge，验证图层增删改、逐步撤销、作品搜索与分页、跨窗口改名冲突和断线恢复。未连接现用数据库或真实百炼。

2026-12-15，完成生成历史与任务恢复后，使用独立 PostgreSQL 17 测试库验证 Flyway V1–V7，40 项后端测试和 12 项前端测试均通过。前端生产构建及 Maven 打包成功。使用打包后的 JAR、本地模拟模式和 Edge，验证了刷新、离线完成后重连、历史候选图复用、分页与账号隔离。未连接真实百炼或现用数据库。

2026-12-15，在独立的 PostgreSQL 17.12 实例中运行 Maven 打包，36 项后端测试全部通过，包含数据库和 HTTP 集成用例。前端 6 项测试通过，生产构建成功。使用打包后的 JAR 和本地模拟模式，在 Edge 中验证了登录、生成 4 张候选图、预览和执行两步编辑、撤销、重做及导出 768 × 768 PNG。未运行 Docker Compose，也未连接真实百炼、S3 或 COS。

2026-12-11，在独立的 PostgreSQL 17.12 实例中验证 Maven 打包和 30 项后端测试，包含数据库与 HTTP 集成用例。前端 4 项测试通过，生产构建成功。启动打包后的 JAR，首页、健康接口、登录会话和 Flyway V1–V6 均通过检查。当前环境无 Docker CLI，Compose 启动步骤按配置核对。IDEA 界面、浏览器业务回归、真实百炼和 S3 未实跑。

## 配置来源

[.env.example](../.env.example) · [compose.yml](../compose.yml) · [Dockerfile](../Dockerfile) · [公共配置](../backend/src/main/resources/application.yml) · [开发配置](../backend/src/main/resources/application-dev.yml) · [生产配置](../backend/src/main/resources/application-prod.yml) · [后端构建](../backend/pom.xml) · [前端配置](../frontend/vite.config.ts)
