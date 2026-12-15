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

PostgreSQL 17 保存账号、作品、版本和任务记录，素材文件保存到本地目录或私有 S3 存储。空库由 Flyway 自动执行当前的 V1–V6 迁移。根目录的 [yulight-init.sql](../yulight-init.sql) 是 V1–V4 的旧结构快照，特意复现旧库时才使用。已有库应保留 Flyway 历史，由后端接续迁移，升级前一起备份数据库和素材。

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
| 账号与注册 | 开发配置默认用户名为 admin，Compose 默认传入 editor。YULIGHT_PASSWORD 用于首次设定该账号的密码。自助注册默认关闭，开发示例通过 YULIGHT_REGISTRATION_ENABLED 显式开启。 |
| 模型 | YULIGHT_PROVIDER 默认 dashscope。启动前通过 DASHSCOPE_API_KEY 提供百炼密钥。 |
| 本地素材 | YULIGHT_STORAGE_TYPE=local。原生 Java 可用 YULIGHT_STORAGE_LOCAL_ROOT 指定路径，默认是工作目录下的 ./data/assets。Compose 固定容器目录 /app/data/assets。 |
| 队列与 Cookie | 直接运行 Java 时 YULIGHT_JOBS_ENABLED 默认 true。YULIGHT_SECURE_COOKIES 默认 false，本机 HTTP 沿用此值，HTTPS 部署时可设 true。当前 compose.yml 未透传这两个变量。 |

### 5.1 使用百炼文生图和千问规划

百炼同时提供文生图和修图计划。Compose 在根目录的 `.env` 中读取下面的配置，修改后运行 `docker compose up -d editor`。源码或 JAR 可在启动窗口设置同名环境变量并重启 Java，通过 `Read-Host -MaskInput` 输入 API Key。IDEA 在后端运行配置中设置这些变量。

~~~dotenv
YULIGHT_PROVIDER=dashscope
DASHSCOPE_API_KEY='替换为对应地域的 API Key'
YULIGHT_PROVIDER_BASE_URL=https://dashscope.aliyuncs.com
YULIGHT_PROVIDER_IMAGE_MODEL=wan2.7-image
YULIGHT_PROVIDER_CHAT_MODEL=qwen-plus
~~~

缺少 `DASHSCOPE_API_KEY` 时，后端会提示配置密钥并拒绝启动。将 API Key 保存在本机启动配置中。若使用北京业务空间专属域名，将 `YULIGHT_PROVIDER_BASE_URL` 改为对应的 HTTPS 根地址，例如 `https://<业务空间ID>.cn-beijing.maas.aliyuncs.com`，客户端会拼接接口路径。密钥的地域、业务空间权限和配额须与服务地址和模型匹配。 [百炼服务地址](https://help.aliyun.com/zh/model-studio/base-url)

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

当前新库应看到 1–6 的迁移记录均成功。

### 6.2 浏览器业务流程

1. 从同一个浏览器入口打开应用。注册开启时可点「注册账号」，成功后返回登录。账号须为 3–32 位，首位为英文字母或数字，可包含英文字母、数字、点、下划线和短横线。注册密码至少 8 个字符，且最多 72 个 UTF-8 字节。
2. 登录后上传一张小型 PNG 或 JPEG。确认「我的作品」出现作品、画布能显示图片。上传单文件上限 15 MB。
3. 在「AI 修图」输入「从右侧裁掉 10%，然后调亮 15%」，点击「生成编辑计划」。确认计划包含裁剪和亮度调整，点「确认并执行」后应显示「已完成」，画布修订更新。
4. 点「撤销」恢复上一版，再试「重做」及「导出 PNG」，确认可打开导出文件。
5. 在「文生图」输入「三色几何山谷」，选择 1 张并点击「生成图片」。等待生成任务完成，确认页面显示候选图，点击该图后可创建作品。
6. 编辑任务完成后重启后端，重新登录同一账号，确认作品、历史和素材仍可读取。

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

2026-12-15，在独立的 PostgreSQL 17.12 实例中运行 Maven 打包，36 项后端测试全部通过，包含数据库和 HTTP 集成用例。前端 6 项测试通过，生产构建成功。使用打包后的 JAR 和本地模拟模式，在 Edge 中验证了登录、生成 4 张候选图、预览和执行两步编辑、撤销、重做及导出 768 × 768 PNG。未运行 Docker Compose，也未连接真实百炼、S3 或 COS。

2026-12-11，在独立的 PostgreSQL 17.12 实例中验证 Maven 打包和 30 项后端测试，包含数据库与 HTTP 集成用例。前端 4 项测试通过，生产构建成功。启动打包后的 JAR，首页、健康接口、登录会话和 Flyway V1–V6 均通过检查。当前环境无 Docker CLI，Compose 启动步骤按配置核对。IDEA 界面、浏览器业务回归、真实百炼和 S3 未实跑。

## 配置来源

[.env.example](../.env.example) · [compose.yml](../compose.yml) · [Dockerfile](../Dockerfile) · [公共配置](../backend/src/main/resources/application.yml) · [开发配置](../backend/src/main/resources/application-dev.yml) · [生产配置](../backend/src/main/resources/application-prod.yml) · [后端构建](../backend/pom.xml) · [前端配置](../frontend/vite.config.ts)
