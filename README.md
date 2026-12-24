# Aola-Star-Lab

奥拉星怀旧资源整合网站，用来整合奥拉星怀旧游戏版本、攻略、文案等。项目使用 Spring Boot、Thymeleaf 和 JPA。

## 构建与启动

需要 JDK 17 或更高版本，以及 Maven 3.6.3 或更高版本。项目没有 Maven Wrapper；请先安装 Maven，并确保 `JAVA_HOME` 指向 JDK。以下命令在项目根目录的 Windows PowerShell 中执行：

```powershell
java -version
mvn -version # 确认 Maven 使用的 Java 也是 17 或更高版本
mvn test
mvn package
```

首次启动时，应用会自动确保固定内置管理员账号存在，不依赖 `ADMIN_USERNAME` 或 `ADMIN_PASSWORD` 环境变量：

- 管理员用户名：`aolaAdmin`
- 管理员密码：`aolaResource`
- 管理员验证码：`5aWl5ouJ5pif5oCA5pen6LWE5rqQ5pW05ZCI`

管理员登录必须同时提交用户名、密码和验证码；普通用户登录不要求验证码。密码只以 BCrypt 哈希形式保存。公开注册始终创建普通用户，不能创建或占用 `aolaAdmin`。以上是用户指定的固定弱凭据，仅适合当前约定场景，生产环境应尽快替换为更强且可轮换的认证方案。

默认监听端口为 8080，可运行 `mvn spring-boot:run` 或：

```powershell
java -jar .\target\aola-star-lab-1.0.0.jar
```

### 用户与密码规则

- 普通注册用户名为 3–40 位英文字母、数字或下划线；密码至少 8 个字符（Java 字符串长度），UTF-8 编码不超过 72 字节。
- 管理员账号由应用首次启动自动引导创建；如果固定用户名已被普通用户占用，应用启动会失败。

## 数据库与上传配置

应用使用 MySQL 8.0，主配置位于 `src/main/resources/application.yml`。默认服务器及账号与本机 `D:\Mind-Hub-main` 项目一致，数据库名为 `aola_lab`。数据库密码保存在本机 `config/mysql-local.yml`，该文件已被 Git 忽略，不应提交到版本库。相对路径以启动进程的工作目录为准，建议从项目根目录启动；在其他机器运行时，需自行提供同名本地配置文件或设置环境变量。

首次使用前，确认连接的是目标 MySQL 服务器，并用有建库、建表权限的账号执行 [sql/aola_lab.sql](sql/aola_lab.sql)。例如，在已登录的 MySQL 客户端中：

```sql
source D:/Aola-Star-Lab-main/sql/aola_lab.sql;
```

脚本使用 `utf8mb4`，创建 `aola_lab` 和九张表；不会删除现有数据库或表，表已存在时会报错停止而不做兼容性检查。执行前请备份并核对目标库，切勿直接用于已有数据的迁移。管理员账号不包含在 DDL 中，首次启动应用时由应用自动创建。

可使用 `DB_URL`、`DB_USERNAME` 和 `DB_PASSWORD` 环境变量覆盖连接参数。MySQL 驱动已包含在项目依赖中；测试使用独立的 H2 内存数据库，不连接远程 MySQL。切换数据库不会自动迁移旧数据，请单独备份数据库及上传目录。

**表结构注意：**已关闭自动迁移（`spring.jpa.hibernate.ddl-auto: none`），应用启动不会自动创建或修改表结构，也不会自动重建外键，`DB_DDL_AUTO` 环境变量不再生效。部署前应备份并手动执行初始化和所需的升级脚本，包括实体使用的旧图片集合表；数据库缺少外键时，直接 SQL、其他系统或未覆盖的并发操作可能产生孤儿数据，应核查并按需恢复约束。

上传文件默认保存在工作目录下的 `./data/uploads`，可通过 `APP_STORAGE` 环境变量指定其他目录。腾讯云 COS 配置从 `./data/uploads/cos.yml` 加载；该文件已加入 Git 忽略规则，不应提交或复制到公开位置。配置项包括 `app.cos.enabled`、`bucket`、`region`、`secret-id` 和 `secret-key`。启用 COS 时必须提供有效凭据，否则应用启动失败；图片、视频和资源对象存入 COS，使用随机对象键，不生成公开对象直链。应用先执行内容/资源可见性校验，再由服务端 SDK 读取对象，因此 COS 桶应保持私有，并给子账号授予目标桶所需的最小上传、读取、删除权限。不要把密钥写入跟踪文件或日志；密钥若曾在聊天、代码提交或其他不受控位置暴露，应立即在腾讯云轮换。未启用 COS 时文件保存在本地，并通过经过权限检查的应用接口读取。单文件限制为 100 MB，整个 multipart 请求限制为 105 MB。

## 主要功能

- 用户注册、登录、最近登录记录；好友申请及接受。
- 发布、编辑博客或视频，选择公开、仅好友或仅自己可见；支持标签、搜索和筛选。博客可附一张 PNG、JPEG 或 WebP 图片，视频为 MP4，时长不得少于 30 秒，并按原文件 MD5 全局去重（同一视频不能重复上传）；编辑后需重新审核。视频时长检测依赖 `ffprobe`，可通过 `APP_FFPROBE_PATH` 指定路径（默认 `ffprobe`，需与 `APP_FFMPEG_PATH` 配套可执行）。
- 管理员审核内容、管理标签和资源目录，上传资源并控制其可见性。资源支持 PNG、JPEG、WebP、MP4、PDF、ZIP、EXE 和 APK。
- 已审核博客可评论；个人页面展示内容数量、最近评论和登录记录。
- QQ 群 @ 机器人：支持 QQ 官方开放平台机器人（默认推荐）和 OneBot（NapCat 等），检索站内已审核公开的帖子、文章、视频和攻略，经大模型整理后回复；回复不附带链接。
- 活动积分榜定时推送：活动期内每天 10:00、22:00 自动向配置的 QQ 群推送双dan活动积分榜前 10 名的用户名与积分。

## QQ 群机器人配置

机器人模块默认关闭，配置从 `./config/bot-local.yml` 加载（已加入 `.gitignore`，请从 `config/bot-local.example.yml` 复制，不要提交真实密钥）。`app.bot.channel` 选择接入通道：`official` 为 QQ 官方开放平台机器人，`onebot` 为 NapCat 等 OneBot v11 实现。

### 官方 QQ 机器人接入（推荐，channel: official）

1. 在 [QQ 开放平台](https://q.qq.com/) 注册并创建机器人，获取 `AppID` 与 `AppSecret`，事件订阅选择 WebSocket（不需要公网回调）；个人主体机器人一般只能加入本人管理的群。
2. 由群主/管理员把机器人添加到目标群，并在开放平台配置好沙箱群/群聊能力。
3. 在 `config/bot-local.yml` 中设置 `channel: official`、`official.app-id`、`official.app-secret`、`llm.api-key` 等并开启 `enabled: true`。
4. 启动应用。日志出现「QQ 官方机器人已启用」「QQ 官方机器人鉴权成功」后，在群里 @机器人 发送任意消息；当日志出现 `收到 QQ 官方群 @ 消息，检测到 group_openid=...` 时，把该值填入 `official.group-openid` 并重启。之后机器人只响应白名单 `group-openid` 群内 @ 它的消息。
5. 官方群聊被动回复有效期为 60 分钟、同一消息最多回复 5 次；代码会按 `msg_id` 去重并自动刷新 `access_token`，断线自动重连并尝试恢复会话。每名用户 8 秒冷却（`cooldown-seconds`），检索只返回审核通过且公开的内容。
6. 官方群聊纯文本不能包含 URL，因此机器人的提示词、降级结果和最终回复都会清理链接，仅给出标题/摘要并提示到站内搜索相关关键词；大模型不可用或未配置密钥时，会降级为站内相关标题与摘要列表。
7. 活动期内（2026-12-28 至 2027-01-10，含首尾当天）每天 10:00、22:00 自动向 `official.group-openid` 对应群推送「双dan活动积分榜」前 10 名（排名规则与网站活动排名一致，包含 0 分用户；仅当没有任何普通用户时发送暂无上榜提示）。由 `app.bot.ranking-announcement-enabled`（默认 `true`）和 `app.bot.ranking-announcement-cron`（默认 `0 0 10,22 * * *`，时区 Asia/Shanghai）控制。该消息为群聊**主动消息**：群主需在群机器人资料卡中打开「机器人主动在群聊内发言」开关（否则返回错误码 40034105 并记录告警日志），且受主动消息频控限制（单群 20 条/分钟、1000 条/天）；发送内容为纯文本，不含链接。OneBot 通道则直接向 `group-id` 指定群发送。

### OneBot 接入（备用，channel: onebot）

1. 在 NapCat / Lagrange.OneBot 等 OneBot v11 实现中启用正向 WebSocket 服务（默认示例地址 `ws://127.0.0.1:3001`），按需设置访问令牌。
2. 在 `config/bot-local.yml` 填写 `channel: onebot`、`onebot.ws-url`、`onebot.access-token`（如有）、`llm.api-key`、`llm.base-url`、`llm.model`、`group-id`、`public-url`，并将 `enabled` 设为 `true`。
3. 启动应用。机器人只响应白名单群号（`group-id`）内 @ 机器人的群消息；@ 机器人自身识别依据 OneBot 事件的 `self_id`，也可通过 `self-id` 固定指定。每名用户 8 秒冷却（`cooldown-seconds`），检索只返回审核通过且公开的内容。大模型不可用或未配置密钥时，会降级为站内相关标题与摘要列表（同样不包含链接）。

大模型使用 OpenAI 兼容的 `chat/completions` 接口（默认 DeepSeek：`https://api.deepseek.com/v1`，模型 `deepseek-chat`，可自行替换为其他兼容平台）。API Key 只在本地配置文件或环境变量中提供；如密钥曾在聊天、日志或版本库中暴露，应尽快到对应平台轮换。

1. **小号就是机器人**：OneBot 没有网页端“创建机器人”这一步，而是让一个真实 QQ 账号（小号）登录 NapCat / Lagrange.OneBot 等实现，由它收发群消息。把这个小号拉进群 `1082825670` 即可，群成员在群里 `@小号` 就是在 `@机器人`，程序会以小号身份在群里回复。
2. **安装并登录 NapCat**：到 NapCatQQ 的 GitHub Releases 下载 `NapCat.Shell.Windows.OneKey.zip`（自带 QQ，不用另装；旧版 QQ 可选 `NapCat.Shell.zip`）。解压到**无中文、无空格**的目录（如 `D:\NapCat`），运行 `NapCatInstaller.exe` 等待自动配置，再进入生成的 `NapCat.XXXX.Shell` 目录运行 `napcat.bat`，用**小号的手机 QQ**扫码登录。建议使用不常用的备用号，避免与主号互相挤下线或触发风控。
3. **开启正向 WebSocket 服务**：在 NapCat WebUI 的“网络配置”中新建“WebSocket 服务器”，Host 填 `0.0.0.0` 或 `127.0.0.1`，端口 `3001`，Token 可留空或自行设置；消息格式选数组或 CQ 码均可，程序两种都支持。若 NapCat 在 Docker 中，需映射端口并保证 `onebot.ws-url` 能访问到它。
4. **核对 `config/bot-local.yml`**：`onebot.ws-url` 默认 `ws://127.0.0.1:3001`，若设置了 Token 则填 `onebot.access-token`；`self-id` 留 `0` 时会自动从 OneBot 事件的 `self_id` 识别小号 QQ 号。
5. **启动应用**：日志出现“QQ 群机器人已启用，监听群号：1082825670”和“OneBot WebSocket 已连接”即接入成功。配置完成后重新打包或重启 JAR 生效。
6. **验证**：在群里发送 `@小号 蓝宝石怎么养成` 之类的消息，机器人仅响应白名单群内 `@小号` 的消息；普通聊天不会触发。每个用户 8 秒冷却。

### Linux 服务器安装 NapCat

> 注意：NapCat 上游已于 2026-11-12 清空仓库并删除全部 Release，原一键安装脚本 `nclatest.znin.net` 也已无法下载。下面的 Docker 镜像 tar 来自社区存档（原发布产物，附 SHA-256 校验），导入后无需访问 Docker Hub。

在服务器上确认架构并下载 `amd64` 镜像 tar（`uname -m` 为 `aarch64` 则换 `arm64`）：

```bash
uname -m
cd /opt
curl -L -C - -o napcat-docker-v4.18.42-amd64.tar \
  https://github.com/XueyuanPang-Google/NapCatQQ/releases/download/v4.18.42/napcat-docker-v4.18.42-amd64.tar
```

若服务器访问 GitHub 很慢，可在本地电脑下载后 `scp` 到服务器，或使用 GitHub 加速前缀。下载后必须校验 SHA-256：

```bash
echo "85e3fd02b58fd836a0177734b6ff77a896000bcfcf209b3b200d7e8b8452df7c  napcat-docker-v4.18.42-amd64.tar" | sha256sum -c -
sudo docker load -i napcat-docker-v4.18.42-amd64.tar
sudo docker images | grep napcat
```

导入后镜像名为 `mlikiowa/napcat-docker:v4.18.42`，启动容器（`--restart=always` 自动重启）：

```bash
sudo mkdir -p /opt/napcat/config /opt/napcat/qq
sudo chown -R $USER:$USER /opt/napcat
sudo docker run -d --name napcat --restart=always \
  -e NAPCAT_GID=$(id -g) -e NAPCAT_UID=$(id -u) -e TZ=Asia/Shanghai \
  -p 127.0.0.1:3001:3001 -p 127.0.0.1:6099:6099 \
  -v /opt/napcat/config:/app/napcat/config \
  -v /opt/napcat/qq:/app/.config/QQ \
  mlikiowa/napcat-docker:v4.18.42
sudo docker logs -f napcat
```

日志会显示 WebUI 地址与 token（端口 `6099`）。

- WebUI 只监听服务器本机时，从本地电脑通过 SSH 隧道访问：`ssh -L 6099:127.0.0.1:6099 用户@服务器IP`，再打开日志中的 WebUI 地址。
- 登录小号扫码后，在 WebUI「网络配置」新建「WebSocket 服务器」：**Docker 安装的 Host 填 `0.0.0.0`**，端口 `3001`，Token 留空，消息格式 `array`，保存并启用。
- 网站 JAR 与 NapCat 在同一台服务器时，`config/bot-local.yml` 的 `onebot.ws-url` 保持 `ws://127.0.0.1:3001`；`config/bot-local.yml` 不随 JAR 打包，需要在服务器的运行目录下另行创建（可复制 `config/bot-local.example.yml` 填写 DeepSeek 密钥与群号）。
- 用 `ss -lntp | grep 3001` 确认端口在监听；重启网站 JAR 后日志出现「OneBot WebSocket 已连接」即可。不要把 `3001` 或 `6099` 无鉴权直接暴露到公网。

## 局限

- 登录后才能访问内容和资源；公开内容指对有权限的已登录用户可见，并非匿名公开。资源是否可见由管理员控制。
- 文件类型校验依赖扩展名和文件头签名（EXE 为 MZ，APK 为 ZIP 签名），不验证安装包结构、有效性或安全性，也不进行恶意内容扫描；生产部署还需独立的安全检查、访问控制、备份和容量管理。
- 替换博客图片或视频后，旧文件目前不会自动清理，可能长期占用磁盘。由于并发更新和文件引用等问题，不能直接按旧记录删除；请在核对数据库引用、备份并停止相关写入后，由管理员谨慎清理孤儿文件。
- 自动更新表结构适合开发环境；生产环境应自行规划数据库迁移、凭据保护和备份恢复。
