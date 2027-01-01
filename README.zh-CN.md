# fkl-hub

[English](README.md) · **简体中文**

Frontend-Killer 桌面端枢纽（desktop hub）——一个桌面应用（原生窗口 + 内嵌 Chromium 大屏幕 UI），集成了：

- **FK Guard**——启动、停止并守护本地 Frontend-Killer（FK）服务
- **设备 Agent**——通过 [`fkl-sdk`](https://github.com/fansmall2008/fkl-sdk) 连接 FK 实例，探测 RetroArch 及其核心，缓存游戏文件 / BIOS，并在本机启动游戏
- **大屏幕模式 v2**——全屏主题化游戏浏览器与启动器（由 FK 旧版大屏幕模式迁移而来），带环境设置对话框，以及按系统 / 平台 / 游戏解析的核心与 BIOS 配置

原名 `fkl-agent`；在合并守护进程（FK-Guard）后，仓库更名为 `fkl-hub`。

## 仓库结构

| 路径 | 说明 |
| --- | --- |
| `pom.xml` | 父级 Maven POM（Java 17；模块 `hub-ui`、`hub-agent`、`hub-app`） |
| `hub-ui/` | 大屏幕模式 v2 的 Web 资源（HTML/CSS/JS/主题包），由 hub-agent 的回环服务器提供 |
| `hub-agent/` | Agent 核心库：通过 `fkl-sdk` 连接 FK、RetroArch 探测、核心扫描、缓存、启动解析、回环 UI 服务器 |
| `hub-app/` | 桌面外壳：FK-Guard 进程管理器、环境设置、大屏幕窗口（Swing + FlatLaf + JCEF） |
| `bin/fkl-hub.bat` / `bin/fkl-hub.sh` | Tomcat 风格通用包的启动脚本（同一目录在 Windows 与 Linux 上均可运行） |
| `build-hub.bat` / `build-hub.sh` | 构建 Tomcat 风格通用包（`bin/` + `app/` + `fk/` + 可选 `runtime/` + zip / tar.gz） |
| `release-hub.bat` / `release-hub.sh` | 通过 `gh` CLI 发布 GitHub Release（`fansmall2008/fkl-hub`）并上传构建好的包 |
| [`docs/agent-api-v1.md`](docs/agent-api-v1.md) | Agent API v1 契约副本（唯一权威源位于 FK 主仓库与 [`fkl-sdk`](https://github.com/fansmall2008/fkl-sdk)） |

## 状态

- [x] M0——仓库骨架、契约 v1 副本（含控制通道增量）与多模块布局
- [x] M1——Agent 核心：配置存储、FK 配对与心跳、RetroArch 探测、核心扫描、游戏 / BIOS 缓存与启动；桌面外壳已与 Agent 打通，具备三组环境设置（FK 连接 / RetroArch / 游戏模式）
- [x] M2——FK 控制通道：SSE 指令流、按指令启动、结果回传；FK 侧新增游戏模式「在设备上运行」对话框（设备选择、指令状态轮询）、游戏服务指令列表 / 控制通道状态、心跳上报可玩系统 / 当前运行游戏以及管理端指令接口
- [x] M3——大屏幕模式 v2：JCEF（jcefmaven）无边框全屏外壳，支持 F11 切换全屏 / 窗口；回环 UI 服务器（127.0.0.1 随机端口 + 启动令牌）；声明式主题包（`default` + 示例 `arcade`，支持 `extends`，主题不含 JS）；Steam / 本地游戏浏览；浏览器内设置（主题、可玩系统、本地游戏、JSON 导出 / 导入）；按系统 / 平台 / 游戏继承的核心与 BIOS 配置；环境设置中的主题与显示器下拉框可实时推送到正在运行的大屏幕 UI；以及直接启动进入大屏幕（`--bigscreen` / `bigscreen.autostart`）。当 JCEF 不可用或设置了 `-Dhub.bigscreen.browser=browser` 时，回退到系统浏览器
- [x] 自动更新——基于 GitHub Releases 检查并安装 fkl-hub 自身（自替换脚本 + 重启，保留 `fk/` 数据与配置，并从安装包补齐缺失的 FK 内核 jar / `data/rules` / `data/themes`，不覆盖已有文件）以及随包的 FK 内核 jar（`webGamelistOper-*.jar`，替换前备份、失败自动回滚；尚无 FK jar 时安装到 `<appBase>/fk`，并仅在缺失时从 `<ver>-jar.zip` 合并 `data/rules` / `data/themes`）；包含启动时自动检查、主窗口按钮、托盘菜单项、设置中的启动开关、「补齐本地组件」修复操作与 `--check-updates` CLI
- [ ] M4——清理、打包与文档

## 构建

需要 JDK 17 与 Maven。必须先将 `fkl-sdk` `0.2.0` 安装到本地 Maven 仓库（在 `fkl-sdk` 检出目录中执行 `mvn install`）。

```
mvn test
mvn package
```

`build-hub.bat`（Windows）/ `build-hub.sh`（Linux）还要求 FK 工作副本（本仓库的上级目录）中存在 `target\webGamelistOper-<version>.jar`，并在 `<fk-root>/distribution/fkl-hub/` 下生成 Tomcat 风格通用包。同一份目录在 Windows（`bin\fkl-hub.bat`）与 Linux（`bin/fkl-hub.sh`，通过 `sh bin/fkl-hub.sh` 或 `bash bin/fkl-hub.sh` 启动）上都能运行：两个脚本都会根据自身位置定位包根目录，优先使用 `runtime/<os>-<arch>/` 下的内置运行时，其次 `JAVA_HOME`，最后 `PATH` 上的 `java`；除使用 `--with-runtime` 构建（为构建平台生成 jlink 运行时）外，均要求 Java 17+。

JCEF 原生 Chromium 包不存放在仓库中：首次启动大屏幕时，jcefmaven 会下载并解压到 `<home>/cache/jcef`（对应当前操作系统 / 架构）。



```
distribution/fkl-hub/fkl-hub-0.1.0-universal/           可直接运行的目录（bin + app + fk）
distribution/fkl-hub/fkl-hub-0.1.0-universal.zip        （Windows 构建，两个平台均可运行）
distribution/fkl-hub/fkl-hub-0.1.0-universal.tar.gz     （Linux 构建，两个平台均可运行）
```

## Linux 发行版

在各 Linux 发行版上运行通用包的步骤相同（启动脚本是纯 POSIX `sh`，应用是平台无关的 JAR，因此包内没有任何依赖特定发行版的内容）：

1. 解压：`tar -xzf fkl-hub-<version>-universal.tar.gz`
2. 安装 Java 17+（若包使用 `--with-runtime` 构建则可跳过此步）
3. 运行 `sh bin/fkl-hub.sh`——在桌面会话的终端中执行；若通过 SSH 启动，需先导出下文的显示环境变量。

只有 Java 的安装命令因发行版而异：

| 发行版 | 安装 Java 17+ | 备注 |
| --- | --- | --- |
| Debian / Ubuntu / Mint | `sudo apt install -y openjdk-17-jre` | |
| RHEL / Rocky / Alma / CentOS Stream / Fedora | `sudo dnf install -y java-17-openjdk` | 不要只安装 `java-17-openjdk-headless`——它缺少 X11/Swing 库，GUI 无法启动 |
| Arch / Manjaro | `sudo pacman -S jre17-openjdk` | |
| openSUSE | `sudo zypper install java-17-openjdk` | |
| Alpine（musl） | `apk add openjdk17-jre` | 仅支持 JAR：`--with-runtime` 生成的 jlink 运行时基于 glibc，无法在 musl 上运行；不支持 JCEF 大屏幕模式 |

各发行版之间确实存在差异的地方：

- **桌面会话**——fkl-hub 是 Swing GUI，需要图形会话（X11 或 Xvfb）。在无头服务器上，只运行 FK 内核（`fk/webGamelistOper-<version>.jar`，Web UI 端口 8080）并在浏览器中访问即可。
- **通过 SSH 启动 GUI**——先导出图形会话环境：`DISPLAY=:0`、`XDG_RUNTIME_DIR=/run/user/<uid>`、`DBUS_SESSION_BUS_ADDRESS=unix:path=/run/user/<uid>/bus` 以及 `XAUTHORITY`（GNOME Wayland：`/run/user/<uid>/.mutter-Xwaylandauth.*`；XFCE/MATE 等 X11 桌面通常只需 `DISPLAY=:0` 与 `~/.Xauthority`）。
- **CJK 字体**——精简安装（裸 Arch、服务器版）可能缺少 CJK 字体，导致 Swing UI 中的中文显示为方块；请安装 `fonts-noto-cjk`、`wqy-zenhei` 或等效字体。
- **防火墙**——要从局域网访问 FK Web UI，需放行 8080 端口：Ubuntu/Debian 使用 `ufw`（`sudo ufw allow 8080/tcp`），RHEL/Fedora/openSUSE 使用 `firewalld`（`sudo firewall-cmd --add-port=8080/tcp`）。
- **架构与 glibc**——JAR 与架构无关，但 Java 必须与 CPU 匹配（`x86_64` / `aarch64`）；JDK 17 要求 glibc ≥ 2.17（CentOS 7、Ubuntu 18.04 及更新版本均可）。`--with-runtime` 包只包含构建平台的运行时。

## 自动更新

fkl-hub 会检查 GitHub Releases 上自身与 FK 内核（`webGamelistOper-*.jar`）的更新，并按需安装：检查 → 用户在更新对话框中确认 → 下载 → 替换 → 重启。不会静默安装任何内容。

更新源（可在 `guardian.properties` 中配置）：

| 组件 | GitHub 仓库 | 选择的资产 |
| --- | --- | --- |
| fkl-hub | `fansmall2008/fkl-hub` | `fkl-hub-<version>-windows-x64.zip` / `fkl-hub-<version>-linux-<arch>.tar.gz`；回退为 `fkl-hub-<version>-universal.zip`（Windows）/ `fkl-hub-<version>-universal.tar.gz`（Linux） |
| FK 内核 | `fansmall2008/Frontend-Killer` | `<version>-jar.zip`（优先）或 `webGamelistOper-<version>.jar` |

- 入口：启动 3 秒后的后台自动检查（可在设置中关闭或设置 `update.auto.check=false`，仅提示、绝不安装）、主窗口的「检查更新」按钮以及托盘菜单中的「检查更新」项。对话框会列出当前 / 最新版本、发行说明、本地 FK 组件（内核 jar / `data/rules`）状态，并可安装 FK 内核和 / 或 fkl-hub。
- FK 内核更新：若 FK 正在运行则先停止，把旧 jar 备份到 `<home>/backups/fk/<name>.<timestamp>.bak`，替换为新 jar（支持文件名变化，并相应更新 `guardian.properties` 中的 `fkJar`；会修复失效的 `fk.dir` / `fkJar` 设置），仅在缺失时从 `<ver>-jar.zip` 合并 `data/rules` / `data/themes` 并创建数据目录骨架，若之前 FK 在运行则重启它；若新版本健康检查失败，则回滚到旧 jar（然后重启）。当本地尚无 FK jar 时，内核会安装到已配置且有效的 `fk.dir` 或 `<appBase>/fk`（按需创建）。
- fkl-hub 自更新（仅限 jpackage 打包的应用，开发运行或脚本 / 通用包运行不支持）：下载并校验平台包到 `<home>/update/staging-<timestamp>`，停止 FK，写入应用脚本（Windows 为 `<home>/update/apply-update-<timestamp>.ps1`，Linux 为 `.sh`，日志位于 `<home>/update/update.log`），以分离进程启动它后退出。脚本会等待旧进程结束，替换应用文件但保留 `fk/` 数据、配置、缓存与日志，然后仅在缺失时从包内 `fk/` 合并本地组件（不存在内核 jar 时补齐内核 jar；`data/rules`、`data/themes` 中尚不存在的文件；数据目录骨架——绝不覆盖已有文件，且绝不触碰 `data/database`），最后以原参数重新启动 fkl-hub；`<home>/update/restart-fk.flag` 标记会让新进程自动重启 FK。在脚本 / 通用包运行模式下，对话框会提示你手动下载并替换程序文件（包布局仍会被识别，用于暂存 / 修复校验）。
- 补齐本地组件：当本地 `fk/` 缺少内核 jar 和 / 或 `data/rules` 时，对话框会提供「补齐本地组件」按钮（仅打包应用可用），下载当前 fkl-hub 包，仅将缺失部分合并到 FK 目录且不覆盖任何内容，修复失效的 `fk.dir` / `fkJar` 设置并刷新主窗口——适用于 fkl-hub 已是最新但 FK 内核或规则被误删的情况。
- 无界面 CLI 检查：`fkl-hub --check-updates`（或 `java -jar hub-app-<version>.jar --check-updates [--home=DIR] [--fk-dir=DIR]`）会为每个组件打印一行后退出，不启动 hub-agent，也不占用单实例锁。

`<home>/guardian.properties` 中的配置键：

| 键 | 默认值 | 说明 |
| --- | --- | --- |
| `update.auto.check` | `true` | 启动时后台检查更新 |
| `update.api.base` | `https://api.github.com` | GitHub API 基础地址 |
| `update.hub.repo` | `fansmall2008/fkl-hub` | 发布 fkl-hub 版本的仓库 |
| `update.fk.repo` | `fansmall2008/Frontend-Killer` | 发布 FK 内核版本的仓库 |
| `update.github.token` | （空） | 可选的 GitHub API 令牌（无需任何 scope）；可将 API 限额从 60 次/小时提升到 5000 次/小时 |

部分网络环境下，未认证的 GitHub API 访问会触发限流（HTTP 403）；此时对话框会报告错误，稍后可重试。在「检查更新」标签页输入令牌（保存为 `guardian.properties` 中的 `update.github.token`）可将限额提升到 5000 次/小时。

## 发布 fkl-hub

自动更新依赖 `fansmall2008/fkl-hub` 的 GitHub Releases，资产名称需遵循 `build-hub.bat` / `build-hub.sh` 的输出命名。发布新版本：

1. 在全部 8 处同步升级版本号——发布脚本会校验它们是否一致：`pom.xml`、`hub-ui/pom.xml`、`hub-agent/pom.xml`、`hub-app/pom.xml`、`GuardianApp.java`、`HubInfo.java`、`build-hub.bat`、`build-hub.sh`。
2. 先提交并推送到 `origin`（发布脚本会对远端默认分支打标签）。
3. 运行发布脚本（需要已通过 `gh auth login` 登录的 `gh` CLI）：
   - Windows：`release-hub.bat 0.2.0`——调用 `build-hub.bat` 构建，创建 Release `v0.2.0` 并上传 `<fk-root>/distribution/fkl-hub/` 中的 `fkl-hub-0.2.0-universal.zip`。
   - Linux：`./release-hub.sh 0.2.0`——调用 `build-hub.sh` 构建，创建 Release `v0.2.0` 并上传 `fkl-hub-0.2.0-universal.tar.gz`。

若 Release `v<version>` 已存在（例如由另一平台创建），脚本会把包上传到该 Release；同名的已有资产绝不会被覆盖。选项：`--skip-build`（复用已有包）、`--notes-file FILE`（自定义发行说明，默认使用 GitHub 自动生成的说明）、`--prerelease`、`--draft`。

## 相关仓库

- [fkl-sdk](https://github.com/fansmall2008/fkl-sdk)——Agent SDK 客户端库与协议契约
- [Frontend-Killer](https://github.com/fansmall2008/Frontend-Killer)——FK 主程序（实现 Agent API 的服务端）

## 许可证

[MIT](LICENSE)
