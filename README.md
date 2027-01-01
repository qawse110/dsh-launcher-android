# DshLauncher (Android)

单 APK 的 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（dsh）Android 启动器：
内置 Node.js aarch64 运行时与 Termux 工具链，通过官方 npm 包 `@deepseek-ai/dsh` 安装/更新 dsh，
并在设备本机直接启动 `dsh web`（`http://127.0.0.1:3080`），自带 WebView 界面。

**不需要 Termux、不需要外部 Node**；联网用于 npm 首次安装与后续更新，以及可选的 Magpie 在线安装与更新。

- 包名 `com.dsh.launcher` · 当前版本 **v4.36.0**（versionCode 336；修复安装后的 DSH PWA 只显示 forbidden：区分官方配对 non-owner 与自有设备 owner 会话，LAN 页可显式复制含临时令牌的所有者 HTTPS 登录链接；DSH 反代规范化 Host，不绕过 DSH 认证）
- 适配基线：**DSH 0.3.0-rc.4** · 内置 Node **24.24.0**（`^24.22.3 || >=26.13.1`）；版本信息统一在 `app/src/main/assets/dsh-runtime.json`，由 Kotlin 与安装脚本共同读取
- 架构：AGP 9.5.3 / Kotlin(Compose 插件) 2.5.0 / Gradle 9.9.3 · JDK 21 · minSdk 24 / targetSdk 28 / compileSdk 37.2（buildTools 37.0.0）

## 目录

- [特性概览](#特性概览)
- [架构：最小脚本干预，能力插件化](#架构最小脚本干预能力插件化)
- [内置插件](#内置插件)
- [构建](#构建)
- [安装与运行](#安装与运行)
- [桌宠模式（兼容 Codex 桌宠）](#桌宠模式兼容-codex-桌宠)
- [实机验证](#实机验证)
- [已知限制](#已知限制)
- [设置中的 Magpie：在线安装与可选 DSH 接入](#设置中的-magpie在线安装与可选-dsh-接入)
- [Miuix 全界面迁移（当前源码）](#miuix-全界面迁移当前源码)
- [文档索引](#文档索引)
- [发布](#发布)


---

## 特性概览

| 领域 | 能力 |
|---|---|
| **运行时** | 内置 Node **24.24.0** aarch64（Termux nodejs-lts 重建、含 `node:sqlite`）+ Termux bash/coreutils/apt；显式配置 CA bundle 供 Node OpenSSL 4 使用 |
| **安装** | 官方 npm 安装/更新 `@deepseek-ai/dsh` + `dsh plugin` 装配内置插件（非源码克隆）；首次安装前可勾选经验证的在线预装插件（默认不选，在线获取而不进入 APK）；Magpie 不随首装、不写入 APK，改在启动器「设置」主动在线安装与更新 |
| **启动** | 打开即自动引导（解压→安装→适配→启动 web）；本机 Android 11 arm64 实测首次冷启动约 18–21 秒，就绪自动进 WebUI；启动后再次返回应用秒开 |
| **启动器 UI** | 状态优先工作台，原生页面统一采用 [Miuix](https://github.com/compose-miuix-ui/miuix) 风格：跟随系统浅/深色与壁纸取色（旧系统回退品牌色）、单一主 CTA、快捷工具、实时进度与运行环境健康胶囊；终端/WebView 等专用视图保留专用实现 |
| **界面** | 内嵌 WebView（Chromium）；0.3 的进程级 token 从 `logs/web.log` 提取并用于首次认证换持久 cookie；服务就绪探测接受 HTTP 401；加载时显示品牌连接页，失败显示可重试/返回启动器的错误卡；重试重新换取入口令牌，渲染进程异常可自动重建页面；网页附件/图片输入接入系统文件选择器 |
| **语音** | 双 TTS：系统引擎（离线）/ Edge 在线语音（微软神经音色，零依赖实现） |
| **悬浮窗** | 状态条 + 桌宠动画双样式；普通服务 + 无障碍双通道保活 |
| **插件化适配** | 能由插件实现的功能一律下沉为独立插件；APK 只打包运行期 JS、清单和必要资源，不含插件源码、测试、sourcemap 与文档 |
| **环境** | apt/dpkg 原生可用；Termux 环境自动准备（幂等） |
| **远程访问** | 默认关闭。局域网固定 `.local:3090` mDNS + TCP 中继；FRP 远程访问仅 frpc、只转发本机 DSH，支持 TCP / HTTPS+https2http 双入口，首次按需在线下载校验官方 frpc，可粘贴/导入 frpc TOML/INI 配置子集；认证与配对沿用 DSH 官方远程连接 |

## 架构：最小脚本干预，能力插件化

启动器对 dsh 本体的干预遵循一条原则：

> **凡能在 Cordis 插件运行时实现的功能，一律做成独立内置插件，走官方 `dsh plugin --profile web add` / bundle patch 通道；脚本只保留 Node 模块加载期与 WebView 引导期无法被插件替代的必要修复。**

逐项审计见 [`docs/plugin-conversion-audit.md`](docs/plugin-conversion-audit.md)（对 `stub-dsh.mjs` 全部 12 处补丁给出「保留 / 移除 / 插件化」三向结论与证据）。

**流水线**（`DshFlow` 统一驱动，主界面与命令控制台共用）：

```
APK assets
  ├─ node/  termux-bootstrap.zip    → 解压、makeUnwritable（W^X）、Termux 环境准备
  ├─ install-dsh.mjs                → npm 安装/更新 @deepseek-ai/dsh + dsh plugin 装配内置插件
  ├─ stub-dsh.mjs                   → Android 兼容修复（仅剩加载期/引导期必需项，幂等）
  ├─ extra-plugins/…                → 内置插件源（随 APK 同步，装配进 web profile）
  └─ web-launcher.sh.tpl            → 可重现的 web 启动环境（TermuxEnv 单源渲染）
        │
        ▼
files/.dsh/profiles/web ──cordis 装配──▶ dsh web @ 127.0.0.1:3080 ◀── WebView/浏览器
```

**脚本职责边界**：

| 脚本 | 职责 | 是否改写 dsh 本体 |
|---|---|---|
| `install-dsh.mjs` | 官方 npm 安装/更新 + `dsh plugin` 装配 | 否（官方通道） |
| `stub-dsh.mjs` | 加载期/引导期修复（native 模块顶替、CJS 盲区、HTML shim、PTC worker Android 环境白名单） | 是，当前 8 处必需项（带版本/锚点校验与审计） |
| `fs-register/loader/promises-compat` | Node `--import` 会话级兼容层（SELinux 禁硬链接） | 否 |
| `tpkg.sh` | `apt install` 失败时的 deb 手动兜底 | 否（Termux 层） |
| `web-launcher.sh.tpl` | web 进程启动环境 | 否 |

## 内置插件

经官方 `dsh plugin --profile web add` 装配到 `files/.dsh/profiles/web`（bundle 层），
默认装配 **5 个**随包插件（4 个平台基础插件 + 1 个顾问界面补丁），随 dsh 升级自动保持，不被启动器补丁破坏：

| 插件 | 作用 |
|---|---|
| `dsh-web-mobile` | Web 界面移动端适配（官方包名由 `@dsh-external/dsh-mobile-nav` 改名；v3.4.1 支持 DSH 0.3.0-rc.4） |
| `dsh-net-proxy` | 网络代理配置 |
| `dsh-status-bridge` | dsh 运行状态桥接到悬浮窗/通知（本地 HTTP :3190） |
| `dsh-android-links` | 在 dsh HOME 创建 `sdcard → /storage/emulated/0` 符号链接，让工作区目录浏览器直达 SD 卡（**零 dsh 文件改动**，替代旧源码补丁） |
| `@dsh-external/dsh-advisor-mobile-patch` | 顾问插件 1.2.0 的窄屏界面补丁：修复设置项单字竖排和横向溢出，优化提示词编辑与触控尺寸（不修改上游源码） |

**移动端适配升级**：旧随包 `dsh-mobile-nav@0.1.9` 是上游改名重构前的快照；现内置官方 npm `dsh-web-mobile@3.4.1`（MIT，明确适配 DSH 0.3.0-rc.4）的运行期文件，来源与完整性见升级验收记录。该包改名后不在 `@dsh-external` 作用域，且宿主/客户端由旧单导航脚本扩展为抽屉手势、键盘/安全区、返回层级和会话删除路由等。原位升级由 `RETIRED_BUILTINS` 先调用官方 `dsh plugin remove` 注销旧 `link:`，确认后清理旧目录，再装配新包，避免双启用或影响用户自装插件。

**顾问移动端补丁（v4.24.0 起内置）**：针对上游 `@yjh051108/dsh-advisor@1.2.0`（提交 `b517dda3c393bbec93aef8780c53d8298124f0d4`）单独制作 [dsh-advisor-mobile-patch](app/src/main/assets/extra-plugins/dsh-advisor-mobile-patch/README.md)。在 360×686 真机实测，上游只让「介入方式」换行，默认顾问模型、默认思考强度、默认提示词三行的说明列被压成 0px，变成单字竖排，行高膨胀至 840/1078/690px，控制组还超出容器 6px。本补丁仅在顾问 DOM 存在且视口 ≤620px 时挂载一份作用域样式，让设置行换行、控制组占整行、取消内联固定宽度并将 select/input/按钮触控高度提升到 44px，不修改上游代码、不接触模型或凭据。目标是上游界面兼容补丁，不替代顾问安装；模型菜单 pane、工具调用行、状态胶囊等需真实模型/会话的界面未在本轮真机验证。在隔离的真实 DSH 0.3.0-rc.4 + 上游顾问 1.2.0 环境中（Headless Edge 360×686、DPR 3），经官方 `dsh plugin add link:` 装入本补丁后实测：三行说明列由 0px 恢复为 311px，根总高由 4032.5px 降到 1848.5px，根 scrollWidth=clientWidth=323px，SELECT/INPUT/提示词操作按钮高度由 32/32/30px 提升到 44px，CDP 真实触摸「新建预设…」成功进入草稿态；移除补丁重启后样式节点消失、全部指标恢复上游原貌。以上为隔离桌面移动视口结果。**真机已补齐验收**：最终 debug 经启动器完整重装配为 5/5 内置插件成功，在 SHARP 803SH／Android 11／arm64 的真实 WebView 360×686/DPR3 上实测根高由 4013.88px 降至 1829.88px、文案列 247/311/311/311/311/311px、`scrollWidth=clientWidth=323`、SELECT/INPUT/提示词操作按钮44px、开关52×32px；真实 ADB 触摸「新建预设…」进入新草稿，随后恢复内置默认且未保存。经手机插件面板真实触摸禁用并干净重启后样式节点消失、指标完全恢复手机基线（根高4013.88px、溢出6px、控件30–32px、开关36×20px）；再次启用后样式自动重挂载并恢复修好布局。测试用顾问开关已关闭。页签/工具的模型相关界面未验证。该补丁随 v4.24.0 正式发布，不包含在已发布的 v4.23.0 正式 APK 中。

**已退役（v4.14.0）**：`dsh-vision`（可选视觉工具，SDK/模型接入不是核心启动必需）、`dsh-super-injector`（运行时注入器；仅用于第三方扩展开发，普通会话不需要）。同时停止提供依赖该 injector 的 `routing-suite` 特殊安装通道；独立的 `router-preset` 思维模式路由预设仍随包保留，在线扩展区仍可通用安装合规的 DSH 插件。若用户曾通过旧特殊通道安装 routing-suite，其扩展不会被静默卸载，但升级后失去随包 injector，需要自行提供上游兼容的构建。

**已退役（v4.13.0）**：`dsh-llm-codebuddy`（小众第三方 Provider、维护面大且缺真实凭据验收）、`dsh-provider-headers`（宿主空壳，0.3 上游已原生支持 provider `headers`，兼容层无需再为归因开关改写 `llm-pi-ai`）。原位升级只注销指向本应用 `files/plugins/` 的旧链接并删除随包目录，保留用户自行安装的同名插件；历史 profile patch 的退役条目会被清理。

## 构建

```sh
# 在项目根放 signing/release.keystore（或设置 DSH_KEYSTORE_FILE/DSH_KEYSTORE_PASS）
./gradlew assembleRelease        # 或 assembleDebug
```

- 签名：release 使用外部/解密的 `DSH_KEYSTORE_FILE` 与 `DSH_KEYSTORE_PASS`（CI 来自 GitHub Secrets）；源码树不再跟踪 keystore、不提供硬编码密码，也不自动生成或回写签名密钥。缺 keystore 的本地构建仍回退 debug 签名（仅开发）。
- 正式签名密码只从环境变量 `DSH_KEYSTORE_PASS` 或 GitHub Secrets 读取，仓库不提供默认值；缺少密码的正式签名构建会直接失败。
- ⚠️ 已知权衡：公开签名密钥意味着任何人都能用相同签名构造"升级"包——该风险（P0-2）与「出库换新钥」决策记录在 [`docs/architecture-optimization-plan.md`](docs/architecture-optimization-plan.md)。

## 安装与运行

```sh
adb install -r app/build/outputs/apk/release/app-release.apk
# 触发一键引导（幂等：重复执行会跳过已完成的步骤）
adb shell am start -n com.dsh.launcher/.ConsoleActivity --ez dsh true
# 等待控制台输出 “OK 4/4 dsh web started (http://127.0.0.1:3080)”
adb shell am start -n com.dsh.launcher/.MainActivity   # 或直接点应用图标
```

- 主界面主动作「打开 DeepSeek Harness」进入内嵌 WebView；填写 API Key（设置 → 添加 API Key）后即可对话。从 WebView 按系统返回键会回到启动器而不是退回桌面。
- Android 11+ 首次启动仍自动引导「所有文件访问」；其余高影响授权不再连锁弹出：主界面「运行环境」中用文字标出 Node / Termux / 存储 / 悬浮窗 / 无障碍 / 电池优化状态，点琥珀色项目按需授权，先启动核心无需逐项同意。
- 运行/启动中时主界面底部显示低强调的「停止本地服务」，点击需二次确认；离线或首次安装时不显示。
- 日志：应用私有目录 `files/dsh-flow.log`（引导流程）、`files/dsh-web.log`（web 进程）。
- 部分 ColorOS 设备从 `/sdcard` 安装 APK 会遇到 FUSE 上下文问题：先推到 `/data/local/tmp/` 再 `pm install -r`。
- 环境特性：唯一执行环境 = 内置 Termux（bash/coreutils/apt），首次使用自动 `pkg install git python ripgrep`；apt/dpkg 原生可用（W^X 放开 + termux-exec 集成），`apt install` 失败自动切 `tpkg` 手动兜底。

## 桌宠模式（兼容 Codex 桌宠）

- **切换**：主界面 →「悬浮窗与桌宠」→「悬浮窗样式」选「状态条」或「桌宠」；长按悬浮窗本体可快速切换。
- **开关统一**：设置页「悬浮窗显示」为唯一总开关（普通服务 + 无障碍双通道一并控制）；锁屏/灭屏自动隐藏，解锁恢复。
- **交互**：单击 → 挥手 + 随机台词气泡（5 秒，会朗读）；双击 → 气泡展开最近完整内容；连点 ≥5 次 → 吐槽；点击气泡 → 打开 dsh Web；**触摸透传**：仅桌宠本体与气泡拦截触摸，其余区域 100% 透传。
- **拖动**：轻放 = 记停靠位（家）；用力抛出 = 抛物坠落、撞墙反弹、自动走回停靠位；未设家默认贴地；拖动到底部垃圾桶停留 ≥0.35 秒关闭悬浮窗。
- **闲时冒泡**：dsh 空闲时每 2.5~5 分钟随机台词（可关）。
- **外观**：大小（小/中/大）、气泡开关、名称开关；气泡独立悬浮窗、宽度有上限、朝停靠边自动翻转。
- **多分辨率与轮廓适配**：Codex 与 DSH-Go 共用同一套“可见身体高度”三档：小 40dp / 中 56dp / 大 76dp（参考机 360×760dp；v4.28.0 由 56/76/100 调小），再按物理屏幕（`getRealMetrics`，不是扣除系统栏的可用区）短边与高度相对参考机等比缩放（0.5×~1.7×），以屏高 24% 封顶、28dp 保底。尺寸按**当前动画帧的不透明像素轮廓**求解，不按整格/整张 canvas：透明留白不参与高度、窗口、命中或拖动；Codex 按行、DSH-Go 按动画取帧并集收紧窗口，切换挥手/跳跃/道具时窗口随之变化但角色缩放不变。Android 悬浮窗本身只能是矩形，透明像素无法真正点穿给桌面，但矩形外的空白不会拦截点击、也不会触发拖动。屏幕宽高/密度参与窗口重建键与图集解码缓存键，切换分辨率、密度、横竖屏或分屏后自动按新像素重建，旧坐标夹紧回屏内；设置页预览与真实悬浮窗共用同一套尺寸/轮廓规则。
- **发声**：双引擎（系统 TTS / Edge 在线）；状态台词 + 气泡变化全文朗读（≥5 秒节流）。
- **动作映射**：空闲 → `idle`；思考/输出 → `review`/`waiting`；调工具 → `running`；完成 → `jumping` 庆祝；出错 → `failed`。动画行切换带 ≈2 秒稳定窗口防抖动；待机每 20~45 秒随机挥手。
- **导入社区桌宠包**：设置页「导入桌宠包」选择含 `pet.json` + `spritesheet.webp/.png`（8x9 精灵表）的文件夹，或复制到 `/sdcard/Download/DshLauncher/codex-pets/` 后刷新列表。来源：<https://codexpet.top>、<https://petdex.dev> 等。
- 内置默认桌宠“小豆丁”由 `tools/gen_default_pet.py` 生成（产物即合法 Codex 桌宠包）。

## 实机验证

已在 Sharp 803SH（Android 12 / 骁龙 6 系 / 3.7GB）实测通过：

1. 引导 4/4 全绿 → `dsh web` 监听 `127.0.0.1:3080`；
2. HTTP RPC / WebSocket 双流（events.mux / events.host）可用；
3. 内嵌 WebView（Chromium 94）完整渲染 GUI，client-connection 握手成功；
4. PC 经 `adb forward tcp:13080 tcp:3080` 访问同一实例。

关键兼容性修复（按发现顺序）：

| 问题 | 修复 |
|---|---|
| vendor/loader 无法解析 `@deepseek-ai/…` | `node --expose-internals`（命令行参数，非 NODE_OPTIONS） |
| `sharp` / `node-pty` 无 Android 预编译产物 | Proxy stub / 纯 JS shim（import 期顶替） |
| `sandbox-windows-acl` 布局断言崩溃 | 正则禁用 STARTUPINFOW/PROCESS_INFORMATION 断言 |
| WebView 无限 `connection lost` 重连 | `AbortSignal.timeout` polyfill——**按需注入**：仅当 dist 内 bundle 确实引用该 API 才写 `index.html`（rc.2 前端无消费者，自动跳过） |

## 设置中的 Magpie：在线安装与可选 DSH 接入

Magpie 不再是随 APK 携带的固定二进制，也不出现在首装页或自动写入内置环境。首装页仍只选择第三方 DSH 插件；旧 prefs 中残留的 `magpie` 待安装 id 由编解码器丢弃。用户在原生「启动器 → 设置」按需从 Magpie 官方更新源在线安装或更新，新装与更新都需要网络。

- **可选 DSH 接入（默认关闭，使用官方适配器）**：在「设置 → 接入 DSH」显式开启，开启前只读确认 Magpie 的官方 CLI 包含 DSH 适配能力并确实发现设备的 DSH profile。启动器只在 Magpie 子进程环境补 `DSH_HOME=<filesDir>/.dsh` 和真实 CLI 的 PATH；Magpie 自己的 HOME/登录状态保持原地。随后在 Magpie 配置网页的 **Agents → DeepSeek Harness** 由用户选模型；Magpie 负责写入/同步 DSH 的 provider 路由、模型列表、默认模型，并把生成的本地网关访问凭据存到 DSH 私有目录。启动器不直接编辑 DSH 的 `cordis.patch.yml`/凭据，也不读取、保存或打印 Magpie 的厂商 API Key。不要手工照抄旧版配置格式；DSH 版本升级由官方适配器判断。
- **网关托管与失败边界**：开启后，普通启动、快速启动、已运行 DSH 时开启以及保活服务重建都会先尝试启动/确认 Magpie 回环网关，再允许 DSH 开始请求；配置网页与 DSH 接入共用同一个 `MagpieWebLauncher` 服务进程，不重复启动。健康必须同时有存活进程（若为自有）与 `GET /api/hello` 返回 `name=magpie`；端口来自 Magpie 的只读配置（默认 3425），不写死。启动器只结束自己拥有的进程，复用的外部实例不杀；自有进程意外退出时按有限退避恢复，连续失败显示原因。开启/准备失败不阻断 DSH 自带直连模型，也绝不把 Magpie 请求静默改发别的厂商。
- **切换、恢复与关闭**：Magpie 写在 DSH 的新模型选择面向新会话；已有会话保留日志里记录的模型，不会自动重启或改会话。模型字段、推理等级、协议、压缩模型的选择及断开恢复均由 Magpie 适配器负责。关闭接入前先运行官方 `magpie dsh disconnect` 并确认成功，再停止启动器拥有的网关；无法确认时保持开启并提示重试，避免留下指向空网关的 DSH。显式停止 DSH 只退出自有 Magpie，不改写 Magpie 在 DSH 里保存的路由。再次启动 DSH 会在开启状态下重新准备网关。尚未在 Magpie 选过模型时，官方 `disconnect` 的已断开分支是无操作并正常返回。
- **接入验证边界**：实现可验证官方识别、网关身份/单实例/停启与失败提示；真正“模型经 Magpie 成功返回”还需用户在 Magpie 登录/配置至少一个可用模型并在 Agents 选中它，不能把“已识别”当成“已转发成功”。上游各厂商的工具、图片、推理兼容性由 Magpie 和所选模型实际支持决定。
- **本轮接入实现验证（当前源码，2026-12-22）**：全量 JVM **27 个测试类、199/199**，failures=0、errors=0、skipped=0。新增 `MagpieDshManagerTest` 7 项，用假子进程和真实回环 HTTP 服务器覆盖单实例复用、健康外部实例不被停止接口终止、非 Magpie HTTP 服务拒绝、三个退避档耗尽的有限恢复、默认关闭、网关检查失败或官方断开未确认时保留开启意图且不停止网关；`MagpieDshIntegrationContractTest` 5 项、`MagpieWebLogicTest` 6 项、`MagpieOnlineUpdateTest` 13 项保持通过，`TermuxEnvTest` 5 项含网页 key 不进入 DSH exports 的隔离断言。最终 Debug APK **82,824,530 bytes**，SHA-256 `2f60d75a9c28039b962f2c7e2f56e793b4795d1c928f40e4ea4395bf677a728f`；覆盖安装到真机并回读哈希一致，启动后确认默认关闭状态没有启动 Magpie 子进程。真实模型转发不在本轮已验证范围：当时没有在 Magpie 登录或配置可用模型、也没有在 Agents 中选定一个模型；不能把网关识别和进程验收等同于实际返回。
- **本轮真机生命周期实测（Android 11 / arm64，Magpie 0.1.7070，DSH 0.3.0-rc.4）**：设置页显式开启后，官方 CLI 只读识别到 DSH profile；启动器只读 Magpie settings 取得实际网关端口，以随机回环网页端口启动单个自有 Magpie，`/api/hello` 返回 `name=magpie`；DSH 运行期间复用同一进程。显式停止 DSH 后自有 Magpie 退出；重新启动时只出现一个新生网关并恢复健康。界面重建/重新打开应用时已开启的意图可恢复网关。关闭接入时先执行官方 `magpie dsh disconnect`；本机未选模型时该命令的已断开分支返回成功，随后自有 Magpie 退出、持久化意图为关闭、DSH 自己的服务仍在，Magpie 生成的 `.env` 不存在，DSH 的路由补丁与启用前备份同哈希。官方适配器与 DSH 运行过程会维护自己的 DSH 私有凭据，其内容不属于启动器写入或验收范围。真机未强制杀死一个运行中的 Magpie 来验收崩溃重试，该有限退避分支由上述 JVM 假进程测试覆盖；未触发真实厂商请求。
- **以下为 v4.25.0 的安装器与历史实测**：其中“未接入 DSH”“仅打开配置页才启动”等描述属于该版本当时状态，不能作为当前可选接入的边界。
- **入口与交互**：启动器主屏快捷工具「设置」→ `SettingsActivity`。进入/恢复时后台只检查官方元数据（内存缓存60秒），不下载二进制；显式「检查更新」强制重新获取元数据。未安装显示「未安装 · 可在线安装 vX」及「在线安装 Magpie」；已安装保留「打开配置网页」，若本地可执行 SHA-256/大小与最新版不同则显示「可更新至 vX」和「更新至 vX」；相同显示「已是最新 vX」。下载期间显示进度百分比与 MiB，禁用重复动作；失败保留原版本与打开配置能力并允许重试。检查/限流/离线等错误脱敏，不将原始 URL、查询、响应体或异常文本直接给界面。
- **官方在线来源**：首选上游官方更新源 `https://usemagpie.ai/api/latest`，读取 `version` 与 `assets.magpie-cli-android-arm64` 的 `url`、`size`、`sha256`（及可选 GitHub `github` 备用 URL）；官方源失败时回退 `https://api.github.com/repos/yetone/magpie/releases/latest` 的稳定 Release、精确资产名、`size` 与 `digest:sha256:…`。拒绝草稿/预发布、非法版本、缺失或不完整摘要、异常大小（上限384MiB）、不受信任的地址；版本/摘要不写死，随官方元数据更新。
- **下载与校验**：`MagpieInstaller` 使用 OkHttp 对官方资产流式写入内置 Termux `bin/.magpie.download`，声明大小上限与最终长度必须完全等于元数据、SHA-256 必须等于官方摘要（不忽略 `sha256` 字段、不信任 HTTP 长度替代完整校验）。每个网络请求及重定向都经网络安全拦截器验证：只允许 HTTPS 端口443，host 仅 `usemagpie.ai`、`github.com`、`*.githubusercontent.com`；违规立刻中止并清理临时文件。下载完成并设可执行后才替换 `files/termux/usr/bin/magpie`；失败/截断/超长/摘要不符不会触碰已有可执行。默认首选官方站点的 HTTPS 资产；GitHub 备用地址只在首选连接/状态失败时尝试。
- **保留旧版与已最新短路**：新装在确认校验/执行权限后换入目标；更新先把旧可执行改名为 `.magpie.previous` 再换入新版，失败删除新/半成品并恢复旧版；旧备份残留时先恢复或清理。最终成功删除备份与临时文件。若本地文件大小与 SHA-256 已是官方最新，直接返回并清理陈旧临时文件，不发起二进制下载/不改写。已装状态每次从磁盘文件事实判断，不依赖启动器记忆的版本。
- **v4.25.0 的按需启动实现（历史）**：当时只在用户点「打开配置网页」后才运行 `magpie web --no-open --addr 127.0.0.1:<临时空闲端口>`。当前同样只绑定回环并保留随机 `MAGPIE_WEB_KEY` 仅由 SecureRandom、内存和子进程环境使用、不进命令行/Intent/偏好/日志的约束；用户显式开启 DSH 接入后，网关可由启动器随 DSH 托管启动。更新不强杀存活的旧 Magpie 进程，新启动使用磁盘新版。
- **配置页与站点清理边界**：`MagpieConfigActivity` 启用 JavaScript/DOM Storage，禁用文件/内容访问，只允许回环 HTTP URL，失败可重试；离开按本轮回环 origin 清理 Cookie、DOM Storage、历史、表单与缓存。旧 v0.1.7042 实测运行期间 WebView 会把运行时 key 写到应用私有站点 Cookie，因此不声称配置期间仅内存；旧版真实返回后完整 `app_webview` ASCII/UTF-16LE key 命中0，但 LevelDB 日志可暂留非敏感端口串，不声称所有站点字节物理擦除。**本轮未在 v0.1.7063 重做运行时 key 落盘/清理扫描，该隐私结论只属于旧版历史实测，不冒充新版结果。**
- **v4.25.0 最终构建与审计（该版本历史源码，2026-12-22）**：`ANDROID_HOME=D:/android-sdk ./gradlew.bat clean :app:testDebugUnitTest :app:assembleDebug` 在10:54:51Z开始、10:55:38Z结束，**BUILD SUCCESSFUL in 46s**；合并测试XML **167/167**，failures=0、errors=0、skipped=0；其中聚焦 `MagpieOnlineUpdateTest` 13/13、`MagpieWebLogicTest` 6/6、`OptionalEnvironmentTest` 4/4（共23）。覆盖官方feed有效/缺摘要/坏摘要/异常大小/非法版本/不安全URL、GitHub备用元数据、HTTPS443官方主机白名单与仿冒域拒绝、流式新装、更新成功、已最新不读流、摘要/截断/超长失败保留旧版、恢复中断备份、脱敏错误。
- **v4.25.0 最终 APK**：Debug **82,475,079 bytes**，SHA-256 `92345174794493ffd30d8ee87892a668e18164230d33e072a143bfe437dd2bf8`；安装到手机后分区回读哈希一致。`zipfile` 核对1044条目，`assets/optional-tools/` 只剩 [MIT许可证](app/src/main/assets/optional-tools/magpie-LICENSE.txt)（1,063 bytes，与仓库逐字节一致）；**不存在 `.gzpack` 或任何随包 Magpie 二进制**。旧随包 gzip 44,921,376B 已删除；Debug APK 由旧128,534,520B降为82,475,079B（减少46,059,441B）。`git diff --check` 退出0。
- **官方源实测（运行时选择，不是写死值）**：官方 feed 返回 `version=0.1.7063`；所选 `magpie-cli-android-arm64` `size=107,938,088`、`sha256=4c7f5e6e7f033ae8389c7eac8776eb320a6f6ebdb5231e322b2543a834adf160`；资产首选 `https://usemagpie.ai/files/v0.1.7063/magpie-cli-android-arm64`，官方源同时提供 GitHub 备用地址。当前首选官方站点资产在手机用 `curl -r 0-1023 -L` 实测 HTTP206、1024 bytes。没有在代码/报告记录签名 query。上游 feed 的 `signed` 字段未另外做密码学验签，安装依据为官方 HTTPS来源元数据 + 大小/SHA-256复核。
- **真机实测 A（最终 APK `923451…2bf8`，保留旧 CLI 的真实在线更新）**：SHARP 803SH／Android 11／arm64。`adb install -r` 后设备APK哈希一致，旧 `files/termux/usr/bin/magpie` 仍是 v0.1.7042（`-rwx--x--x`、107,675,944B、SHA-256 `a30b…001c`）。从原生主界面真实触摸「设置」磁贴，6秒内显示「已安装 · 可更新至 v0.1.7063」及102.9MiB；滚动到真实按钮 bounds `[108,1417][972,1561]` 后触摸中心 `(540,1489)`。进度截图可见正在更新至v0.1.7063、4%（5.0/102.9MiB）并提示完成后校验SHA-256；下载/校验完成后UI显示「已安装 · 已是最新 v0.1.7063」及已通过大小/SHA-256校验。设备文件最终 `-rwx--x--x`、**107,938,088B**、**SHA-256 `4c7f…f160`**，`magpie --version` 输出 **`magpie 0.1.7063`**；`.magpie.download` 与 `.magpie.previous` 均不存在，设备APK回读哈希仍为最终哈希。
- **新版配置服务实测**：更新成功后真实触摸「打开配置网页」进入 `MagpieConfigActivity`，仅1个 Magpie 进程 PID4608（父进程2759），参数 `magpie web --no-open --addr 127.0.0.1:33427`；运行中 `/proc/4608/exe` 回读 SHA-256 正是新版 `4c7f…f160`，fd对应监听 inode 映射 `127.0.0.1:3425` 与 `127.0.0.1:33427`（均为 `0100007F` 回环 LISTEN）。截图 `online-config-page.png` 实际显示 Magpie「v0.1.7063 更新内容」，关闭更新说明后 `online-config-provider.png` 显示供应商页（搜索供应商、自定义供应商、Kimi Code等真实配置UI）；未输入账号或模型密钥。
- **真机实测 B（最终 APK，无二进制状态的真实在线新装）**：`force-stop` 后确认无 magpie 进程，`run-as` 移除测试二进制并确认 `No such file`；重启原生界面遇 WebView 后真实返回，重新读取 `MainActivity` 最新节点 bounds `[555,1338][1020,1523]` 并真实触摸中心 `(787,1430)`，确认 resumed=`SettingsActivity`、`未安装 · 可在线安装 v0.1.7063`、设备二进制不存在。真实触摸「在线安装 Magpie」按钮中心 `(540,2007)`（bounds `[108,1956][972,2058]`）；截图见 `未安装 · 正在在线安装…` 与 v0.1.7063 5%（5.5/102.9MiB）。最终UI显示「已在线安装 v0.1.7063，已通过大小与 SHA-256 校验。尚未启动…」。设备文件 `-rwx--x--x`、107,938,088B、`4c7f…f160`、`magpie 0.1.7063`，无临时/备份；进程表无 magpie（不自动启动），`files/plugins` 无 magpie（未注册）。
- **显式检查更新实测**：新装成功后滚动露出按钮 `[108,1417][972,1561]`，真实触摸中心 `(540,1489)`；界面先显示正在检查官方更新，随后「已安装 · 已是最新 v0.1.7063」。设备二进制 mtime仍19:05、大小/摘要不变，无 `.magpie.download`，无 Magpie 进程。
- **网络诊断（前一轮非最终 APK）**：最初直连 GitHub 单个 Release 资产时手机连接/读取超时，旧 v0.1.7042 被保留且 `.magpie.download`/`.magpie.previous` 均不存在（失败安全实测）。手机对 GitHub API 与 usemagpie.ai 的 HTTPS 可达，对 github.com 的资产探测超时；随后最终实现改用上游官方 feed 与站点资产并完成 A/B。GitHub 回退路径仅有单测/主机元数据依据，本轮真机未实际走回退成功，不声称其在该手机网络可用。
- **边界**：已验证最终APK在线安装、在线更新、显式检查更新不重复写、失败保留旧版、新版配置页真实加载与仅回环监听。未验证/未做：Magpie 登录、供应商API Key输入、模型配置保存、实际网关转发；Android 13+保活与完整软键盘流程；v0.1.7063运行时key落盘与退出清理重测。安全整改的 Support 登录与平台/fork回收仍待完成，详见 [SECURITY.md](SECURITY.md)。


## v4.29.0 局域网固定地址访问与官方配对（versionCode 325）

在单机 WebView 之外，可把手机上的 DSH 暴露给同一私有局域网内的其他设备，并给它们一个重启后仍不变的固定地址。**默认关闭**，入口在主界面「局域网访问」。

- **固定地址**：首次使用生成并持久化 `dsh-<8位小写hex>.local`，固定入口为 `http://dsh-xxxxxxxx.local:3090/`（端口固定 3090，mDNS 只广播该主机名、端口与 `/`，不含任何令牌/配对码）。同时显示当前私网 IPv4 的备用 `http://<ip>:3090/`，但它只是诊断信息：DSH 当前只把固定 `.local` authority 加入 trusted-host，直接访问数字 IP 会得到 403，不能当作可用入口或用于配对。固定域名跨 DSH 重启、关闭再开启、Wi-Fi 重连重新分配 IP 都保持不变（前提是对端能通过 mDNS 解析 `.local`，且路由器未开启 AP 隔离/阻断组播）。mDNS 仅广播 A 记录（IPv4），不广播 AAAA。
- **网络监听与转发**：启动器用 `LanTcpRelay` 只绑定策略选出的一个私有 IPv4:3090，原样 TCP 转发到始终只监听 `127.0.0.1:3080` 的 DSH 回环服务；不绑定 `0.0.0.0`，不解析/改写/记录 HTTP 内容，支持 keep-alive、流式响应与 WebSocket，最大 64 个并发连接。只接受 RFC1918 私网且接口名属于 Wi-Fi/热点/以太网的地址，明确排除 loopback、`p2p`、蜂窝 `rmnet`/`tun`、VPN、公网地址；没有可用私网地址或端口被占时不会降级为暴露其它地址，UI 显示原因，本机 DSH 保持可用。
- **复用 DSH 官方配对与认证**：开启时 DSH 的启动命令追加 `--trusted-host dsh-<id>.local:3090 --public-url http://dsh-<id>.local:3090/`，只信任这一个固定 authority；DSH 自己仍执行 Host/Origin 围栏、launch token、Remote cookie 全 API/WS 认证。其他设备打开发布地址 → 登录页「Pair this device」申请配对 → 已登录的手机 DSH「设置 → 远程连接」核对配对码并批准 → 对方自动登录。启动器不新增密码、配对码存储，不在日志打印 token，不绕过或代填上游认证；配对设备的 30 天持久 cookie、限频、过期与撤销全部沿用上游（实测离线/撤销在 DSH UI 中处理）。
- **明文风险确认**：非回环 HTTP 会把登录链接、配对码、会话 cookie 与聊天内容以明文经局域网传输，也易受局域网窃听/中间人攻击。Android 端开启前显示 Miuix 确认弹窗，明确写明“登录/配对/会话内容可能被局域网内其他设备窃听；仅用于可信家庭或私有 Wi-Fi，不要用于公共或不可信网络”，确认后才保存开启并重启本机 web 以加载参数；关闭时不需要确认。不支持 HTTPS（上游只有自带可信证书才启用 TLS；本轮按选定方案不做自签证书）。
- **生命周期**：`LanAccessRuntime` 在 DSH web 就绪/已运行时幂等协调 relay 与 mDNS；`StatusBridgeService` 轮询兜底，网络变化通过 `ConnectivityManager.NetworkCallback` 防抖重协调。切换开关或 IP 变化会重启本机回环 DSH 并保留数据与会话；关闭立即停止 relay（断开现有远程连接）与 mDNS 并撤下地址，本机回环访问不受影响。开关与 hostname 存在 `lan_access` SharedPreferences；不保存 cookie、密码或配对码。Android 权限新增正常权限 `ACCESS_NETWORK_STATE` 与 `CHANGE_WIFI_MULTICAST_STATE`（MulticastLock 仅开启期间持有）。
- **mDNS 实现**：[MdnsPackets.kt](app/src/main/java/com/dsh/launcher/core/MdnsPackets.kt) 纯 Kotlin 编解码 A/PTR/SRV/TXT、旧式单播查询按 RFC 6762 处理、响应忽略与退出包；[MdnsResponder.kt](app/src/main/java/com/dsh/launcher/core/MdnsResponder.kt) 使用 `DatagramChannel.open(StandardProtocolFamily.INET)` 得到真正的 AF_INET socket，`bind(0.0.0.0:5353)` 并以非阻塞 `Selector` 收发；用 `IP_MULTICAST_IF=所选 wlan`、TTL=255、`channel.join(224.0.0.251, wlan)` 加入组播并每 60 秒重发公告。**注意不能改为 `MulticastSocket(5353)`（Android 可能得到 IPv6-only socket），也不能绑定具体单播 IPv4（只能收直接发往手机 IP 的单播查询，收不到标准 mDNS 的目的地址 224.0.0.251 组播查询）；只有 IPv4 wildcard 才同时接收两种查询。** 设备 `/proc/net/udp` 中 launcher uid 对应 IPv4 `00000000:14E9`，旧 `::ffff:<ip>` 形式仅是 3090 TCP relay 的连接表示。
- **验证（2026-12-26～27，803SH Android 11 arm64，Debug 安装；功能开发与验证阶段版本仍为 4.28.0/324，发布时统一升为 4.29.0/325）**：
  - 门禁 JDK21 `./gradlew :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**：**41 个测试类 / 269 tests / 0 failures / 0 errors / 0 skipped**（`LanAccessPolicyTest` 6、`LanAccessPrefsTest` 4、`LanTcpRelayTest` 5、`MdnsPacketsTest` 5，共 20 项；`MdnsPacketsTest` 新增真实 Windows DNS Client QM 查询字节 → multicast A 应答回归用例；中继测试走真实本地 TCP 回显，覆盖原始字节、并发、上游不可达与端口占用）。Debug APK **93,585,981 bytes**，SHA-256 `9499d67c3ce73d2aa97175c3b085c7ce277aa57294fe8e8a5e6e2085ea9e6583`。
  - **开关默认关闭/清理**：默认安装后 `ss` 仅见 `127.0.0.1:3080` 与 `127.0.0.1:3190`，无 3090 与 mDNS socket。开启需通过含明文风险说明的确认弹窗；关闭后 3090 listener 与 mDNS socket 立即消失，远端固定地址 curl 连接失败，本机回环 HTTP 仍响应并保持 WebView 可用。此前 v1 验收后曾关闭到 `enabled=false`；本次 mDNS 修复开始前观察到测试机 `shared_prefs/lan_access.xml` 为 `enabled=true`（hostname 仍为 `dsh-68d8deba.local`），修复验收的关闭/重开测试完成后恢复为该启用状态；不新增配对、不改 hostname。更早临时建立的远程配对凭据已从测试机 DSH `.credentials.yaml` 仅摘除该新增 `client-remote-connection/dev…` 记录，设备本地凭据保留，未保留测试 harness/cookie。
  - **监听/围栏**：开启后设备 `ss` 仅有 `127.0.0.1:3080`、`127.0.0.1:3190` 与 `[::ffff:192.168.31.46]:3090`（仅具体私网 IPv4，不是通配）；宿主机经 `curl --resolve dsh-<id>.local:3090:192.168.31.46` 访问根路径匿名返回 401、`Host: evil.example` 直连 IP:3090 返回 403。
  - **真实官方配对全流程**：宿主机对固定域名 `POST /pairing/request` 得到 8 位配对码；通过 DevTools 连接手机已登录 WebView，在「设置 → 远程连接」的“配对申请”卡片看到同一配对码与来源 IP `127.0.0.1`（经本机回环中继），点击「批准」；随后 `/pairing/status` 返回 `{"status":"completed"}` 与 `Set-Cookie`（`Max-Age`、`HttpOnly; SameSite=Strict`）。携带该 cookie 经固定域名访问 `/` 返回 `200`（50,612 字节，`<title>DeepSeek Harness`）；无 cookie 仍 401。
  - **固定地址持久性**：强制停止并冷重启手机 app/DSH web（重新获取的新进程 token 不同）后，用同一个之前批准的 cookie 经同一个固定域名访问仍返回 `200`，无需重新配对；通过手机 UI 关闭局域网再重新确认开启（期间 DSH 回环重启）后，固定 hostname 不变、原 cookie 仍返回 `200`。
  - **mDNS 修复与 Windows 实测（2026-12-27）**：曾把 Android `MulticastSocket` 改绑具体单播 IPv4，以绕开其 IPv6-only wildcard；该绑定只能收发单播，收不到标准客户端发往 `224.0.0.251:5353` 的 QM 组播查询。修复为 AF_INET wildcard 后，手机侧 `/proc/net/udp` 出现 launcher 的 `00000000:14E9`，`dumpsys wifi` 仍见 `MulticastLock dsh-lan-mdns`；直接单播查询仍收到 70 字节应答（id 回显、flags `0x8400`、A `192.168.31.46` TTL120）。宿主机在 Windows 普通 `Resolve-DnsName dsh-68d8deba.local -Type A` 调用期间抓到 DNS Client 从 `192.168.31.249:5353` 发往 `224.0.0.251:5353` 的 QM 查询，修复后该命令实际返回 `dsh-68d8deba.local 192.168.31.46`；通过手机 UI 关闭再重新确认开启后 IPv4 socket 重新出现、同命令仍返回正确 IP。
- **浏览器/Win32 客户端限制（未闭环）**：`Resolve-DnsName` 成功不等于普通浏览器已可用。同一台 Windows 10 22H2 的 Edge 无参数直接打开 `http://dsh-68d8deba.local:3090/` 仍解析超时；Edge 加 `--host-resolver-rules=MAP dsh-68d8deba.local 192.168.31.46` 后能加载 DSH 登录页（含 pairing 脚本），证明 HTTP/中继可用。`curl`、Node `dns.lookup`、`ping` 在该机也仍解析 `.local` 超时，只有显式走 DNS Client mDNS 的 `Resolve-DnsName` 成功；手机本机 Chrome 打开同一 `.local` 地址显示 `DNS_PROBE_FINISHED_NXDOMAIN`。因此固定 `.local` 地址实际可用于 **原生支持 mDNS 解析 `.local` 的客户端栈**（例如已安装/运行 Apple Bonjour 一类解析组件的 Windows，或系统浏览器原生 mDNS；macOS/iOS/Linux 等本轮未实测）；仅靠本启动器的 mDNS 响应不足以让 Windows Edge/Chrome 或 Android Chrome 直接解析 `.local`。此类浏览器当前无法直接用 `.local`；界面显示的当前 IP 备用地址只是诊断信息，DSH 尚未把它加入 trusted-host，直连会得到 403，也不是可用替代入口。后续可使用本页新增的 FRP HTTPS 固定域名，或在后续迭代中调整地址/信任策略；未实现 LLMNR/NetBIOS 兼容别名，也不自动修改系统 DNS/hosts。真实浏览器用固定 `.local` 完成配对登录尚未在这台 Windows/Android 上验证。
- **其它未验证项**：Wi-Fi 断网/DHCP 换 IP 后的自动重绑定、私网地址缺失降级与 DNS 重广播仅有策略/代码路径和离线包测试，本轮未在设备上强制换网实测；局域网路由器仍须允许客户端组播且未开启 AP 隔离。


## v4.29.0 FRP 远程公网固定入口与配置导入（versionCode 325）

在保留现有局域网访问的基础上，主界面新增「FRP 远程访问」。默认关闭，仅提供 **frpc 客户端**（不内置 frps），只允许把 `127.0.0.1:3080` 的本机 DSH 转发到用户已有的 frps；支持 **TCP 公网端口与 HTTPS 自定义域名两种入口，可独立或同时启用**。首次使用由用户点击在线下载官方 frpc，不随 APK 分发。

- **在线安装器**：[FrpInstaller.kt](app/src/main/java/com/dsh/launcher/core/FrpInstaller.kt) 固定官方 frp **v0.72.1 Linux arm64**（Apache-2.0）。下载走官方 GitHub Release 资产 API `https://api.github.com/repos/fatedier/frp/releases/assets/866174521`（`Accept: application/octet-stream`），只允许 HTTPS 的 `api.github.com`、`github.com`、`*.githubusercontent.com` 跳转；开发网络实测传统 `github.com/.../releases/download/...` 跳转 CDN 超时，而官方资产 API 能返回同一归档。归档声明 12,931,461 bytes，SHA-256 `3e871c34999cc25a20078fe3ccd3e58c6bdd339abe7a07320c5431cb08f0ce2d`；下载到同目录临时文件并校验长度与归档 SHA-256 后才用 commons-compress 解压，只提取普通文件 `frp_0.72.1_linux_arm64/frpc` 与 `LICENSE`，拒绝穿越路径、链接、非普通条目、超限条目与 ELF 架构不匹配。可执行文件以仅属主可写目录中的只读可执行权限（`r-xr-xr-x`）原子替换并记录安装元数据；失败保留旧版。实际安装到 803SH 的 frpc 为 **15,532,194 bytes**，SHA-256 `2c191a30884ff935a076814e2948b5684d33cdcf0f5d8f5d826b6468c24adb35`，与官方归档校验一致；许可证保存为应用私有 `files/frp/LICENSE-frp.txt`。
- **配置模型**：[FrpConfig.kt](app/src/main/java/com/dsh/launcher/core/FrpConfig.kt) 负责严格校验和 TOML 生成。服务器地址只接受 IPv4/ASCII 域名，端口 1..65535；token 必填、不可含控制字符，TOML 字符串转义；TLS 到 frps 默认开启（不保护 TCP 公网入口的浏览器明文段）。TCP 入口字段 remotePort 必填、可选公网主机（默认同 frps 地址）；HTTPS 入口要求精确 ASCII FQDN（不接受通配符/IP/端口），需要 frps `vhostHTTPSPort=443`、DNS 指向 frps、PEM 证书链与未加密私钥。生成配置只包含 `localIP=127.0.0.1`/`localPort=3080`；HTTPS 使用官方 `[proxies.plugin] type=https2http`、`localAddr=127.0.0.1:3080`、`crtPath`、`keyPath`、`hostHeaderRewrite=<域名>`。两个 proxies 名由本机持久 `dsh-<8hex>` 派生为 `dsh-<id>-tcp` 与 `dsh-<id>-https`，避免多设备重名。
- **私有文件与证书**：[FrpPrefs.kt](app/src/main/java/com/dsh/launcher/core/FrpPrefs.kt) 使用 `frp_settings` SharedPreferences；生成的 `files/frp/frpc.toml` 含 token 与证书绝对路径但仅属主读写（实测 `-rw-------`）。[FrpCertStore.kt](app/src/main/java/com/dsh/launcher/core/FrpCertStore.kt) 通过系统文件选择器读取用户提供的 PEM：验证证书可用 X.509 解析、未过期/未生效，拒绝加密私钥与超 256 KiB 文件；证书/私钥写应用私有 `files/frp/certs/server.crt`、`server.key`，权限仅属主读写，不回显/不写日志内容。启动器不保存 DSH token、cookie 或配对码。token 输入使用 Miuix 的 value-based 密码字段遮挡；已保存 token 不回显在界面（留空保留，输入替换）。「清除 FRP 配置与证书」会停止 frpc、删除已保存 token/证书/私钥/配置/内存日志并撤下 DSH 公网参数，已下载的 frpc 可执行文件保留。
- **统一发布参数**：[DshPublishing.kt](app/src/main/java/com/dsh/launcher/core/DshPublishing.kt) 合并 LAN 与 FRP。启用有效 FRP 后追加对应 `--trusted-host`（TCP 为 `公网主机:remotePort`，HTTPS 为精确域名）；DSH 仍只有一个 `--public-url`，同时启用 HTTPS/TCP 时主地址优先 HTTPS，仅 TCP 时为 `http://公网主机:remotePort/`，仅 LAN 时维持现有 `.local`。TCP、HTTPS、LAN 是独立 authority，各自使用 DSH 官方登录/持久 cookie/配对/撤销，不共享登录。DSH 仍只监听 `127.0.0.1:3080`，frpc 只出站连接，不在手机增加公网入站监听。
- **托管运行**：[FrpRuntime.kt](app/src/main/java/com/dsh/launcher/core/FrpRuntime.kt) 在开关开、配置校验通过、证书齐备、已安装 frpc 且 DSH web 真正就绪时启动 `frpc -c frpc.toml`；DSH 未运行或关闭 FRP 时停止。托管进程日志只保留最近有限行并替换 token 为 `***`，`login to server success`/`start proxy success` 置连接状态，`try to connect to server`/失败/重试清为未连接；进程退出后进程级退避重试，不阻断本地 DSH。应用进程重建时扫描 `/proc` 中命令行同时含本应用 frpc 可执行与配置绝对路径的同 uid 进程清理遗留实例（Android 11 没有 `Process.pid()`，不依赖它）；当前子进程 PID 写 `files/frp/frpc.pid`。DSH 启动/就绪与 `StatusBridgeService` 轮询调用幂等 ensure。`DshFlow.restartWebForPublishing` 用专用发布锁把正常 `launch` 与重启串行化，先检查 `isBusy()` 再终止 node，避免并发轮询误杀正在安装/启动的流程；`FrpRuntime` 在锁内只决定是否需重启，释放锁后再调用阻塞式重启，以免阻塞 UI 状态读取。
- **粘贴 / 导入 frpc 配置**：FRP 页面顶部提供「直接粘贴剪贴板配置」与「导入 frpc 配置文件…」。纯 Kotlin [FrpConfigImport.kt](app/src/main/java/com/dsh/launcher/core/FrpConfigImport.kt) 支持 frpc TOML 常见写法（上述 serverAddr/serverPort/auth.method/token/transport.tls.enable、一个或两个 `[[proxies]]`、`[proxies.plugin]` 或内联表、数组/注释/基础与字面字符串/转义/点分键）以及旧版 INI 的 `[common]` token/TLS、TCP 与 `https2http` 插件写法；**只解析受控子集填入引导表单，不直接执行导入文本**。只接受指向 `127.0.0.1`/`localhost:3080` 的一个 TCP 和/或一个 HTTPS 入口（HTTPS 只认 `https2http`），拒绝其它代理/插件类型、非 DSH localIP/localPort/localAddr、通配域名、缺失 token、非法主机、未支持的传输/加密/压缩/注入类键或格式错误；`log`/`webServer`/`metricsServer` 等非连接字段忽略。导入的 `crtPath`/`keyPath` 是旧设备路径不会复制或使用，界面摘要会提示 HTTPS 仍需在手机上单独导入 PEM。文件导入按 256 KiB 上限读取并用严格 UTF-8 解码（BOM 允许、非法字节/超限拒绝）；剪贴板读取文本后走同一解析路径。解析成功只更新草稿字段与遮挡的 token 输入，不写 SharedPreferences、不启用、不重启 DSH、不覆盖已保存配置；解析失败保留当前草稿并显示原因；不记录配置原文/token。核对后点击「保存并应用」才持久化。
- **UI 与风险确认**：[FrpSettingsScreen.kt](app/src/main/java/com/dsh/launcher/ui/miuix/components/FrpSettingsScreen.kt) 与 [FrpSettingsActivity.kt](app/src/main/java/com/dsh/launcher/ui/FrpSettingsActivity.kt) 提供安装进度/错误、申请开启风险确认弹窗、公共字段、TCP/HTTPS 开关及字段、导入/更换证书与私钥、公网地址与复制、保存并应用、清除配置与证书、状态卡、折叠日志。开启前明确提示公网暴露、TCP 明文窃听风险及需要自行保护 frps token/证书；关闭 FRP 不撤销 DSH 中已批准远程设备。
- **验证（2026-12-27，803SH Android 11 arm64；功能开发与验证阶段版本仍为 4.28.0/324，发布时统一升为 4.29.0/325）**：
  - 最终门禁 JDK21 `./gradlew :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**：**45 个测试类 / 291 tests / 0 failures / 0 errors / 0 skipped**。本轮新增 `FrpConfigTest` 5、`DshPublishingTest` 4、`FrpInstallerTest` 6、`FrpConfigImportTest` 7（共22项：校验/转义、端点优先级/实际脚本参数解析、真实内存 tar.gz 合法安装/哈希不匹配/长度错误/错误 ELF 架构/不安全路径/失败更新保留旧版、TOML/INI 粘贴导入映射/拒绝非 DSH 目标/拒绝未知或畸形配置/严格 UTF-8 解码边界；并保留此前 LAN 20项）。发布前最终门禁（v4.29.0/325 版本号提升后复跑）Debug APK **92,616,865 bytes**，SHA-256 `76c9fa983576373cabda902099ea9a27c0a6284eb3095db30e104f8d0a94b4d0`；正式 CI 签名 Release APK 的大小、哈希和签名与本地 Debug 包不同。
  - **在线安装实测**：在真机 UI 点击「下载并校验 frpc v0.72.1」，经官方资产 API 成功下载并校验归档；界面显示 `已安装官方 frpc v0.72.1 · SHA-256 2c191a30884f…`，文件为只读可执行 ELF64 aarch64，许可证已保存；未安装时开关不能启用（提示先下载），失败/取消路径保留旧版或显示脱敏错误。
  - **真实 frps 集成（临时测试 harness，测试后清理）**：宿主临时运行官方 v0.72.1 Windows amd64 `frps.exe`（官方 zip SHA-256 `a84999c49c57a6a984b294b569b4432529a526d3772e213da21eb8a2802f4e25`，仅测试不随仓库分发），用 `adb reverse tcp:17000` 把手机 frpc 的 frps 连接转到宿主；frs 配置临时随机测试 token、`bindPort=17000`、`vhostHTTPSPort=443`，手机测试配置 `serverAddr=127.0.0.1`、TCP `remotePort=16080`、HTTPS 域名 `dsh-test.example`，证书/私钥为本次生成的自签测试证书。frps 日志确认 `client login info ... version [0.72.1] ... os [linux] arch [arm64]`，并成功注册 `[dsh-68d8deba-tcp] tcp proxy listen port [16080]` 与 `[dsh-68d8deba-https] https proxy listen for host [dsh-test.example]`。
  - **入口/认证/围栏**：宿主经 frps `http://127.0.0.1:16080/` 匿名访问返回 DSH 401（13,527字节登录页），伪造 `Host: evil.example` 返回 403；经 frps `https://dsh-test.example/`（curl `--resolve` 指向宿主 + `--cacert` 测试证书）匿名返回 401，错误 SNI/证书握手失败。DSH web 启动公告为 `https://dsh-test.example/?token=<已脱敏>`；携带该进程 token 经 HTTPS 入口兑换返回 303 `Location: ./`，`Set-Cookie` 包含 Secure、HttpOnly、SameSite=Strict 的官方会话（token 不写入文档/输出）；说明公开主地址与 HTTPS 终止链路被官方认证认可。
  - **UI 与生命周期实测**：最终页风险弹窗实际显示并需确认；运行中状态卡显示 `运行中 · frpc 已连接 frps，公网隧道可用`、DSH 本机回环运行中/frpc 进程存活/已连接，展开日志可见 login/proxy 记录且不含 token（已检查）。经 UI 关闭后约 3 秒内 frpc 进程消失、frps 16080 公网转发停止（curl 连接失败），DSH 自动串行重启后本机 `127.0.0.1:3080` 仍 401 可用、现有 LAN `:3090` relay/mDNS 仍正常、LAN 开关/hostname 未变；再次经最终 UI 确认开启会重启 DSH 并自动恢复 frpc/公网 401。运行中停止临时 frps：frpc 进程仍存活、UI 从「已连接」切到「frpc 已启动，等待登录 frps / 创建代理… · 登录状态：未连接」，本地 DSH 保持运行；重启 frps 后 frpc 自动重连、公网 16080 恢复 401、UI 回到「已连接」。经 UI「清除 FRP 配置与证书」后 frpc 进程与隧道消失、配置/token/证书/日志清除，本机与 LAN 访问保留（已下载二进制按设计保留）。表单单行标签过长曾与值重叠，已缩短并重新构建、实屏截图确认服务器地址/端口/Token/remotePort/公网主机卡片无重叠。
  - **配置粘贴 / 导入实测（2026-12-27）**：`FrpConfigImportTest` 7 项覆盖 TOML 注释/点分键/内联表/转义/多行数组、旧版 INI TCP+HTTPS、错误端口/主机/代理类型/未知键/错误插件/非 DSH localAddr/通配域名/未闭合字符串/超限及非法 UTF-8。真机用合成测试配置（明显假 token、非真实服务器 `192.0.2.10`、`remotePort=26080`、`import-test.example`）经 DSH WebView 写入系统剪贴板后，点击页面「直接粘贴剪贴板配置」，页面显示解析摘要（frps/TLS、TCP→127.0.0.1:3080、HTTPS 证书仍需单独导入、未自动启用提示）；下方表单实际填入 `192.0.2.10`、`7000`，token 以圆点遮挡且 UI 树/截图未出现明文；此时 `frp_settings.xml` 尚不存在，确认仅填草稿未保存。HTTPS 缺证书时显示「需要修正：HTTPS 入口需要先导入证书链和未加密私钥」。随后点击「保存并应用」，持久化值为 tlsEnabled=true、tcpEnabled=true、remotePort=26080、httpsEnabled=true、domain=import-test.example、enabled=false，token 与合成输入一致且界面不回显，证明导入→草稿→显式保存链路可用。系统「导入 frpc 配置文件…」实际打开系统 DocumentsUI 并可见暂存的测试 TOML；本测试环境下自动化 `input tap` 能操作其工具栏/抽屉，却未能激活列表/网格文件项及文件夹项，因此未完成“系统选择器点选文件→内容读取回调”的真机手测（文件字节解码函数已独立单测，回调与剪贴板共用同一 `parseAndFillConfig`）；这不是解析或权限报错，真实用户手点选择器仍应在交付后手动确认一次。
  - **清理与未验证项**：临时配置、测试证书/私钥、宿主 frps、导入到手机 Download 的测试 TOML/测试剪贴板内容、测试期间新增的远程会话凭据均已清理，手机恢复为本轮之前的状态：LAN `enabled=true`/固定 hostname 不变、默认 DSH 本地运行、无 frp 配置/下载目录/配对新增记录（frpc 在线安装与集成证据来自本次测试，临时 frpc 二进制已随测试目录移除）。本轮 frps 位于开发宿主并经 adb reverse 连接，**未验证真实公网 NAT/云防火墙/域名公网 DNS、CA 受信证书、多设备并发、长期稳定性或真实外网带宽**；系统文件选择器点选导入 PEM 的手动 UI 路径未逐步实测，实际验证的是相同私有存储路径中的证书被解析/加载并成功运行 https2http。未逐一实测错误 token、remotePort 冲突等 frps 错误文本展示；这些由 frpc 自身日志/退出和 UI 状态脱敏展示路径覆盖。

- **正式发布（v4.29.0，versionCode 325）**：发布提交 `cd3c7623d893c79b1e2a1dfe1ba346d7713aa9d7`，附注标签 `v4.29.0`（tag 对象 `03d306b7f5be91d5fb659ba32aa5d250ce408877`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.29.0) 已正式发布为 Latest（非草稿、非预发布，`publishedAt=2026-12-27T07:43:45Z`）。全部工作流最终成功：Release APK run [52076335788](https://github.com/qawse110/dsh-launcher-android/actions/runs/52076335788)（attempt 1）、Build APK run [52076335686](https://github.com/qawse110/dsh-launcher-android/actions/runs/52076335686)（attempt 1）、CI run [52076335687](https://github.com/qawse110/dsh-launcher-android/actions/runs/52076335687)（attempt 2；attempt 1 的 `testDebugUnitTest` 因外部 Maven 工件下载 `MavenArtifactFetcher IOException` 导致 94 项（含未改动的 DshUpdater/Pet 等 Robolectric 测试）失败，`gh run rerun --failed` 重跑后成功，不涉及本次代码改动）。
  - 官方资产 `DshLauncher-v4.29.0.apk` **83,967,201 字节**，SHA-256 `6d7e9372e40a6e943cd467bdb83ef9bbb97c08b2a3c81ce1b367b46e27e15e8c`（并行分块下载完整文件独立计算，与 GitHub API asset digest 一致）；`aapt` 核验 `versionCode=325`、`versionName=4.29.0`；`apksigner` 验证 APK Signature Scheme v2 通过、唯一签名证书 DN `CN=DshLauncher, O=dsh`、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`（与 v4.25.0 起轮换后证书一致）。正式 CI 签名包与上文本地 Debug 包大小、哈希和签名不同。
  - 发布内容：局域网固定地址访问（mDNS + 受限 TCP 中继，官方配对）、FRP 公网远程入口（仅 frpc，TCP/HTTPS+https2http，官方 frpc 在线校验安装，托管/重连/清除）与配置粘贴/导入（TOML 与旧版 INI 受控子集，仅填草稿、显式保存才生效）。发布说明已同步列出已知未闭环项（真实公网 NAT/DNS/CA 证书、系统文件选择器点选文件后的回调手动实测）；发布后工作区无功能代码待提交，`.plan-mode/` 保持未跟踪。



## v4.36.0 修复已安装 DSH PWA 出现 forbidden / 无法启动（versionCode 336）

- **问题与根因**：v4.35.0 让我们用本机 launch token（owner）验证了 HTTPS、Service Worker 和 Chromium 安装条件，但 LAN 页当时只提供不含 token 的 Tailscale 基础地址并指导用户走 DSH 官方远程配对。DSH 0.3.0-rc.4 官方代码明确：官方配对得到的是受限 non-owner Peer，共享 Fetch 路由对 non-owner 返回 HTTP403 纯文本 `forbidden`；另外 DSH Host fence 对未列入 trusted-host 的 authority（例如 Wi-Fi 原始 IP 或不带端口的 Host）也返回403 `forbidden`。因此按官方配对流程安装后的应用不能获得我们先前 owner 测试等价权限，这是 v4.35 验证/使用指引的遗漏，不能靠代理绕过权限。
- **所有者登录链接**：[DshFlow.kt](app/src/main/java/com/dsh/launcher/core/DshFlow.kt) 把 web.log launch token 读取抽为内存解析，仅取最后一次公告、最多128字符；本机 WebView 与原远程新功能复用同一读取。 [LanAccessRuntime.kt](app/src/main/java/com/dsh/launcher/core/LanAccessRuntime.kt) 新增 `remoteOwnerLink(ctx)`，只在 LAN enabled、DSH 就绪、Tailscale HTTPS 反代运行、在线 IP 匹配且有当前 token 时返回 `https://<Tailscale IP>:3090/?token=<current-token>`，不持久化、不进 Status/UI state、不写日志。
- **显式复制与风险**：[LanAccessActivity.kt](app/src/main/java/com/dsh/launcher/ui/LanAccessActivity.kt) 新增加密外独立动作「复制所有者登录链接（含临时令牌）」；仅在用户显式点击后，把含 bearer token 的 HTTPS 链接写入系统剪贴板，并警告它等同 DSH 所有者权限，可访问/修改工作区、文件、命令与已配置凭据；不公开粘贴或留共享剪贴板。令牌随 DSH 重启失效，已换取 Cookie 按官方期限有效；旧配对、Cookie、撤销仍由 DSH 管理。普通「复制 Tailscale HTTPS 地址」保留给官方配对/受限设备。
- **安装/恢复步骤**：自己的受信 Tailscale 设备先信任根 CA；在准备安装应用的同一浏览器环境打开所有者登录链接，看到正常 DeepSeek Harness 后再从浏览器安装，之后从应用图标启动。已安装但只有普通配对会话时，在同一浏览器环境打开所有者登录链接，再返回已安装图标；若该浏览器不共享 Cookie，则需在同一环境卸载重装。官方配对 non-owner 仍适用于受限访问，其共享路由 forbidden 是权限边界，不是 TLS/SW 故障。
- **反代 Host 规范化**：[MagpieRemoteHttpsProxy.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteHttpsProxy.kt) 增加可选 `canonicalAuthority`；DSH Tailscale 代理在回环转发头中将 Host 固定为当前 `<Tailscale IP>:3090`，把客户端原 Host 放入 `X-Forwarded-Host`；HTTP 与 WebSocket Upgrade 一致。Magpie 入口保持原行为（默认 null）。仅规范化到 TLS 监听器自身权威，不改 Cookie、不删 Origin、不提升 principal。
- **UI 与文档**：[LanAccessScreen.kt](app/src/main/java/com/dsh/launcher/ui/miuix/components/LanAccessScreen.kt) 明确区分「复制 Tailscale HTTPS 地址（官方配对受限）」与「复制所有者登录链接（自己的受信设备、完整应用）」，补充恢复步骤及 token 仅内存/显式剪贴板边界；README v4.35 的“按官方配对安装即可用”表述由本节更正。
- **离线测试**：全量 55 套件 / 349 项测试通过（新增 [DshRemoteOwnerLinkTest.kt](app/src/test/java/com/dsh/launcher/core/DshRemoteOwnerLinkTest.kt) 覆盖最后公告 token 提取、仅 HTTPS+非空 token 才合成链接；DSH 代理测试覆盖 HTTP/WS 的 Host 规范化、原 Host 转发与认证资源不串用）。真实设备/Chromium 与发布记录见后续。

## v4.35.0 DSH Tailscale 入口可安装为 PWA（versionCode 335）

- **背景事实**：DSH 0.3.0-rc.4 官方前端已自带 `/manifest.webmanifest`（DeepSeek Harness / DSH、standalone、192/512、maskable 512、apple-touch、mobile-web-app-capable），但打包资源中没有 Service Worker，且原 Tailscale 入口为 HTTP，不是可信安全上下文，无法满足真实 PWA 安装条件。
- **复用本地信任**：不新增第二套 CA。DSH Tailscale 入口与 Magpie 共用 AndroidKeyStore AES-256-GCM 加密保存的本机根 CA/叶证书；证书 SAN 仍只含当前 Tailscale IPv4。[RemotePwaBootstrapRuntime.kt](app/src/main/java/com/dsh/launcher/core/RemotePwaBootstrapRuntime.kt) 共享 3092 公开根证书引导页，按 Magpie/DSH owner 保持运行，两者都关闭后才撤下；[MagpieRemotePwaAssets.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemotePwaAssets.kt) 的通用引导文案同时说明两个入口，不含任何 Magpie key/DSH token。
- **HTTPS 反向代理**：[MagpieRemoteHttpsProxy.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteHttpsProxy.kt) 泛化为调用方资源表 + HTML 注入标签：Magpie 保留 v4.34 的 manifest/SW/图标路径；[DshRemotePwaAssets.kt](app/src/main/java/com/dsh/launcher/core/DshRemotePwaAssets.kt) 只在 DSH origin 提供 `/dsh-pwa-sw.js`（网络直通、不缓存，跳过 `/api/` 与 `/connect`）及注册脚本，不覆盖 DSH 官方 manifest。代理仅在 HTTP 200 HTML 注入外部同源注册脚本，TLS 在本机终止；设置 Set-Cookie 补 Secure，HTTP→HTTPS 头部不改写其他认证断言，不记录/缓存凭据或正文。
- **Tailscale 通道与 Wi‑Fi 隔离**：[LanAccessRuntime.kt](app/src/main/java/com/dsh/launcher/core/LanAccessRuntime.kt) 保留 Wi‑Fi RFC1918:3090 原样 HTTP TCP 中继和 mDNS 固定地址；仅把 tailscale0 IPv4:3090 从原样 TCP 中继替换为本机终止 TLS 的 HTTPS PWA 反代，继续只回源 127.0.0.1:3080。DSH 仍由官方 trusted-host/public-url 与配对认证管理；启动器不读取/复制 DSH login token。DSH 内部 listener 仍为 loopback HTTP，Secure Cookie 由代理标记；DSH 官方代码的 authority-based Origin 比较允许 HTTPS 代理后同 authority，并明确 listener protocol 决定非 Secure audience（真实链路仍需实测）。
- **设置界面**：[LanAccessActivity.kt](app/src/main/java/com/dsh/launcher/ui/LanAccessActivity.kt) 与 [LanAccessScreen.kt](app/src/main/java/com/dsh/launcher/ui/miuix/components/LanAccessScreen.kt) 展示并复制 `https://100.x:3090/` Tailscale 地址，新增加密外公开的「复制根证书引导地址（首次信任）」及首次步骤。远程设备先打开 `http://手机TailscaleIP:3092/` 安装并信任本机根 CA，再打开 HTTPS 地址按 DSH 官方流程单独配对/登录，之后可由浏览器安装为独立应用。Wi‑Fi 固定地址仍为 HTTP，不宣称可安装；总开关关闭立即撤下 Wi‑Fi、Tailscale HTTPS 与所属共享引导页（另一入口仍使用时保留 3092）。
- **离线验证**：全量 55 套件 / 347 项测试通过，0 failed / 0 errors / 0 skipped。新增 DSH 专用代理测试覆盖官方 manifest 透传、Magpie 旧路径不泄露到 DSH origin、未认证不注入、`/?token=test` 303 Cookie 补 Secure/HttpOnly/SameSite=Strict/Max-Age、HTML 注入 `/dsh-pwa-register.js` 与 Content-Length、SW 跳过 API 且网络直通，以及共享 bootstrap host 在任一/两个 owner 使用期间保持运行、全部撤下后停止。
- **真机与 Chromium 验证（2027-01-01，官方签名验证包 v4.35.0/versionCode 335，803SH）**：先通过 Release 工作流 workflow_dispatch/publish_release=false 仅生成官方签名 artifact（未发布 Release/tag）；验证 APK 87,671,662 字节，SHA-256 `f5ca50da2e1a26aff49a4da056423335c078b6589742bcffbf993a25313c4528`，apksigner v2 证书 SHA-256 仍为 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`。覆盖安装保留数据后，adb 升级留下的旧 DSH orphan node 仍占 3080；以应用 UID 终止旧 node 并冷启动后，新 DSH 进程持有回环 3080，web.log 生成新 launch token；以下均为新进程真实链路。
  - **监听与 TLS**：新进程启动后实际监听 `127.0.0.1:3080`、`127.0.0.1:3425`、Wi‑Fi `192.168.31.24:3090`（原样 HTTP）及 `[::ffff:100.75.56.41]:3090`（HTTPS PWA）、`:3091`（Magpie HTTPS）、`:3092`（共享公开引导），均由启动器拥有。宿主访问 Tailscale DSH 的明文 `http://100.75.56.41:3090/` 被拒绝（ConnectionError，不再是 HTTP 明文中继）；不信任根 CA 的 HTTPS 请求 SSLError；使用 `http://100.75.56.41:3092/` 下载的本机 CA PEM 后 TLS1.3 握手成功，叶证书 SAN 仅 `100.75.56.41`、由同一本机根 CA 签发。引导页 200 / 2889 字节，同时含 Magpie 与 DSH 首次步骤，根指纹前缀仍 `31:F6:19:ED:60:8C:02:18…`。宿主访问 Wi‑Fi `http://192.168.31.24:3090/` 仍为明文 HTTP 响应（原 IP Host 403/9；Host=dsh-6e2f7cfd.local:3090 为 401/13527），确认 Wi‑Fi 原中继未被动过。
  - **DSH 官方认证**：通过根 CA 信任的 HTTPS GET 根路径无 token 返回 401 / 13527 字节标题「Connect to this Host」；从手机 `files/logs/web.log` 只在测试脚本内存读取本次 43 字符 launch token（未输出、未写入文档/artifact），访问 `https://100.75.56.41:3090/?token=…` 返回 303 Location=./，Set-Cookie 实测属性 `Max-Age=2592000; Path=/; Expires=…; HttpOnly; SameSite=Strict; Secure`，其中 Secure 为 HTTPS 代理追加；随后携带 cookie GET 根路径返回 200 / 77,141 字节、title DeepSeek Harness、存在 #root、Content-Length 与改写后正文一致、`X-Remote-PWA: installable`，HTML 仅注入 `/dsh-pwa-register.js`（无 Magpie 注册脚本），注册脚本内容只注册 `/dsh-pwa-sw.js`。上游官方 `/manifest.webmanifest` 200 application/manifest+json：name DeepSeek Harness、short_name DSH、start_url ./、scope ./、display standalone，192×192/512×512 any 与 512×512 maskable；实际图标 GET 200，PNG 尺寸分别192、512、512（另 apple180）。`/dsh-pwa-sw.js` 200 text/javascript、`Service-Worker-Allowed: /`；探测 Magpie 旧路径 `/magpie-pwa-sw.js`/`/magpie-pwa-register.js` 在 DSH origin 返回404，未串用资源。
  - **Edge Chromium 端到端（159，独立 headless 临时 profile，当前叶 SPKI 临时放行链错误）**：token URL 登录后 SPA 实际渲染，`isSecureContext=true`、protocol=https、host=100.75.56.41:3090、title=DeepSeek Harness、#root childElementCount=1；官方 JS/CSS/插件资源 200，实际 WebSocket `wss://100.75.56.41:3090/api/remote.mux` 两次握手均 101，EventSource/API Fetch 正常返回200/204，证明认证、API与长连接经 HTTPS 代理可用。Service Worker 唯一注册 activated、scope origin 根、scriptURL `https://100.75.56.41:3090/dsh-pwa-sw.js`、controller=true；随后不带 token 重新导航到 HTTPS 根路径，仍由 Secure 持久 cookie 登录并显示 DeepSeek Harness、SW 控制生效，记录到真实 `beforeinstallprompt`（platforms=[web]）。`Page.getAppManifest` errors=[]，解析为官方 DeepSeek Harness/DSH/standalone/192+512+maskable图标；`Page.getInstallabilityErrors` 返回空数组，Page.getAppId 有值。临时 profile 已删除，未输出 launch token。
  - **共享引导真实生命周期**：两个入口同时开启时均在3090/3091并共享3092。通过设置页关闭 Magpie 远程后，pref=false、3091消失且宿主连接失败，但 DSH 3090 HTTPS（401认证页）与3092引导（200并含DSH步骤）继续运行；重新开启 Magpie 后 pref=true、3091恢复、3092仍共用、Magpie 401/629 与 DSH 401/13527 均正常。恢复后手机维持用户原先开启的 LAN 与 Magpie 远程状态。
  - **范围与仍未实测的边界**：本功能把 **Tailscale 远程入口**升级为 HTTPS 可安装 PWA；Wi‑Fi 固定地址刻意保留 HTTP 兼容，不宣称 Wi‑Fi/FRP 入口可安装。作为与 Magpie 相同的方法，Chromium 测试用当前叶 SPKI 临时放行而非在 Windows/Android 系统手动安装根 CA；仍未实际点击 Edge/Android Chrome 的安装菜单或启动已安装 DSH 桌面/移动应用，也未在目标 Android Chrome 手动完成系统 CA 信任。DSH 官方配对码批准/远程配对页面本次使用本机 launch token 走通浏览器 Cookie；其他 DSH 官方配对/撤销流程仍由 DSH 管理，未逐项重测。

- **正式发布（v4.35.0，versionCode 335，Latest）**：最终发布提交 `58b8b7791cc9365f99259ada75ac1eadef4314a5`，附注标签 `v4.35.0`（tag 对象 `9314c369daca900138fa9a5884741b8d7e2e2614`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.35.0) publishedAt `2027-01-01T07:16:13Z`，非草稿/非预发布且为 Latest。Release APK [53105181287](https://github.com/qawse110/dsh-launcher-android/actions/runs/53105181287)、CI [53105167970](https://github.com/qawse110/dsh-launcher-android/actions/runs/53105167970)、Build APK [53105167971](https://github.com/qawse110/dsh-launcher-android/actions/runs/53105167971) 全部成功。
  - 官方正式资产 `DshLauncher-v4.35.0.apk` **87,671,662 字节**，独立分块下载计算 SHA-256 `ed62b4441f16768769f00af6073a52ba5cef69c8a476bf4cfce81efdc9f7390a`（与 GitHub API asset digest 一致）；aapt 核验 versionCode=335 / versionName=4.35.0；apksigner v2 通过，证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`。正式资产覆盖安装成功，手机内已安装 APK 的 SHA-256 独立读取为同一 `ed62b444…f7390a`。前文真机链路证据来自同版本同签名验证 artifact `f5ca50da…4528`（最终源码另含叶续签重建与共享引导提示修正），正式包再次清理 adb 升级遗留 node orphan 并冷启动后，确认版本335、新 DSH 日志有 launch token、3080/3425、Wi‑Fi 192.168.31.24:3090 HTTP、Tailscale HTTPS3090/3091与共享3092全部就绪，宿主校验 DSH401/13527、Magpie401/629、引导200/2889；手机最终保持用户先前开启的 LAN 与 Magpie 远程状态。

## v4.34.0 Magpie 远程入口可安装为 PWA（versionCode 334）

- **范围与用户选择**：用户明确选择方案 1，接受本机私有 CA：每台远程客户端首次安装并信任 Magpie 所在手机生成的根证书一次，以换取可信 HTTPS、真实 Service Worker/PWA 安装；仅 Tailscale，不增加公网/FRP/Wi-Fi 入口。
- **HTTPS 与私有 CA**：[MagpieRemoteTls.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteTls.kt) 使用 EC P-256 生成 10 年私有根 CA 与 397 天叶证书，叶证书仅含当前 Tailscale IPv4 SAN 和 serverAuth；[MagpieRemoteTlsStore.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteTlsStore.kt) 将 CA/叶私钥及证书整包以 AndroidKeyStore AES-256-GCM 加密写入 noBackupFilesDir。IP 变化只续签叶证书，根 CA 稳定；重置 Magpie 网页 key 不重置根 CA。远程模式让 Magpie 注入 `MAGPIE_WEB_URL=https://100.x:3091`，仍只启动回环 Magpie。
- **HTTPS 反代与 PWA**：[MagpieRemoteHttpsProxy.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteHttpsProxy.kt) 仅绑定在线 tailscale0 的 IPv4:3091，终止 TLS 后回源 127.0.0.1 的 Magpie 回环网页端口；提供本机 `/manifest.json`（id、standalone，并由代理直接提供由官方 Magpie 512 图标实际生成的 192×192、512×512、180×180 PNG，图标抓取不依赖上游登录）、根路径 `/magpie-pwa-sw.js` 网络直通 Service Worker 与注册脚本，并在 Magpie 200 HTML 中注入该脚本。导航/API/Range 不由 SW 缓存或改写，保留 POST/chunked、gzip、SSE 与 WebSocket 转发。登录 Set-Cookie 补 Secure，沿用 Magpie 400 天持久登录 Cookie，安装后应用从根路径启动。
- **根证书引导**：[MagpieRemoteBootstrapServer.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteBootstrapServer.kt) 仅在在线 tailscale0 IPv4:3092 提供公开根证书（.crt/.pem）、SHA-256 指纹和安装步骤；不代理 Magpie、不读取凭据、不包含 key。设置页新增复制公开引导地址、HTTPS 遮蔽入口与恢复后重新登录说明。首次步骤：远程设备打开引导地址并信任根证书 → 重新打开启动器复制的 HTTPS 链接 → 在浏览器选择安装应用。Android 用户级 CA 对本机生成的 IP SAN 证书是否被 Chrome 接受及安装菜单以真实设备验证为准。
- **升级与安全边界**：v4.33 的旧 HTTP 远程链接不再可用；升级后请重新复制 HTTPS 链接。根 CA 私钥只留本机加密存储，远程信任该根 CA 期间应仅将这台手机视为可信管理设备。远程链接/key 仍等同 Magpie 配置权限；关闭立即撤下 3091/3092 并恢复本机 Magpie 模式；重置密钥使旧链接和登录会话失效，安装后的应用需重新打开新链接。
- **离线验证**：分阶段门禁最终全量 55 套件 / 345 项测试通过，0 failed / 0 errors / 0 skipped；新增 [MagpieRemotePwaTest.kt](app/src/test/java/com/dsh/launcher/core/MagpieRemotePwaTest.kt) 验证 CA/叶证书链和 IP SAN、换 IP 续签同根、载荷编码、真实 TLS 终止与证书信任、未认证不注入、manifest/SW/注册脚本与本地 192/512 图标响应、Secure Cookie 与持久 Max-Age、gzip HTML 注入及 Content-Length、POST/gzip 直通、chunked 上传、SSE、WebSocket 升级、引导端口仅输出公开材料。测试 JVM 增加 java.base/java.net add-opens，解决 Robolectric 转换后的 InetAddress 与真实 TLS 共存问题。
- **真机与 Chromium 验证（2026-12-31～2027-01-01，官方签名验证包 v4.34.0/versionCode 334，803SH）**：先用 Release 工作流 workflow_dispatch/publish_release=false 仅生成签名 artifact（未创建 Release/远端 tag），验证包 87,671,662 字节、SHA-256 `37031416f7d4d547254ba43121faa6ba397068103b7d3be5f9d2f21736d18b0a`，apksigner v2 证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3` 与此前正式签名一致；覆盖安装保留 UID 与数据，升级后远程默认关闭。
  - 803SH 设置页实际显示新远程卡与默认关闭状态；显式开启后 pref=true，AndroidKeyStore 加密文件 `magpie-remote-tls.bin` 1328 字节、`magpie-remote-key.bin` 73 字节均仅应用私有 no_backup 0600；`ss -lntp` 仅新增 `[::ffff:100.75.56.41]:3091`（HTTPS）与 `:3092`（公开引导），原有 `127.0.0.1:3080/3425` 保留。重新安装/启动同版本后根 CA 指纹保持 `31:F6:19:ED:60:8C:02:18:…`、原网页 key 哈希前缀不变，HTTPS 与 PWA 自动恢复，证明 Keystore 密文跨进程重启可用。
  - 宿主 Tailscale 节点读取 `http://100.75.56.41:3092/` 得公开引导页，下载根证书 474 字节（Subject `CN=Magpie Remote CA 5bac5662`，CA=true，SHA-256 `31:F6:19:ED:60:8C:02:18:34:57:82:BC:12:48:9D:D3:1B:8A:08:E7:11:74:E7:BB:F4:0D:E6:12:A4:F7:CE:56`）；引导页及指纹匹配，其他路径404。使用该 CA PEM 作信任锚请求 HTTPS：系统默认不信任时失败；TLS1.3 叶证书 SAN 仅 `100.75.56.41`、由该 CA 签发、有效期397天。无 key 返回401/629字节；带手机进程内 key 返回303 Location=/，Set-Cookie 实测 `Secure; HttpOnly; SameSite=Lax; Max-Age=34560000`；跟随200、标题 magpie、84,212字节并含注册脚本与 `X-Magpie-Remote-PWA: installable`。`/manifest.json` 200 application/manifest+json，本地代理直接返回实际 192×192（11,552字节）、512×512（35,204字节）、180×180 PNG，`/magpie-pwa-sw.js` 200 且 `Service-Worker-Allowed: /`。
  - UI 复制根证书引导显示公开地址/首次步骤且不含 key。确认重置密钥后 Magpie PID/进程 key 变化并重建 HTTPS：旧 key 返回401，新 key 返回303并登录200，下载根 CA 字节保持不变，说明已安装应用的根信任不需因网页 key 轮换重来。关闭后 pref=false，3091/3092 从 ss 消失，宿主连接两者均 ConnectionRefused，本地3080/3425仍在运行；手机最终保持远程关闭。
  - Windows Edge 159（独立 headless 临时 profile）用当前叶证书 SPKI 校验白名单临时放行不可信链进行 Chromium CDP 验证：`isSecureContext=true`、HTTPS 根路径标题 magpie；Service Worker 支持且唯一注册已 `activated`、scope 为 origin 根、`scriptURL=https://100.75.56.41:3091/magpie-pwa-sw.js`、`controller=true`；重新访问不带 key 查询的 HTTPS 根路径仍由持久 Cookie 登录并受 SW 控制；记录到真实 `beforeinstallprompt`（platforms=[web]）；`Page.getAppManifest` errors=[]，解析到 id=/、name=Magpie 远程、start_url=/、display=standalone、192/512/180 图标；`Page.getInstallabilityErrors` 返回空数组且 Page.getAppId 有值。临时 profile 已删除。
  - **尚未实测的边界**：Windows 用户根 store 的 CA 手动导入在自动命令中停在系统确认，未完成；因此浏览器验证使用了 SPKI allowlist，不等同于已验证 Windows/Android 手动安装根 CA 的全部 UI 步骤，也未实际点击 Edge/Android Chrome 的安装菜单或验证已安装桌面/移动应用启动。Android 用户级 CA 对 IP SAN 与 Chrome 的兼容性仍需在目标远程客户端实测。引导页列出的 Windows/iOS/macOS 命令与系统步骤仅作参考，不能替代该设备实际操作验证。

- **正式发布（v4.34.0，versionCode 334，Latest）**：最终发布提交 `dc62b8c35b7e4be8e49266797e17dd5401576c24`，附注标签 `v4.34.0`（tag 对象 `7437b397c60d5dce0a7e0970e91ab96d3ff83ec9`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.34.0) publishedAt `2027-01-01T05:15:22Z`，非草稿/非预发布且为 Latest。Release APK [53092825233](https://github.com/qawse110/dsh-launcher-android/actions/runs/53092825233)、CI [53092814767](https://github.com/qawse110/dsh-launcher-android/actions/runs/53092814767)、Build APK [53092814765](https://github.com/qawse110/dsh-launcher-android/actions/runs/53092814765) 全部成功。首次提前推送的 tag 因验证前发布被显式取消且远端 tag 删除，未产生公开 Release；验证通过后才以最终通过测试的源码重新打 tag 发布。
  - 官方正式资产 `DshLauncher-v4.34.0.apk` **87,671,662 字节**，独立分块下载计算 SHA-256 `58d8b2770fab31296133faf630a4537fe8e9dbdade3b399c7b8032337b2f8d62`（与 GitHub API asset digest 一致）；aapt 核验 versionCode=334 / versionName=4.34.0；apksigner 验证 v2 通过、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3` 与既有正式发布签名一致。该正式资产已 `adb install -r` 覆盖校验/前版并确认安装成功；正式 CI 新构建与之前同源码验证 artifact 的哈希不同，上面的真机结果为同源码/同签名验证包及正式覆盖安装核验。

## v4.33.0 Magpie 配置网页 Tailscale 远程访问（versionCode 333）

- **范围**：用户确认首版仅开放 Tailscale，本机启动器生成并安全保存专属随机网页密钥，仅由用户显式复制远程链接。默认关闭，不开放 Wi-Fi/FRP/公网/mDNS。
- **凭据**：[MagpieRemoteAuth.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteAuth.kt) 生成43字符 URL-safe 随机 key，AndroidKeyStore AES-256-GCM 加密存于 noBackupFilesDir；不存明文/不写日志/不交DSH；可在设置页重置使旧链接与旧会话失效。
- **运行时**：[MagpieWebLauncher.kt](app/src/main/java/com/dsh/launcher/core/MagpieWebLauncher.kt) 使用持久 key，远程模式向官方 Magpie 注入 MAGPIE_WEB_URL 反向代理地址；[MagpieRemoteRuntime.kt](app/src/main/java/com/dsh/launcher/core/MagpieRemoteRuntime.kt) 默认关闭，仅选在线 tailscale0 IPv4，在 100.x:3091 启动专用原样 TCP 中继到 Magpie 回环网页端口，上游 gateway 仍仅回环。关闭立即撤下监听并恢复本机模式；Tailscale离线不退回其它网卡；重置先撤监听并轮换key/重启自有Magpie。StatusBridge周期确保，设置页可开关、遮蔽显示入口、显式复制完整链接、确认重置。
- **安全边界**：入口 HTTP 由 Tailscale WireGuard 加密传输；持有链接等同持有 Magpie 配置权限，可改模型来源/使用额度。只发给自己的设备、不要公开粘贴。Wi-Fi/LAN/FRP 不转发 Magpie网页；远程入口与 DSH 的账号/cookie 独立。
- **真机实测（2026-12-31，官方签名v4.33.0/332→333，803SH）**：从v4.32.3保留UID10274/数据安装，设置页默认显示「已关闭 · 不创建Tailscale监听或远程链接」。点击开启后 AndroidKeyStore 加密凭据成功、Magpie进程环境出现 `MAGPIE_WEB_URL=http://100.75.56.41:3091`，ss实际仅新增 `[::ffff:100.75.56.41]:3091`，原有127.0.0.1:3080/3190/3425保留。宿主Tailscale100.110.213.84→http://100.75.56.41:3091/：无key返回401且body302字节；带手机进程内专属key（只在测试脚本内存中读取，未输出）返回303/Set-Cookie，跟随得HTTP200、HTML标题magpie、84,117字节，未出现Sign in。设置页URL遮蔽为`?k=••••••`，显式点击复制后显示警告且UI树不含真实key。重置需确认；实际确认后Magpie PID/key变化、relay恢复，旧key访问401、新key303并Set-Cookie。关闭后3091从ss消失、宿主连接被拒绝，本机3080/3425及DSH继续运行；最终手机保持远程关闭。未测试浏览器内WebSocket交互/API写入与Wi-Fi/FRP隔离的独立负向网络捕获；代码只监听tailscale IP:3091，未增加其它入口。现有342项测试通过，但本轮未新增专门的AndroidKeyStore/Runtime自动化测试，真实测试为主要证据。

- **正式发布（v4.33.0，versionCode 333，Latest）**：发布提交 `ace166d58b290ff1a40216f2a76ed7c66c699ab2`；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.33.0) publishedAt 2026-12-31T06:31:51Z，非草稿/非预发布；Release APK [52915954794](https://github.com/qawse110/dsh-launcher-android/actions/runs/52915954794)、CI [52915954762](https://github.com/qawse110/dsh-launcher-android/actions/runs/52915954762)、Build APK [52915954695](https://github.com/qawse110/dsh-launcher-android/actions/runs/52915954695)全部成功。官方资产 `DshLauncher-v4.33.0.apk` **84,110,755字节**，SHA-256 `4912bb2cdcfa54793f8124b1c074a47dc3ef6bc0ae3d5686e244ac74b45428f2`（gh release download独立哈希与API digest一致）；aapt versionCode333/versionName4.33.0，apksigner v2正式证书ed29…与既有发布证书一致。已原地安装803SH完成真实Tailscale认证、重置失效、关闭撤下实测，测试后恢复默认关闭。

## v4.32.3 Magpie 配置页认证链接与手机操控插件注入修复（versionCode 332）

- **现象与根因**：v4.32.2 打开 Magpie 配置网页显示 Sign in 但没有可输入/可得的密码。MagpieWebLauncher 本已生成随机 MAGPIE_WEB_KEY 注入子进程，却又把 magpie web 启动日志中的 URL 作为 WebView 地址。真机已安装的 Magpie 0.1.8105 官方帮助说明：MAGPIE_WEB_KEY 可保持登录，但设置后日志不会打印 key；要取得带 key 的链接须运行 `magpie web link --addr host:port`。所以旧版加载的是无认证 URL，不是密码丢失或用户配置错误。
- **修复**：[MagpieWebLauncher.kt](app/src/main/java/com/dsh/launcher/core/MagpieWebLauncher.kt) 仍保留随机 key、仅回环服务和健康检查；启动只发布健康网关 Session，`ensureGateway`/DSH 接入不依赖网页 link 是否成功。打开配置页时在内存中执行同一 Magpie CLI 的 `web link --addr 127.0.0.1:<本次端口>`，使用同一 HOME/PATH/MAGPIE_WEB_KEY 环境，5秒超时/16KiB输出上限。用隔离 root HOME＋合成 MAGPIE_WEB_KEY 对已安装 Magpie 0.1.8105 实测：`web link` 退出0，输出官方认证 URL 使用单字母查询参数 **k**（不是 key），并核对了 host/port/query 名与 key 存在；测试只打印布尔分类，未输出真 key，临时目录已清。解析器按此真实格式只接受 http、127.0.0.1/localhost、本次端口、合法且长度≥16的 `k` 参数；裸启动日志 URL、外域、其他端口、https、错误参数/key均拒绝。link失败/超时/异常时只返回固定脱敏原因，绝不回显 stdout/stderr、URL query 或 key，**不销毁已健康 Magpie 网关进程**，不把裸 URL 作为 currentUrl；下次打开可重试。认证 URL 仅存同进程内存，沿用 currentUrl 加载 WebView，不写 prefs/文件/Intent/日志；离开页面仍清理本轮 cookie/storage。复用健康会话返回同一认证 URL而不重复运行 link。
- **测试**：全量 `./gradlew :app:testDebugUnitTest :app:assembleDebug`（本机可用 JDK17；原临时JDK21目录已被清理，未重新下载）**BUILD SUCCESSFUL**：**54个测试类 / 342 tests / 0 failures / 0 errors / 0 skipped**。`MagpieWebLogicTest` 8项（接受 `?k=` 回环URL、拒绝裸URL/错误参数/short或非法key/外域/错端口/https），`MagpieDshManagerTest` 8项（假进程验证 link 使用同端口与同 key 环境、复用不重复调用；link非零退出带敏感URL时网关保持 running/owned/进程存活，错误脱敏且裸URL不进入currentUrl）。包含随后手机操控插件 inject 修复的最终本地Debug APK **92,798,735 bytes**，SHA-256 `af2c8a2fe3d4192ec55404eb9dc36b9ef9236ea0cc3d66cf35a557086bae61a0`，versionCode332/4.32.3。
- **真机验证（2026-12-31，官方签名 v4.32.3/versionCode332）**：从官方v4.32.2保留UID10274/数据原地安装成功。实际通过设置页点击「打开配置网页」后，WebView截图显示 Magpie 中文首次配置引导「你想用 magpie 做什么? / 开始使用」，**不再出现 Sign in 或要求密码**；Magpie网关仍仅回环健康运行。认证链接只在内存中，不从UI/日志读取或展示key，未关闭Magpie鉴权。

- **手机操控插件加载修复（2026-12-31真机日志）**：官方 v4.32.2 的 DSH web.log 实际显示 `dsh-android-control (@dsh-external/dsh-android-control): Error: cannot get property "tools" without inject at apply (lib/index.js:138)`，所以插件虽已装配却无法注册 `phone_run_code`。根因是 [index.js](app/src/main/assets/extra-plugins/dsh-android-control/lib/index.js) 直接访问 ctx.tools 却未声明 Cordis 服务依赖。已加入 `export const inject = ['tools']`；Node导入核实导出 `name=dsh-android-control`、`inject=['tools']`、`apply=function`；ControlPluginContractTest 增加回归断言。修复已随官方v4.32.3安装到803SH并强制停止旧应用/重新启动：新进程完成APK内置资产同步（`.extra-plugins-synced.json` 显示 @apk:332），实际 `files/plugins/dsh-android-control/lib/index.js` 已包含 export const inject = ['tools']；重新启动后的 DSH web.log **不再出现上述 activate warning/without inject 错误**，其他插件通知正常。此次只确认了装载阶段错误消除，尚未在真实会话中调用 phone_run_code 做端到端工具动作测试。
- **正式发布（v4.32.3，versionCode 332，Latest）**：发布提交 `b3390032de9de1625256d1d0a0f72fd7d8ea75ba`，附注标签 `v4.32.3`（tag对象 `2f3bb09244a38eb5f219e3f0773ab64a097c08f0`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.32.3) 非草稿/非预发布，发布工作流 Release APK [52908300557](https://github.com/qawse110/dsh-launcher-android/actions/runs/52908300557)、CI [52908300473](https://github.com/qawse110/dsh-launcher-android/actions/runs/52908300473)、Build APK [52908300459](https://github.com/qawse110/dsh-launcher-android/actions/runs/52908300459) 全部成功。官方资产 `DshLauncher-v4.32.3.apk` **84,094,371字节**，SHA-256 `052116c5b270dc7374fa0df869fc55b81c9f4714e862b57e3fffbfa636245c4a`（gh release download完整下载独立计算与GitHub API digest一致）；aapt versionCode332/versionName4.32.3，apksigner v2正式证书 CN=DshLauncher,O=dsh、SHA-256 ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3。已安装803SH实测Magpie自动认证页和手机操控插件新资产加载；发布记录/仓库历史经安全清理，旧v4.32.0-v4.32.2标签资产未动。

## v4.32.2 SUI 远程进程等待方式根因修复（versionCode 331，已由v4.32.3取代）

- **v4.32.1 实测仍失败且不能只说成45秒不够**：官方 v4.32.1（330）在803SH从v4.32.0保留数据/UID10274升级后，Root仍自动重验成功；SUI授权仍在但实际探测不到4秒就显示「执行超时已终止」。核对 `rikka.shizuku.ShizukuRemoteProcess` 字节码：类只实现无超时 `waitFor()` 与自有 `boolean waitForTimeout(long,TimeUnit)`，没有覆写 Java `Process.waitFor(timeout,unit)`；原 `ShizukuGateway.runRaw` 与 `DeviceControlService.runPrivilegedRaw` 调用继承的默认实现会立即返回/异常，不会真正等满定时器，因此仅延长4s→45s无效。
- **修复**：[ShizukuGateway.kt](app/src/main/java/com/dsh/launcher/control/ShizukuGateway.kt) 新增 `awaitProcess(p,timeoutMs)`：`ShizukuRemoteProcess` 显式调用 `waitForTimeout(timeoutMs, MILLISECONDS)`，普通 Root `Process` 继续使用标准 `waitFor(timeout)`；实际 `id -u` 探测等待45秒、成功缓存60秒、AI调用 `DeviceControlService.runPrivilegedRaw` 的 SUI 分支共用该等待方式，超时才销毁并明确报原因。SUI/Shizuku 授权及每条确认边界不变。
- **验证**：干净 JDK21 `./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug`：**54测试类 / 339 tests / 0 failures / 0 errors / 0 skipped**；本地Debug APK **92,794,013字节**，SHA-256 `3745c3d80ab8e4ca290b47fa12ea4cca98dad398abbe14c0a28c92b1a6a81eb1`，versionCode331/4.32.2。v4.32.1(330)与v4.32.0标签均保持不动。**真机终验（2026-12-30～31，官方签名v4.32.2，versionCode331，SHA-256 c78d7537…，从v4.32.1/4.32.0保留UID10274和APatch已有授权原地升级）**：803SH 控制页实测 Root 点击后显示「已授权并验证：可截图、注入手势/按键、启动/停止应用与每条确认的 shell。」；SUI 在已注入的 Zygisk-SUI 上保留系统授权并启用，实际经 ShizukuRemoteProcess.waitForTimeout 执行只读 id -u 探测成功，UI 显示「已授权并验证：可通过 shell uid 执行特权操作。」，两项均已到达 Ready。本验证针对后端授权、实际 id -u 探测与 Ready 状态，未执行完整 AI `phone_run_code` shell 工具调用或逐条原生审批链，桌面宠物真机窗口仍另行待验。

**Tailscale LAN 真机实测（2026-12-30，官方签名 v4.32.2，803SH）**：宿主 Tailscale 节点 `100.110.213.84` 与手机 `tailscale0=100.75.56.41/32` 均在线；DSH/启动器运行后手机 `ss -lnt` 实际同时监听 `[::ffff:100.75.56.41]:3090` 与 `[::ffff:192.168.31.25]:3090`，本机 `127.0.0.1:3080` 与状态桥 `:3190` 正常，未出现 `0.0.0.0` 通配。宿主经 Tailscale 请求 `http://100.75.56.41:3090/` 得到 **HTTP 401 Unauthorized**（curl remote_ip=100.75.56.41、local_ip=100.110.213.84，DSH匿名入口响应13527字节），证明真实跨 Tailscale 对端的 TCP 中继、Tailscale IP:3090 trusted-host 与 DSH 链路均生效；伪造 `Host: evil.example` 得 **403 Forbidden**，Host 围栏仍有效。LAN 页实测显示「运行中 · Wi-Fi 固定地址 + Tailscale 可用」、Tailscale 中继监听中100.75.56.41:3090；Tailscale 访问卡片实际展示 tailscale0、100.75.56.41、`http://100.75.56.41:3090/`、可点「复制 Tailscale 地址」、独立authority/ACL/WireGuard说明。关闭 LAN 后 UI显示未开启，手机 ss 中3090两路立即消失，宿主访问Tailscale IP:3090拒绝；关闭后本机DSH重启恢复127.0.0.1:3080返回401，通过adb转发以旧`Host:100.75.56.41:3090`访问得403，证明旧Tailscale信任已撤下。重新开启并确认后，两路指定地址:3090恢复监听，宿主经Tailscale再次401、错误Host403；最终保持LAN开启/DSH运行。未使用/展示配对凭据，未完成浏览器内正式登录/配对与cookie行为，此部分如实列待验证。

- **正式发布（v4.32.2，versionCode 331，已由v4.32.3取代）**：发布提交 `945ec196c6c859af1ca0c78d6e01f0159cd1cac2`，附注标签 `v4.32.2`（tag 对象 `886de45af18e237876cb93626ab91e7725a8f628`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.32.2) publishedAt 2026-12-30T16:13:56Z，非草稿/非预发布。工作流全部 success：Release APK [52788285623](https://github.com/qawse110/dsh-launcher-android/actions/runs/52788285623)、Build APK [52788285258](https://github.com/qawse110/dsh-launcher-android/actions/runs/52788285258)、CI [52788285249](https://github.com/qawse110/dsh-launcher-android/actions/runs/52788285249)。官方资产 `DshLauncher-v4.32.2.apk` **84,094,251字节**，SHA-256 `c78d7537fc1c6da80171e85486ca3a308d49a2aae026726e9d9c08c1f01e9d11`（公开资产完整下载独立计算，与API digest一致）；aapt verCode331/verName4.32.2，apksigner v2正式证书 `CN=DshLauncher,O=dsh` SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`。v4.32.0/v4.32.1历史标签/资产保持不动，由本补丁取代Latest；真机终验两后端均显示已授权并验证，范围/限制见上。

## v4.32.1 SUI 首次实际探测超时修复（versionCode 330，已被 v4.32.2 取代）

- **真机实测发现的缺陷**：官方签名 v4.32.0（versionCode329，资产84,094,251字节 SHA-256 `5f8d86ced0027fa768ef613620106080266f6f27f41e00899f4061d0f9957d18`，正式证书 ed29…，由 v4.30.0 保留 UID10274/数据原地覆盖升级）在 803SH APatch+注入后的 Zygisk-SUI 实测：Root 点击后显示「已授权并验证」，强停重建进程后回控制页自动重新探测仍显示已验证。ShizukuProvider 日志 `Initialize Sui: true`；SUI 页面先显示服务在线尚未授权，点击后弹出原生全访问选择；用户选「仅限这一次 (Shell)」后状态转为「系统已授权 · 应用内后端尚未启用」，点击启用真实启动 uid=2000 shell app_process，但原4秒探测定时器在 SUI 冷启动完成前强杀进程，界面报「执行超时已终止」，随后重试仍反复超时。不是权限失败或伪造 Ready，而是探测等待过短。
- **修复**：[ShizukuGateway.kt](app/src/main/java/com/dsh/launcher/control/ShizukuGateway.kt) 将实际只读 `id -u` 探测等待从4秒延长到45秒，仍保留超时强杀与脱敏错误；只在实际探测成功且缓存权限仍为真时 Ready，已成功验证的缓存有效期调为60秒，AI 特权执行失败仍清除验证并可立即重验；成功后的页面 ticker 仍不周期执行特权命令，失败重试保持限频。无需修改用户已授予的 SUI/Shizuku 系统权限，不改变每条 shell 原生确认。
- **验证**：干净 JDK21 `./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug`：**54 个测试类 / 339 tests / 0 failures / 0 errors / 0 skipped**；本地 Debug APK **92,794,013 bytes**，SHA-256 `dfab4e59627aeffea8a3945a6ce3063a1a977e338f51a94aebbecfb86d0fb006`，versionCode330/4.32.1。正式发布资产/最终 Ready 真机复测见下方发布记录及后续回写。

## v4.32.0 插件后续安装、Shizuku/SUI 授权与 Root 改进、横屏桌宠几何候选（versionCode 329）

- **问题与目标**：v4.31.0 及以前，首装页的 19 项可选在线预装插件如果被跳过、安装失败或后来卸载，只能由用户自行找仓库地址重新安装。v4.32.0 在「插件与扩展」页新增“可选预装插件 · 未安装 N 个”区：只按当前 profile 实际 `dependencies` 判断，不在依赖中的目录项按 PreinstallCatalog 原顺序显示，标题/摘要/来源明确，动作「安装」；已安装的仍在原在线扩展区检查更新/卸载。首装页补充提示“本次未选或安装失败的项目，之后可在「插件与扩展」页随时安装”。内置组件、路由预设、内置控制插件和 Magpie 不在此目录安装列表中。
- **单一安装管线**：[PreinstallManager.kt](app/src/main/java/com/dsh/launcher/core/PreinstallManager.kt) 提取共享 `planCatalogInstall` / `installOne` / `effectiveEnv` / `reconcileWeave`；首装批量 `runPending` 与插件页新 `installCatalogNow` 使用同一最新版解析、目录身份/精确规格白名单校验和真实 `dsh plugin --profile web add <精确规格> --save-exact --registry=...` 命令。npm 取官方优先/镜像回退 registry latest，GitHub 目录项默认分支取完整40位 SHA；仅子进程继续注入 `pnpm_config_minimum_release_age=0`，不写全局配置、不放开构建脚本审批、trustPolicy/blockExoticSubdeps/DSH 兼容检查。以 profile 依赖实际出现且进程成功退出为安装成功；解析或安装失败显式 FAILED，不缓存 latest、不退回旧固定版、不自动重试。安装成功后重新对账 Weave 配套保护插件。
- **历史对账与重装**：[PreinstallCatalog.kt](app/src/main/java/com/dsh/launcher/core/PreinstallCatalog.kt) 新增 `missingFrom` 仅按实时已安装名称过滤；历史 skip/failed 不锁死安装。首装失败项若之后在插件页手动安装成功，`PreinstallStore.markInstalled` 使用 [PreinstallCodec.kt](app/src/main/java/com/dsh/launcher/core/PreinstallCodec.kt) `withInstalled` 原子把该项移出 `pending_ids`、把最近结果中该 packageName 改为 INSTALLED（只改本次成功项，其它失败项保留），不产生新 notice_pending、不触发下次自动重试。失败时保持原状态；用户卸载后依赖移除，目录项自动重新出现在可安装列表，可再次安装。
- **插件页交互**：[PluginManagerActivity.kt](app/src/main/java/com/dsh/launcher/ui/PluginManagerActivity.kt) 与 [MiuixPluginManagerScreen.kt](app/src/main/java/com/dsh/launcher/ui/miuix/components/MiuixPluginManagerScreen.kt) 增 `catalogAvailable` 行、`PluginRowAction.INSTALL`、`PluginConfirmKind.INSTALL_CATALOG` 确认框（说明最新版解析、仅放开 pnpm 发布冷却期、其它保护仍可能拦截、需重启 DSH）、后台单项安装、busy 互斥、脱敏日志、状态刷新。安装成功设置重启提示并放置稳定的「重启 DSH 以加载新安装的扩展」按钮（已装扩展非空时由原更新卡的「重启 DSH 以加载更新」承载）；失败保留“未安装”与可见错误，可重试；安装成功刷新后目录项自动消失并进入已安装区。仓库地址在线安装入口保持不变。
- **横屏桌宠缩小与贴边修复（2026-12-28，已按用户反馈明确症状调整；真机窗口回归仍待安装新包确认）**：用户反馈横屏桌宠变小且无法拖到屏幕边缘。原实现两处根因：① `PetDisplaySizing.scale` 用随方向变化的 `heightDp` 作比例，竖屏 1080×2280@3x 的 large 可见高度76dp，横屏2280×1080被压到约36–38dp；现改为短边/长边双约束，长边不随旋转变化，同一手机竖/横屏三档尺寸一致（large 保持76dp），只有分屏/小窗真的低于屏高24%上限时才收紧。② 原定位混用物理 `real metrics` 与应用 `resources.displayMetrics`（实机横屏 `cur=2280x1080`，`app=2028x1080`，右侧系统栏252px），拖动始终夹在 app 可用区，不能到达物理屏幕右/下边缘；现桌宠、状态条、气泡统一使用旋转感知的物理屏幕 bounds，窗口启用 `FLAG_LAYOUT_IN_SCREEN|FLAG_LAYOUT_NO_LIMITS`、API28+ `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`，拖动/坠落/轮廓/气泡/垃圾桶均用同一坐标系，可贴到物理四边（仍夹紧不越界）；新增 `OverlayGeometry.remapPosition()` 在旋转/分屏时按旧窗口移动范围映射当前位置与 `pet_home` 到新尺寸并持久化，避免跳边或走回旧方向。验证补充：`PetDisplaySizingTest` 改写为断言竖横屏同档位同高度、`OverlayRotationGeometryTest` 5 项覆盖物理四边可达、旋转往返右下锚点、异常尺寸安全夹紧；`OverlayGeometryTest` 30 项保持通过。**边界**：803SH 复现时为官方 v4.30 无活动桌宠窗口，未取得横屏 overlay 实际 `mFrame`/触摸事件；系统真实尺寸与代码路径已确认，但窗口 flags 在厂商 ROM 上是否允许覆盖系统栏并接收贴边触摸、以及横屏大小/气泡实际效果仍需安装新包后真机复核，不把纯单测当作真机闭环。测试后方向已恢复 ROTATION_0，敏感临时截图已删除。
- **Shizuku/SUI 授权请求与状态修复（2026-12-28）**：根因为仅引入 `dev.rikka.shizuku:provider:13.1.5` AAR 时只合并了 meta-data，应用合并后 manifest 缺少 `rikka.shizuku.ShizukuProvider`；API 的 `pingBinder()` 依赖 provider 写入静态 binder，官方 README 也说明 v12.1+ SUI 在 `ShizukuProvider.onCreate()` 自动初始化，因此点击请求容易无权限回调、在外授权后状态也不变。现在 [AndroidManifest.xml](app/src/main/AndroidManifest.xml) 按官方声明补齐 provider：`authorities=${applicationId}.shizuku`、`multiprocess=false`、`enabled=true`、`exported=true`、`permission=android.permission.INTERACT_ACROSS_USERS_FULL`；保留 SUI 自动初始化，不自动安装管理器。新增 [ShizukuGateway.kt](app/src/main/java/com/dsh/launcher/control/ShizukuGateway.kt)/[ShizukuControlPolicy.kt](app/src/main/java/com/dsh/launcher/control/ShizukuControlPolicy.kt)：把 binder 在线/版本、系统授权、应用内启用/显式撤销、真实 shell uid 能力分开；Shizuku/SUI 状态只有 `allow && binder && 授权 && 实际 id -u 探测为 uid2000/0` 才为就绪。`checkSelfPermission()` 已知会缓存 true，不再单凭它报 Ready；探测失败显示脱敏原因并重新请求确认，显式撤销写 `shizuku_revoked` 防止 onResume/ticker 自动恢复。回调/onResume 强制重新验证，ticker 成功不重复执行特权命令、仅失败按10s限频重试且暂停页面停止；清除/重绑 generation 丢弃迟到旧结果。设置页由策略展示“未检测服务/旧版/等待授权/系统已授权未启用/验证中/已授权可用/探测失败/应用内已停用”及对应操作。**真机复测与边界（2026-12-30，较新证据）**：首次在 803SH 安装隔离诊断包确认 provider 已注册，但日志 `ShizukuProvider: Initialize Sui: false` 且 Zygisk-SUI 为 `waiting for Zygisk injection in current system_server; not starting servers`，当时是服务端未注入。用户恢复/重启注入后再次实测（隔离包 `com.dsh.launcher.suitest`）：进程日志变为 `ShizukuProvider: Initialize Sui: true`，手机进程可见 `zygiskd64-zygisk-sui`、`sui`、`sui_shell`；应用控制页实际显示「Shizuku/SUI 服务在线，尚未授权本应用」及「请求 Shizuku/SUI 授权」，点击后系统弹出 Sui 原生全访问权限选择（始终 root / 始终 Shell / 限一次 / 拒绝）。这验证了应用侧 provider 自动初始化、在线检测和授权请求入口已恢复；**未代替用户选择授权**，因此 GRANTED/DENIED 回调、实际 `id -u` 验证和原始终端授权后的 Ready 仍待用户在安装新包后点击允许复测，不把弹窗出现等同于全链路完成。Root：APatch package_config 仅允许正式包 `com.dsh.launcher` uid10274（该机仍是 v4.30.0 无本功能），隔离诊断包 uid10275 未获授权，因此未能在已授权同一 UID 上实测。本轮把首次 Root 等待从15秒延长到60秒、保留真实 exit/stderr 原因、进程重建后对已持久化允许自动重新检测、区分 rootVerified 与 rootAllowed、失败重置应用内许可；这些仍是待已授权测试包验证的候选改进，不宣称 Root 已恢复。诊断包已卸载、临时 exported 占位已撤回并重建默认包，最终 APK 核对 ControlSettingsActivity `exported=false`、ShizukuProvider 属性仍在，哈希见下。
- **验证（2026-12-28）**：全量 JDK21 `./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**：**54 个测试类 / 339 tests / 0 failures / 0 errors / 0 skipped**；新增 `CatalogLaterInstallTest` 6 项（零依赖返回19项目录顺序、已装过滤与卸载重现；共享 planner 对 npm 注入最新版返回精确规格/白名单 registry、GitHub 返回固定完整 SHA；拒绝范围/latest/非法版本/错误 registry/错包/篡改目录/错误仓库/短提交；Store 成功仅把本次项改 INSTALLED、移出 pending、保留其它失败、不制造新 notice；未知 id 忽略）。新增 `ShizukuControlPolicyTest` 7 项（缺失服务/旧版不伪就绪、请求/等待/拒绝、外部授权未启用、显式应用内撤销不自动恢复、缓存 granted 但探测失败绝不 Ready、成功后 ticker 不重复探测、失败低频重试、binder 变化重新验证）与 provider manifest 契约断言；实际构建的 merged manifest/APK `aapt dump xmltree` 已核对 provider name=`rikka.shizuku.ShizukuProvider`、authorities=`com.dsh.launcher.shizuku`、enabled/exported=true、multiprocess=false、permission=`android.permission.INTERACT_ACROSS_USERS_FULL`。新增 `OverlayRotationGeometryTest` 5 项覆盖竖→横右下贴边保持、四角/归一化边关系、异常旧尺寸/超大新窗口安全夹紧与横→竖回移；既有 `OverlayGeometryTest` 30、`PetDisplaySizingTest` 7 及 v4.31 控制插件、Tailscale、预装/更新、FRP 等测试全部继续通过。默认包名 Debug APK **92,794,013 bytes**，SHA-256 `9f340314e4d18498177bc9be5df55bbb3697386eea0e4a7d97b9b9d3306ef94e`，versionCode 329 / versionName 4.32.0。
- **验证边界**：本轮完成源码、纯逻辑/Store Robolectric 测试、全量构建与 APK，不提交/推送/发布。当前连接手机为官方签名 v4.30.0 非 debuggable，未覆盖安装调试包以保留数据；**插件页新 UI 的真机滚动手势、真实点选安装→在线获取最新版→重启 DSH 加载→卸载后重装→失败/保护拦截展示的完整在线链路尚未真机手测**。共享安装命令沿用 v4.30 已验证的原 runPending 路径，新增重构由 plan/Store 单测与编译覆盖；实际联网安装结果仍需安装 v4.32.0 后按上述流程确认，不能把本门禁当作真机安装成功。

- **正式发布（v4.32.0，versionCode 329，已由 v4.32.1 修复发布取代 Latest）**：发布提交 `c2cebc5765892b20d577d8ebd9e85ca2141fc7e9`，附注标签 `v4.32.0`（tag 对象 `bed0ccb918013873a3bd4a486cfb2234863f88d7`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.32.0) 原发布时间2026-12-30T15:13:47Z，Release APK [52777488567](https://github.com/qawse110/dsh-launcher-android/actions/runs/52777488567)、CI [52777487259](https://github.com/qawse110/dsh-launcher-android/actions/runs/52777487259)、Build APK [52777487103](https://github.com/qawse110/dsh-launcher-android/actions/runs/52777487103) 全部成功。官方资产 `DshLauncher-v4.32.0.apk` **84,094,251字节**，SHA-256 `5f8d86ced0027fa768ef613620106080266f6f27f41e00899f4061d0f9957d18`（accessible公开资产完整重试下载独立哈希，与 API digest 一致）；aapt versionCode329/versionName4.32.0，apksigner v2 正式证书 CN=DshLauncher,O=dsh、SHA-256 ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3。该版真机发现上述 SUI 4秒超时，不移动其标签/资产；修复走 v4.32.1。
## v4.31.0 手机操控原生插件与 LAN Tailscale 通道（versionCode 328，开发中测试构建/未正式发布）

新增内置、默认关闭的 `@dsh-external/dsh-android-control`，让模型通过专用 `phone_run_code`/`phone` 对象操控手机；不访问 npm，不随普通可选插件列表按需下载。插件说明与方法表见 [插件 README](app/src/main/assets/extra-plugins/dsh-android-control/README.md)。

- **后端范围**：首版提供无障碍观察/操作 + Root（`/system/bin/su`）与 Shizuku/SUI 特权补充；ADB 仅保留接口，不实现。Shizuku 未安装/未授权时不可用；Root/SUI 等高权限后端由用户显式启用，每条特权 shell 都需原生逐条即时确认，不能记忆或自动批准。
- **AI 工具**：[lib/index.js](app/src/main/assets/extra-plugins/dsh-android-control/lib/index.js) 在 DSH 注册 `phone_run_code`；[lib/worker.mjs](app/src/main/assets/extra-plugins/dsh-android-control/lib/worker.mjs) 在无 `process`/`require`、无原生 token 的隔离子 Worker 中运行 JS，提供跨调用持久变量与 `inspect`。普通 UI 操作首次逐应用/会话原生确认；`phone` 方法覆盖能力查询、应用/窗口状态、无障碍树（密码变体脱敏）、截图、点击/长按/拖动/滚动、粘贴/输入、按键与逐条确认的特权 shell。截图保存到私有目录只留最近 3 张并由模型另用 `read_image`；不等同官方 CUA 的内嵌 ImageBlock，也不强行接管 `cua_run_code`。
- **原生隔离**：[ControlModels.kt](app/src/main/java/com/dsh/launcher/control/ControlModels.kt) 管偏好/参数化命令/内存审批；[ControlAccessibilityService.kt](app/src/main/java/com/dsh/launcher/control/ControlAccessibilityService.kt) 为与保活分离的独立无障碍服务；[ControlApprovalActivity.kt](app/src/main/java/com/dsh/launcher/control/ControlApprovalActivity.kt) 为不导出的原生风险确认页；[DeviceControlService.kt](app/src/main/java/com/dsh/launcher/control/DeviceControlService.kt) 前台服务只绑定 `127.0.0.1` 随机端口，用应用私有 bootstrap token/短期会话 token 认证。Worker 不接触桥 token；禁止操控本启动器自身、确认页与系统权限页，不自动解锁/绕过密码。停止/清除时释放原生引用并清理截图。UI 在主界面「手机操控」入口，可授权/撤销、检测 Root、进入系统无障碍/Shizuku 授权并停止控制。
- **当前验证（2026-12-28）**：干净全量 JDK21 `./gradlew :app:clean :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**：**51 个测试类 / 320 tests / 0 failures / 0 errors / 0 skipped**；新增 `ControlCommandsTest` 3（参数化/转义/Shell 分隔等）、`ControlPluginContractTest` 2（内置身份、默认关闭桥、禁止自控/确认页、逐条审批等）及 JS Worker 宿主测试。Debug APK **93,065,228 bytes**，SHA-256 `83ec95fe4afb146e2474ea9fd8a4b477c306581b649f95c7141e8bd678276cf2`，versionCode 328/versionName 4.31.0。宿主 Node 模拟原生 bridge 端到端验证了 `phone_run_code` 注册、getCapabilities/getState/screenshot/pressKey/shell RPC、截图私有落盘、跨调用持久变量及抛错后持久状态恢复；未连接真实原生桥做端到端真机手势。
- **真机验证边界**：使用 Gradle 测试属性 `-PdshTestSuffix=.controltest` 生成独立包名 `com.dsh.launcher.controltest`（正式默认包名/签名/版本大小计算不受影响）并已实际安装、启动确认可与官方签名 v4.30.0 共存，测试后已卸载且官方应用/数据未被覆盖。因首次安装引导/存储权限页面及高权限授权需要用户交互，本轮**未在真机上完成实际无障碍树/截图/点击/输入、Root/Shizuku/SUI 命令、原生审批弹窗、设置页手势及真实 DSH 进程加载 `phone_run_code` 的手测**。测试机有 APatch/`/system/bin/su`，无 Shizuku；Shizuku 反射 `newProcess` 路径与 SUI 兼容性尤其需真机验证。该功能属实验性原生插件，在上述真机项闭环前不应视为生产可用或安全审计通过；`features/control` 当前源码未提交、未推送、未发布。

- **LAN 原生 Tailscale 通道（同一未发布版本新增）**：按用户确认的方案 A，`LanAccessPolicy` 保留原 Wi-Fi/热点/以太网 RFC1918 选择和固定 mDNS；新增独立判定只接受在线、非环回的 tailscale 专用接口（`^tailscale[0-9]+$`，允许其 POINTOPOINT 标记）与严格 `100.64.0.0/10` IPv4，不把任意 tun/VPN/蜂窝或公网地址纳入。`DshPublishing` 在 LAN 总开关开启时把 `100.x:3090` 追加为 DSH 的额外 `--trusted-host`，保留固定 `.local`（或 FRP 的）`--public-url` 优先级、不改 FRP；LAN 关闭绝不信任 Tailscale。
- **双监听与撤下**：`LanAccessRuntime` 保留 Wi-Fi 中继/mDNS，另建独立 Tailscale 中继仅绑定 tailscale0 的 `100.x:3090`（不绑定 `0.0.0.0`、不跑跨隧道 mDNS、不依赖 root/ADB）。通过实际渲染脚本与当前 LAN/Tailscale 期望参数比对，Tailscale 上线、IP 变化或下线会停止旧监听并串行重启 DSH 使 trusted-host 真正加入/撤下；Wi-Fi 缺失/绑定失败与 Tailscale 缺失/绑定失败互不阻断。Tailscale 对端须在同一 tailnet 且 ACL 允许，仍使用 DSH 官方登录/配对；数值 IP authority 与 `.local`/FRP cookie 不通用，重新注册换 IP 后需重新配对。
- **LAN 页面**：状态卡分开显示 Wi-Fi 中继/mDNS 与 Tailscale 中继、活动连接；新增「Tailscale 访问」卡片，在线时显示接口/IP、`http://100.x:3090/` 与复制按钮，未检测到/监听失败给出独立状态（不误报 Wi-Fi 未连接），并更新启用风险确认与安全边界说明：只额外绑定 LAN 开启时在线 Tailscale 地址，Tailscale 段由 WireGuard 加密但入口仍是 HTTP，仅靠 ACL + DSH 认证保护。
- **Tailscale 验证（2026-12-28）**：全量门禁 **51 类 / 320 tests 全绿**，最终 Debug APK 为上面的 93,065,228 bytes / SHA-256。新增 `LanAccessPolicyTest` 共 8 项：Tailscale 接口/CGNAT 边界、POINTOPOINT 接受、错误接口/下线/环回拒绝、普通 LAN 不被抢占；`DshPublishingTest` 共 6 项：LAN/Tailscale/FRP 多 authority 顺序、去重、非法地址过滤、LAN 关闭不追加及 public-url 优先级保持。真实手机（官方签名 v4.30 非 debuggable，未覆盖其数据）只读确认 tailscale0 在线 `100.75.56.41/32`、旧版仅监听 `[::ffff:192.168.31.24]:3090`；另以同一手机 shell uid 的临时 netcat（测试后自动退出）验证 Android 平台允许在 `100.75.56.41:3090` 绑定，手机内 curl 该 Tailscale 地址收到自建响应 200。**该 netcat 仅证明系统绑定/本机路由可行，不是 v4.31 应用运行结果**；v4.31 Debug 未安装到手机/未完成应用双监听、DSH 参数重启、关闭撤下及从另一台真实 tailnet 对端的端到端访问与官方配对手测。宿主未观察到 Tailscale IP，需用户安装新版后用另一 tailnet 设备按卡片地址配对确认；IPv6-only Tailscale、ACL/休眠/换 IP 场景未实测，均列待验证。
## v4.30.0 预装最新版与在线扩展更新（versionCode 327）

- **预装不再固定安装版本**：[PreinstallCatalog.kt](app/src/main/java/com/dsh/launcher/core/PreinstallCatalog.kt) 仍固定 19 项身份、标题、摘要与历史验证基线，但 npm 项不再把旧的 `@x.y.z` 直接传给安装器；顾问开发版不再固定历史提交。`PreinstallManager` 在每个待装项真正执行前调用 [PluginReleaseSource.kt](app/src/main/java/com/dsh/launcher/core/PluginReleaseSource.kt)：npm 查询包元数据 `dist-tags.latest`（官方 `registry.npmjs.org` 优先，失败回退 `registry.npmmirror.com`），顾问端查询其固定 GitHub 仓库默认分支 `HEAD` 的 40 位提交。解析失败该项明确失败，不偷偷回退目录里的旧版；每个解析结果仍须通过目录身份白名单精确校验（该包名 + 精确 SemVer，或该仓库 + 全 SHA），再经官方 `dsh plugin --profile web add` 安装并 `--save-exact`。预装选择/结果编码未变。
- **预装页说明**：[PreinstallActivity.kt](app/src/main/java/com/dsh/launcher/ui/PreinstallActivity.kt) 不再展示固定 `@x.y.z`/固定提交作为安装目标，改为 npm 安装时解析 `latest`、GitHub 安装时解析默认分支最新提交；明确提示为获取刚发布版本只放开 pnpm 发布冷却期，构建脚本审批与 DSH 兼容检查仍生效，最新版仍可能被拒绝。
- **插件页检查与更新**：[PluginUpdateLogic.kt](app/src/main/java/com/dsh/launcher/core/PluginUpdateLogic.kt) 纯规则识别 profile `dependencies` 来源（npm、GitHub URL/#ref、本地 file/link/workspace、非支持来源），严格比较 SemVer 并在需要时从 `pnpm-lock.yaml` 根 importer 只读解析已安装 Git 提交。`PluginManagerActivity` 进入/刷新后后台自动检查（并发上限 4，代数防旧结果回写）；每条在线扩展显示当前版本、来源与检查/可更新/已最新/失败状态，提供「重新检查」、单项「更新」与「全部更新至最新版」。内置 5 组件、路由预设、随包/本地依赖不检查不更新；npm 与所有通过 GitHub 安装的在线扩展（含顾问开发版）均覆盖。
- **更新执行与生效**：[PluginUpdateManager.kt](app/src/main/java/com/dsh/launcher/core/PluginUpdateManager.kt) 在点击确认后对每项重新解析最新目标（不信任检查缓存）：npm 以 `包名@精确最新版本 --save-exact --registry=<返回最新版的官方/备用源>` 走同一官方 CLI；GitHub 解析默认分支最新 HEAD，以 `github:owner/repo#<完整SHA>` 重新安装。每项独立记录结果，失败继续其余项，成功按实际安装清单版本/提交刷新；用户确认前显示风险说明。更新完成后若 DSH 原本运行，提示需重启并显示「重启 DSH 以加载更新」按钮，成功重启后清除提示；不自动中断正在使用的 DSH。
- **仅放开 pnpm 发布冷却期**：执行更新与预装的子进程仅注入 `pnpm_config_minimum_release_age=0`；不写 `.npmrc`/全局或 profile 配置，不传 `dangerouslyAllowAllBuilds`、`--ignore-scripts=false`、`allow-version`/`--accept-risk`，不关闭 `trustPolicy`/`blockExoticSubdeps`，不自动写 `allowBuilds`。依赖构建脚本审批、可信度/异常来源保护与 DSH 官方版本兼容性预检继续拦截；因此需要构建授权或声明不兼容 DSH 的最新插件仍会更新失败并保持原版本，日志给出官方原因。
- **真实 pnpm 验证（宿主，官方 pnpm 11.7.0 与安装器一致）**：使用当前刚发布的 `dsh-context@0.101.1`（registry 时间 `2026-12-27T15:37:07.197Z`）在临时目录实测：显式启用 `minimumReleaseAge=1440` 时默认安装被拒（`ERR_PNPM_NO_MATURE_MATCHING_VERSION`，exit 1，未写入 package.json）；同一命令仅将子进程 `pnpm_config_minimum_release_age` 设为 0 后成功安装精确版（exit 0，package.json 为 `"dsh-context": "0.101.1"`）。`pnpm config list` 实测该 env 仅使 `minimumReleaseAge=0/null strict`，`dangerouslyAllowAllBuilds`、`ignoreScripts`、`trustPolicy`、`blockExoticSubdeps`、`allowBuilds` 均未设置。测试临时目录已删除。
- **只读真实来源检查**：宿主按解析器相同 HTTP 逻辑查询官方 npm，`@liustack/modsearch`→`5.10.19`、`dsh-context`→`0.101.1`、`@weibaohui/dsh-continue`→`0.4.0`、`dshmarket`→`1.89.1`，均确认 `dist-tags.latest` 存在于 `versions`；顾问仓库 GitHub `commits/HEAD` 返回当前基线 `b517dda3c393…` 的 40 位 SHA。说明“最新版”确实会高于 v4.29.1 的固定清单，而顾问仓库当前未前进。
- **最终门禁**：JDK21 `./gradlew :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**，**49 个测试类 / 311 tests / 0 failures / 0 errors / 0 skipped**。新增 `PluginUpdateLogicTest` 5（SemVer、来源分类、Git 锁文件解析、精确规格）、`PluginReleaseSourceTest` 5（官方源/备用源、错误响应、Git SHA/限频/格式，全假 HTTP 注入不联网）、`PluginUpdateManagerTest` 4（执行前重解析、实际 registry/save-exact、Git 全 SHA、顺序失败继续，并断言执行环境只有发布冷却期开关且不含脚本/信任/兼容豁免）；`PreinstallCatalogTest` 7 改写为身份/动态解析白名单/编解码回归。Debug APK **92,666,017 bytes**，SHA-256 `3ce05a258571f078acb701bc148b35c066461543502bd331680cf1f01bcc2974`。
- **未在真机执行的部分**：当前连接的手机安装的是正式发布签名的 v4.29.1（非 debuggable），本轮未卸载用户正式版/清除其数据来安装 Debug 包。因此新插件页的自动检查/更新按钮、确认弹窗、重启提示的实屏布局与手势，以及完整 `dsh plugin add/update` 对真实 DSH profile 的在线更新/失败回退，仅通过编译、纯规则/假响应/注入 runner 测试及宿主 pnpm 实测覆盖；真机手测仍待安装新版本后确认。GitHub 私有仓库、非默认分支、需 `prepare` 构建的插件保持失败提示而不自动授权。
- **正式发布（v4.30.0，versionCode 327）**：发布提交 `3d6b562b300c5e1d49a62c140e6040fc88c24adb`，附注标签 `v4.30.0`（tag 对象 `6ec2b942bc0fda2910376075d9e67e529ec191cd`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.30.0) 已正式发布为 Latest（非草稿、非预发布，`publishedAt=2026-12-28T03:38:03Z`）。全部工作流成功：Release APK run [52217749684](https://github.com/qawse110/dsh-launcher-android/actions/runs/52217749684)、Build APK run [52217749558](https://github.com/qawse110/dsh-launcher-android/actions/runs/52217749558)、CI run [52217749595](https://github.com/qawse110/dsh-launcher-android/actions/runs/52217749595)。
  - 官方资产 `DshLauncher-v4.30.0.apk` **83,999,969 字节**，SHA-256 `6c8a1f11d8fa89a09a4bae5ee696009321966882c576c077edc2bfaabf0dca3c`（`gh release download` 完整下载独立计算哈希，与 GitHub API asset digest 一致）；`aapt` 核验 `versionCode=327`、`versionName=4.30.0`；`apksigner` 验证 APK Signature Scheme v2 通过、唯一证书 DN `CN=DshLauncher, O=dsh`、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`（与 v4.25.0 起发布证书一致）。正式 CI 签名包与本地 Debug 包大小、哈希和签名不同。
  - 发布说明已核验包含预装安装时解析最新版、插件页单个/全部更新、仅放开 pnpm 发布冷却期的安全边界、宿主机真实 pnpm 实测及 49 类/311 项验证结果，并保留签名/安装说明；新插件页真机手势/完整在线更新仍待安装正式新版后手动确认。

## v4.29.1 Android 上官方 frpc 的 DNS 解析修复（versionCode 326）

- **根因**：v4.29.0 用官方纯 Go 静态 frpc 时没有生成顶层 `dnsServer`。Android 没有可供该进程读取的 `/etc/resolv.conf`，Go 解析器回退到 `[::1]:53`；当 `serverAddr` 是域名而非 IPv4（例如真实用户配置的 `frp-hat.com:8088`）时，日志每约 10 秒出现 `lookup frp-hat.com on [::1]:53 ... connection refused`，frpc 从未到登录/注册代理阶段，因此公网端口不可达。此前集成测试用 `127.0.0.1` 未覆盖域名解析路径。
- **修复**：新增 [FrpDns.kt](app/src/main/java/com/dsh/launcher/core/FrpDns.kt)，运行时通过 `ConnectivityManager.activeNetwork` + `LinkProperties.dnsServers` 读取当前网络系统 DNS；纯策略优先第一个可用 IPv4 单播地址，跳过 loopback/any/link-local/multicast，仅在无 IPv4 时回退全局/ULA IPv6，不硬编码公共 DNS、不需要 root。`FrpConfig.buildToml` 新增可选 `dnsServer`（默认 null 保持旧调用兼容），仅域名型 `serverAddr` 输出顶层 TOML 行；IPv4 字面量不输出。DNS 属于当前网络而非用户设置，不写入 `FrpSettings`/SharedPreferences；`FrpConfigImport` 接受新生成配置里的 `dnsServer` 但忽略其设备相关值。
- **生命周期与错误**：[FrpRuntime.kt](app/src/main/java/com/dsh/launcher/core/FrpRuntime.kt) 把本次选中的 DNS 同时用于配置文本、写入与 SHA-256 哈希；轮询 ensure 在系统 DNS 改变时重写私有 `frpc.toml` 并重启 frpc。域名型地址但无可用系统 DNS 时停止旧实例、不生成会回退 `[::1]` 的配置并显示“当前网络没有可用的系统 DNS，无法解析 frps 域名…”；恢复网络后自动重试。frpc 的 lookup/no such host/server misbehaving 错误归为可操作的“无法解析 frps 域名（系统 DNS：…）”并保留脱敏原文于日志；login failed/connection error 不误归为 DNS。token 继续替换 `***`。UI 状态卡新增当前系统 DNS 与进程存活时的“最近错误”，不伪报已连接。
- **最终门禁**：JDK21 `./gradlew :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**，**46 个测试类 / 297 tests / 0 failures / 0 errors / 0 skipped**。新增 `FrpDnsTest` 4（IPv4 优先、IPv6 回退、拒绝非数字/环回/链路本地/any/多播、IPv4 字面量识别）；`FrpConfigTest` 6（新增 dnsServer 仅按需生成与 TOML 转义）；`FrpConfigImportTest` 8（新增含 dnsServer 的新生成配置可导入且不持久化 DNS）；原 `DshPublishingTest` 4、`FrpInstallerTest` 6 等保持通过。Debug APK **92,616,865 bytes**，SHA-256 `73ae2788ec1cf8a77db89ddc5f3b1f974204ee8d11e09c3aa94243bb90fa0435`。
- **真机主号验证（803SH Android 11 arm64，Wi-Fi LinkProperties DNS 含 IPv6 ULA 与 IPv4 `192.168.31.1`）**：安装 v4.29.1/326 后保留并自动使用真实用户已保存配置，生成配置新增 `dnsServer = "192.168.31.1"`；修复前每10秒 `lookup ... [::1]` 报错消失，frpc 成功解析 `frp-hat.com` 并实际到达 Sakura 节点，界面显示系统 DNS 与真实服务器回应 `invalid configuration in upstream client, make sure token and user was set correctly`。因此 **DNS 缺陷已修复，但该 Sakura 定制节点仍拒绝上游 frpc**（Sakura 需要其定制客户端/协议；本补丁不把访问密钥当 token 绕过，也不宣称 Sakura 连通）。测试结束后将真实用户原配置按设备私有备份逐字节恢复（恢复前后 SHA-256 一致、16位访问密钥仍在、enabled=true、`frp-hat.com:8088`/TCP 21883/TLS false/HTTPS off），未回显或改写访问密钥。
- **域名入口正向端到端**：使用临时官方 frps v0.72.1 Windows amd64（仅测试，官方 zip SHA-256 `a84999c49c57a6a984b294b569b4432529a526d3772e213da21eb8a2802f4e25`）监听宿主 17000/HTTPS 443，`adb reverse tcp:17000` 连接手机；合成测试配置 `serverAddr=test.localtest.me`（手机 Android 系统解析确认 127.0.0.1）与 `192.168.31.1` 自动 DNS、TLS 开启、合成测试 token、TCP 16080、HTTPS 同域名 + 临时自签证书。frps 日志确认 `client login info ... version [0.72.1] ... os [linux] arch [arm64]` 并注册 `[dsh-68d8deba-tcp]` 与 `[dsh-68d8deba-https]` 成功；DSH 启动公告为 `https://test.localtest.me/?token=<已脱敏>`；宿主经 frps 用 `Host: test.localtest.me:16080` 匿名访问 TCP 返回 DSH 401、错误 Host 返回 403，HTTPS `--resolve` + 测试 CA 返回 401、错误 SNI 握手失败，携带进程 token 经 HTTPS 兑换返回 303 且发放 Secure/HttpOnly/SameSite=Strict 官方会话；UI 显示 `运行中 · frpc 已连接 frps`、系统 DNS `192.168.31.1`，合成 token 未出现在 UI。
- **解析失败与隔离**：合成配置使用不可解析域名 `does-not-exist.invalid`（DNS 仍为 `192.168.31.1`）：frpc 不退出并持续重试，UI 明确显示“最近错误：无法解析 frps 域名（系统 DNS：192.168.31.1）；请检查服务器地址、当前网络或系统 DNS 设置。”，登录状态为未连接；DSH 本机 `127.0.0.1:3080` 经 adb forward 仍返回 401，LAN `:3090` 监听保留。系统 DNS 随 Wi-Fi/移动数据切换的实机换网未强制实测，由运行期哈希/重选策略覆盖；无系统 DNS 时停止并提示的分支由纯策略单测覆盖，真实 Private DNS/严格按应用 VPN DNS 可用性需按网络环境判断。
- **清理与边界**：临时 frps、测试证书/私钥、合成 prefs、诊断副本与测试截图均删除；主号真实配置已恢复，测试无合成凭据残留，`.dsh/.credentials.yaml` 仍仅保留原有设备记录（未新增远程测试绑定）。本轮只修 DNS 并升 v4.29.1/326；未实现 Sakura 引擎。
- **正式发布（v4.29.1，versionCode 326）**：发布提交 `482f605432b0fe66dfd7d48fc4eb3babe518e425`，附注标签 `v4.29.1`（tag 对象 `019625cfb174b8cf91cc8992fab98d8a91ae91f0`）；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.29.1) 已正式发布为 Latest（非草稿、非预发布，`publishedAt=2026-12-27T09:12:42Z`）。全部工作流成功：Release APK run [52085954479](https://github.com/qawse110/dsh-launcher-android/actions/runs/52085954479)、Build APK run [52085954023](https://github.com/qawse110/dsh-launcher-android/actions/runs/52085954023)、CI run [52085954071](https://github.com/qawse110/dsh-launcher-android/actions/runs/52085954071)。
  - 官方资产 `DshLauncher-v4.29.1.apk` **83,967,201 字节**，SHA-256 `18808a50a8acdc96e3bab6dade64c8e69540dcc2819bcb91df59de3d3754c634`（`gh release download` 完整下载独立计算哈希，与 GitHub API asset digest 一致）；`aapt` 核验 `versionCode=326`、`versionName=4.29.1`；`apksigner` 验证 APK Signature Scheme v2 通过、唯一证书 DN `CN=DshLauncher, O=dsh`、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`（与 v4.25.0 起发布证书一致）。正式 CI 签名包与本地 Debug 包大小、哈希和签名不同。
  - 发布说明由 [release.yml](.github/workflows/release.yml) 生成并已核验包含 v4.29.1 DNS 修复、46 类/297 项验证结果、Sakura 定制协议不在本版支持范围及签名/安装说明。
## v4.28.0 PTC 长任务进度反馈与桌宠三档缩小（versionCode 324）

- **桌宠尺寸进一步调小**：参考机（360dp 宽 / 760dp 高）三档可见身体高度从 v4.27.0 的 56/76/100dp 调整为 **小 40dp / 中 56dp / 大 76dp**（中号缩小约 26%、小号缩小约 29%），Codex 与 DSH-Go 继续共用同一套 `PetDisplaySizing`、不透明轮廓裁剪与底部中心锚点；其余屏幕仍按短边/高度等比缩放、屏高 24% 封顶、28dp 保底。
- **为什么 PTC 模式下长时间“没消息”**：PTC 把多次工具调用封装进一次 `run_code` 程序内执行，程序跑完前模型不产出新的 `assistant/message` 正文，而旧 `dsh-status-bridge` 只处理 `turn/start`、`user/message`、`assistant/chunk`、`assistant/message`、`turn/end`，导致工具调用、PTC 子调用、审批、压缩、重试在界面上全部退化成默认“dsh 运行中”。
- **状态桥插件升级（v0.1.1 → v0.2.0）**：新增纯状态机 `lib/state-machine.mjs`（`lib/index.js` 仅保留 HTTP 与事件接线），在 `/status` 中新增结构化字段 `phase`（`model`/`ptc`/`tool`/`approval`/`compact`/`retry`）、`activityText`、`activityDetail`、`toolName`、`subToolName`、`ptcSubCalls`、`ptcErrors`、`phaseStartedAt`、`progressUpdatedAt`、`actionId`、`actionKind`：
  - `run_code`/`cua_run_code` 的 `tool/call` 立即进入 `ptc`；随后 `tool/ptc-dispatch-start` 每次递增子调用次数并显示「PTC 调用 XX · 第 N 次」，同时刷新 `progressUpdatedAt`（长时间无子调用时由 Android 端按本机时钟与 `phaseStartedAt` 之差展示「已用 X 分 Y 秒」）；`tool/result` 回到整理结果阶段。
  - `approval/asked` 切为 `approval` 并显示「等待审批：工具名」（`approval/decided` 恢复）；`compaction/start`、`llm/retry` 同步展示对应阶段；`step/start` 跟踪步数。
  - **严格隔离正文与进度**：`lastText` 仍只存 AI 正文，进度只放 `activityText`，因此 Android `PetSpeaker.speakContent` 绝不会朗读工具参数或把进度误判为新正文导致重读。`activityDetail` 只提取非敏感摘要键（`command`/`file_path`/`query` 等）并截断到 26 字，敏感键（password/token/secret/api_key 等）一律忽略。
  - **会话隔离**：跟踪 `state.sessionId`，非当前活跃会话的后台工具事件不会覆盖主会话展示；热重载时通过 `globalThis` 单例保持状态与流式缓冲连续。
- **Android 双轮询通道、展示与通知一致**：`StatusBridgeService` 与 `KeepAliveAccessibilityService` 两条独立轮询 `/status` 的通道都解析新的 `BridgeProgress` 并传给 `BridgeOverlayManager.update(..., progress)`。状态条和桌宠气泡优先显示 `progressLabel`（PTC 超过 20s 追加已用时长；工具阶段拼接安全摘要），不再退回默认“dsh 运行中”；前台服务通知去重 key 纳入 `phase/activityText/ptcSubCalls`，PTC 推进时系统通知内容同步刷新，并在超过 20s 后按每 15s 时间桶显示已用时长（通知本身 `IMPORTANCE_LOW` 无声，不会响铃轰炸；普通工具或 PTC 不再叠加“正在调用工具”语音以免吞掉 PTC 提示）。
- **关键阶段语音**（受现有 `pet_tts` 开关控制，`PetSpeaker.speakProgress` 按 `ProgressSpeechPolicy` 限频）：进入 `approval` 立即优先提醒一次「需要主人审批一下」；每次新进入 PTC 阶段（冷却 20s）提示「开始运行代码程序」；PTC/工具持续运行超过 30s 时提示一次当前已用时长，且两次长任务提醒间隔至少 60s。普通子调用次数变化不播音，AI 正文朗读队列忙时普通提示让路、不打断正文。
- **本版验证（v4.28.0/324 打包前门禁；真机验收受设备不可达限制，见末条）**：
  - 宿主 Node 状态机断言全过：覆盖 `turn/start → run_code → 多次 ptc-dispatch-start/ptc-dispatch → approval/asked/decided → compaction/start/end → tool/result → text-delta → turn/end` 及后台 `s2` 事件隔离、`lastText` 不被污染、`actionId` 只在阶段切换递增、敏感参数不外泄；另起 HTTP 服务验证 `/status` 序列化包含新进度字段且不泄露内部 `_topCallIds`。插件 `index.js` 与 `state-machine.mjs` `node --check` 通过。
  - JDK21 `./gradlew :app:testDebugUnitTest :app:assembleDebug` **BUILD SUCCESSFUL**：**37 个测试类 / 249 tests / 0 failures / 0 errors / 0 skipped**（新增 `BridgeProgressTest` 6 项含忙碌不吞提示重试，更新 `PetDisplaySizingTest` 为 40/56/76dp 基准并修正 20s/30s 长任务阈值时钟边界）。本地 Debug APK **92,451,505 bytes**，SHA-256 `f1d31d186a3c6ed39e4b1b3d88114d98eb61ad0a8847ad46c909a892af4356d2`（在 v4.28.0/324 树上重跑所得；正式 CI 签名 APK 见下文发布记录）。
  - **未做真机实测**：本轮执行时测试机 USB 未连接，网络 adb `192.168.31.46:5555` 多次连接超时（10060），故真机三档尺寸量取与真实 PTC 会话下悬浮窗/通知/语音联动尚未上机验证；带模型 API Key 的完整真实 PTC 对话也未跑。

- **正式发布（v4.28.0，versionCode 324）**：发布提交 `167ee44a8c26c39c27728396854e6c8e0bd08b31`，附注标签 `v4.28.0`；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.28.0) 已正式发布为 Latest（非草稿、非预发布，`publishedAt=2026-12-26T00:43:09Z`）。全部工作流成功：Release APK run [51872114451](https://github.com/qawse110/dsh-launcher-android/actions/runs/51872114451)、Build APK run [51872104702](https://github.com/qawse110/dsh-launcher-android/actions/runs/51872104702)、CI run [51872104646](https://github.com/qawse110/dsh-launcher-android/actions/runs/51872104646)。
  - 官方资产 `DshLauncher-v4.28.0.apk` **83,867,489 字节**，SHA-256 `d6ed7d2c2705502d9af94774c2c2ff0e59f4997610e15da38145dfcebcd4aaf2`（独立并行分块下载计算结果与 GitHub API asset digest 一致）；`aapt` 核验 `versionCode=324`、`versionName=4.28.0`；`apksigner` 验证 APK Signature Scheme v2 通过、唯一签名证书 DN `CN=DshLauncher, O=dsh`、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`（与 v4.25.0 起轮换后证书一致）。正式 CI 签名包与上文本地 Debug 包大小、哈希和签名不同。

## v4.27.1 PTC `run_code` worker 的 Android 动态库加载修复（versionCode 323）

- **现象与根因**：Android 上会话调用 `run_code` 时，PTC worker 一启动就退出并报 `CANNOT LINK EXECUTABLE ".../files/node/bin/node": library "libz.so.1" not found`（`worker-exit`）。`files/node/lib/libz.so.1` 实际存在；原因是上游 `@deepseek-ai/dsh-ptc-runtime-node@0.3.0-rc.4` 在 `worker.start()` 里把 worker 环境构造成 allowlist，只保留 `PATH`/`TEMP` 等少数启动变量，子进程因此丢掉了启动器本来就导出的 `LD_LIBRARY_PATH`，而内置 Termux Node 的 `libz.so.1` 等私有库位于 `files/node/lib`。设备只读实测：裸跑 `files/node/bin/node --version` 报同一 `libz.so.1` 错误；只补 `LD_LIBRARY_PATH=<files>/node/lib:<files>/termux/usr/lib` 即正常输出 `v24.24.0`，仅补 `LD_PRELOAD` 仍失败。
- **修复位置与跨版本策略**：`app/src/main/assets/stub-dsh.mjs` 第 8 项兼容修复。**不绑定具体 DSH/PTC 版本号**：只在 `process.platform === "android"` 下工作，按包名 `@deepseek-ai/dsh-ptc-runtime-node` 扫描 `.pnpm` 下全部同名包目录（校验各自 `package.json` name，避免多版本共存时漏修），再用语义锚点正则（识别 `const env|workerEnv = Object.fromEntries(Object.keys(process.env).filter(... STARTUP_ENVIRONMENT_NAMES ... ELECTRON_RUN_AS_NODE ... [key, void 0]))` 这一形态，允许变量名 `env`/`workerEnv` 和过滤集合常量名变化）匹配 `lib/index.js`；命中恰好 1 行时才插入恢复块（marker 不变：`// dsh-launcher android ptc worker env v1`）。恢复块再次确认 `process.platform === "android"`，仅把父进程已导出的固定白名单写入 worker env：`LD_LIBRARY_PATH`、`LD_PRELOAD`、`HOME`、`TMPDIR`、`PREFIX`、`SSL_CERT_FILE`、`SSL_CERT_DIR`、`OPENSSL_CONF`、`TERM`、`LANG`、`LC_ALL`。
- **安全与兼容边界**：不透传 `NODE_OPTIONS`、`DSH_*`、`DEEPSEEK_API_KEY` 或任何 `*KEY/*TOKEN/*SECRET`、也不做 `...process.env` 全量合并；worker 子进程原有清理逻辑继续生效。写入采用同目录临时文件 + `renameSync`，有 marker 时跳过（幂等）。锚点缺失、命中多处或写入失败时不修改目标文件、打印 `WARN` 并将本次 `stub` 退出码设为 `1`；`runAndroidStubOnce` 原有逻辑在退出非零时不写 `.stub-applied`，下次启动会重试（不阻断 `dsh web` 启动）。无需改 `adapterRevision`（marker 含 stub 哈希），且已打好 marker 的包会直接跳过（幂等）。这样上游后续发布新版本、小版本或变量名/过滤集合常量名变化的版本时都能自动生效；**若上游彻底重构掉这一 `Object.fromEntries(Object.keys(process.env).filter(...))` 表达式**，补丁会安全跳过并报警告而不破坏文件，届时需按新产物结构更新正则锚点。
- **本版验证（2026-12-25，v4.27.1/323 打包前门禁；真机验收在 4.27.0/322 上先行完成，marker 行为等价）**：
  - JDK21 `./gradlew :app:testDebugUnitTest :app:assembleDebug` → **BUILD SUCCESSFUL**，全量 **36 个测试类 / 243 tests / 0 failures / 0 errors / 0 skipped**（含跨版本契约更新后新增 `StubPtcWorkerEnvTest` 4 项）；跨版本版 本地 Debug APK **92,448,435 bytes**，SHA-256 `055e3b121c3b90608f92887b644424b2b26b5c2f2a1d6a2b0f8a4dcd8e0fd3a9`（在 v4.27.1/323 树上重跑所得；正式 CI 签名 APK 见下文发布记录）。宿主机 `node --check` 对 `stub-dsh.mjs` 和改写后的 `lib/index.js` 均通过；宿主侧 fixture 连续运行两次 stub：第一次 `ptc runtime android worker env patched`，第二次 `already patched`，marker 计数保持 1。
  - 真机 803SH（Android 11 arm64）`adb install -r` 覆盖安装后，由启动器 `dsh_start` 启动流程触发 `stub-dsh.mjs` 重打补丁（marker `apk:322|dsh:0.3.0-rc.4|adapter:12|stub:-811861216` 已写入，设备 `lib/index.js` 只含 1 处 marker）。用临时设备侧 harness（`Context` + 真实 `LocalSubprocessRuntime` + 补丁后的 `NodePtcRuntime`）执行 `console.log(2 + 2)`，返回 `{"output":[{"type":"text","text":"4\n"}],"sandbox":{"mode":"danger-full-access","denied":false}}`，不再出现 `libz.so.1` / `worker-exit`；harness 用完已从 `files/tmp` 删除。
  - **未覆盖说明**：本轮未走带模型 API 凭据的完整 LLM 对话里调用 `run_code` 的端到端链路。另观测到在已打开过多个插件/组件的 profile 上冷启动 `dsh web` 首次启动耗时超过启动器 90s 的就绪等待窗口（日志最终显示 `未在 90 秒内就绪`，但稍后进程 15233 仍在 `127.0.0.1:3080` 正常监听并返回 `401 Unauthorized`），该冷启动耗时现象与本次 PTC 环境补丁无直接关联，暂未在本次改动里调大超时。

- **跨版本兼容性补验（去版本闸后）**：宿主机用真实 0.3.0-rc.4 `lib/index.js` 与模拟新版本 `0.9.0-rc.5`（改 `const workerEnv` 变量名）放入同一 `.pnpm` 同时跑两次 stub：两者同时被识别补丁、第二次输出 `already patched`、marker 各为 1，`node --check` 均通过；把模拟新版锚点结构改为 `mergeWorkerEnv(...)` 后重跑，确认目标文件字节哈希未变、`broken_rc=1` 且日志 `found 0; not patched`；旧版本那份已有 marker 的文件继续幂等跳过。真机 803SH 覆盖安装新 Debug 后通过启动器 `ConsoleActivity --ez dsh_start true` 流程自动复制新 `files/stub-dsh.mjs` 并由启动器重跑（`files/stub-dsh.mjs` 含 `findPtcPackageDirs`），`flow.log` 输出两条带版本后缀的 `already patched: <path> (0.3.0-rc.4)`（分别匹配 `.pnpm` 真实目录条目与扁平符号链接目录，指向同一物理文件）以及 `=== android fixup done ===`，本次 stub 正常完成；设备 `lib/index.js` marker 计数仍为 1，`node --check` 退出码 0。

- **正式发布（v4.27.1，versionCode 323）**：最终发布提交 `dc6ade92f0f6edfd6c0f69780981807c0333603f`，附注标签 `v4.27.1`（在首次推送 `e40b141` 后因 release.yml 的 `NOTES="..."` 中反引号触发 bash 命令替换导致 Release 步骤退出 127 而失败，已改用单引号 heredoc 写 notes-file 并通过 `--notes-file` 传参，修复并移动标签后成功发布；期间也临时出现过带 `[skip ci]` 的中间提交 `f454109`，已被最终提交取代）。主分支 `main` 已同步到该提交。[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.27.1) 已正式发布为 Latest（非草稿、非预发布，`publishedAt=2026-12-25T00:39:52Z`）。最终工作流全部成功：Release APK run [51695012925](https://github.com/qawse110/dsh-launcher-android/actions/runs/51695012925)、Build APK run [51694995562](https://github.com/qawse110/dsh-launcher-android/actions/runs/51694995562)、CI run [51694995549](https://github.com/qawse110/dsh-launcher-android/actions/runs/51694995549)（此前失败 run `51693582201` 为引号问题修复前记录，不对应最终发布资产）。
  - 官方资产 `DshLauncher-v4.27.1.apk` **83,848,447 字节**，SHA-256 `c6d32803904d95ea2d95896b824ccb1a9a70b542b81304eced0a2bbba3218ed8`（独立并行分块下载计算结果与 GitHub API asset digest 一致）；`aapt` 核验 `versionCode=323`、`versionName=4.27.1`；`apksigner` 验证 v2 签名通过、唯一签名者 DN `CN=DshLauncher, O=dsh`、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`（与 v4.25.0 起轮换后证书一致）。正式 CI 签名包与上文本地 Debug 包大小、哈希和签名不同。

## v4.27.0 Miuix 0.9.5-rc06、桌宠轮廓与 Weave 保护插件（versionCode 322）

本版包含 Miuix 0.9.5-rc06 全界面升级、桌宠可见尺寸与轮廓统一、真实创意工坊桌宠包验证、DSH WebView 空白修复与 Weave 压缩偏好保护插件。

原生启动器页面已从手写 Android View 迁移到 [Miuix](https://github.com/compose-miuix-ui/miuix)（Apache-2.0，Compose Multiplatform），并升级到 **0.9.5-rc06**：`miuix-ui-android` / `miuix-preference-android` / `miuix-icons-symbol-android`。为此工具链整体升级到 JDK 21 + Gradle 9.9.3 + AGP 9.5.3（内置 Kotlin）+ Compose 编译器插件 2.5.0 + compileSdk 37.2 / buildTools 37.0.0；minSdk 24 与 targetSdk 28 不变。

- **覆盖范围**：主界面、设置、预装选择、插件管理、控制台、悬浮窗/桌宠设置、宠物创意工坊全部改为 Miuix 页面骨架与官方组件：`Scaffold` + `TopAppBar`（二级页折叠大标题、根页紧凑）、`Card`/`SmallTitle` 分组、`BasicComponent` 行、`SwitchPreference`/`CheckboxPreference`/`RadioButtonPreference`、`TextField`(state) 输入、`TabRow` 页签、`Snackbar` 一次性反馈与 `OverlayDialog` 确认弹窗。Activity 只持有服务、安装、CLI、配置与生命周期等业务状态，UI 由不可变 Compose 状态投影。
- **旧视图双轨清除**：删除手写 View 构建器、`Ui.kt`（Material 编程式 UI helper）、`DynamicColors`/`Ui.applyDynamicColors` 调用、原生 `Toast`/`AlertDialog` 与不再使用的 widget 导入（净删除约 2,600 行）。
- **专用视图保留**：DSH Web 页面本体、TerminalView/PTY 与桌宠绘制不迁移；WebView 与终端只用 Miuix 重新承载外壳（无顶栏沉浸宿主、加载/错误覆盖层、状态行与快捷键条），通过 `AndroidView` 复用原实例，避免破坏会话、键盘、返回手势和输入语义。
- **WebView 宿主布局修复**：`AndroidView` 以子 View 的 `LayoutParams` 决定测量方式；托管 WebView 必须显式 `MATCH_PARENT`，否则进入 wrap-content 高度模式，页面 `html/body { height:100% }` 会坍缩为 0 并被 `overflow:hidden` 裁成空白。`WebViewActivity` 与 `MagpieConfigActivity` 均已修正，并用 WebView DevTools 确认 `html/body/#root` 恢复 686px 满高、DSH 界面完整可见。
- **主题与语义色**：单一 `MiuixTheme` + `ThemeController(ColorSchemeMode.MonetSystem)`；跟随系统浅/深色，Android 12+ 取壁纸动态色，旧系统回退品牌蓝种子。成功/警告等业务语义色集中在 `launcherSemanticColors()`，页面不再散落字面色值。
- **交互与可访问性**：详情行统一基于 `BasicComponent`（单一语义节点、原生按压反馈、禁用时不注册点击）；操作目标 ≥48dp；edge-to-edge 下系统栏与 IME 边距由页面骨架统一处理一次，控制台在软键盘弹出时收起服务操作行以保留输出空间。
- **构建工具链**：Gradle 9.9.3 / AGP 9.5.3 / Compose 编译器插件 2.5.0 / JDK 21 / compileSdk 37.2 / buildTools 37.0.0；`.github/workflows` 的 CI、Build APK、Release 均已同步 JDK 21 与 `platforms;android-37.2 build-tools;37.0.0`。
- **发布验证（2026-12-24，v4.27.0）**：`./gradlew :app:testDebugUnitTest :app:assembleDebug` BUILD SUCCESSFUL；全量 JVM **35 个测试类、239/239**，failures=0、errors=0、skipped=0（桌宠轮廓相关新增 19 项；本轮 Weave 保护插件新增 `WeaveCompanionPolicyTest` 8 项、`WeaveCompanionSyncTest` 7 项、`WeaveCompanionContractTest` 4 项）。Debug APK **92,445,887 bytes**，SHA-256 `0dc9d92f6a50725cb9f52ef40346fa96ea7a914f56ef4984160caf374c7026c9`；该 Debug 包为 v4.27.0（322）本地验收包；正式签名 APK 信息见下文发布记录。
- **真实桌宠包真机抽查（1080×2280 @480，中号，76dp 可见身体）**：通过应用内创意工坊安装真实包 `airui` v1.0.0（`files/dshgo-pets/6ead32c26ee9fdfa`，canvas 48×36、contentBox 31×27），其待机墨迹仅 27 美术像素高。修正后尺度按待机墨迹高度求解、窗口只并入实际绘制的轮廓（未镜像动画不再并入镜像空间）：DSH-Go `爱芮` 窗口 **178×229 px**，Codex 内置默认桌宠窗口 **129×229 px**，同档可见高度一致（均为 229px，差 0px）。点击 Codex 身体中心后采样到窗口由 `129×229 @[12,1910]` 变为 `129×222 @[12,1917]`，底边 2139 与水平中心保持，说明动作轮廓变化只裁窗口、不缩放角色。Codex 从透明角落拖拽后窗口仍为 `129×229 @[12,1910]`，从身体拖拽则移动到 `[939,1910]`，松手落位后气泡 `[733,1826]-[1068,1898]` 仍贴在桌宠上方。早前对 DSH-Go 爱芮点击时也观察到 `178×229 → 195×229 / 262×229` 的动作轮廓变化（最终版仅修正镜像合并且保持非镜像结果）。**未做真机复测**：小/大档、多分辨率 `wm size`/`wm density` 下的轮廓窗口、全部动作行；多分辨率主要由 `PetDisplaySizingTest` 与既有尺寸换算覆盖。
- **真机检查（Android 11 arm64）**：主界面浅/深色、设置页大标题滚动折叠、插件管理（含日志展开/收起与复制 Snackbar 只显示一次、返回后不重播）、控制台（软键盘弹出时输出与输入不被遮挡、`echo miumix` 退出码 0）、悬浮窗设置三页签与卡片预览、终端（PTY 正常出提示符、按键条与提示区可见）、OverlayDialog 破坏性确认按钮布局均正常。未验证：弱网首装完整流程、真实 LLM 转发、平板/折叠屏与超大字号。
### Weave 压缩偏好保护插件（自动配套）

在首装或之后安装可选 `dsh-compaction-weave@0.8.25`（上下文压缩）时，启动器自动配对随 APK 分发的本地补丁插件 `@dsh-external/dsh-weave-compaction-guard@0.1.0`。它不占 `PreinstallCatalog` 可勾选项，不改上游 npm 包，也不修改用户 `cordis.patch.yml`。

- **根因与解决**：`dsh-flash-presets@0.4.3` 在 `preset-flash-lean-ptc-v3-5`、`preset-flash-lean-ptc-v3-5-balance` 两个预设行的官方压缩引擎配置里写入 `thresholdRatio`（0.25 / 0.40）、`retainTokens` 20000、`compactionRetries` 1、`auto`；Weave 用 `{...原行 config, ...engineConfig}` 接管，原值会盖过自身默认值。保护插件的 `cordis.patch.yml` 将 Weave gate 的 `engine` 显式钉住四项：`auto=true / thresholdRatio=0.8 / retainTokens=null / compactionRetries=1`，并给两个 flash 预设顶层行补 `inject: [compactionWeaveGate]`，让 Weave gate 先注册再解析预设（原 Weave 自带 patch 只注入 5 个官方预设）。只保护这四项；`tool-result-pruner`、提示词、工具集合与 Weave 自身设置页不改。
- **数据流与优先级**：flash 预设值仍在其自身配置/面板中计算并显示（Web 日志的 `flash-presets` 状态行仍会有 `0.25 / 20000`），但 Weave `renameOfficialRows()` 合并保护插件的 `engineConfig` 后，引擎实际采用四项受保护值；Weave 自身保存的 `summary-config` 仍在之后覆盖（实测把 Weave 设置页 `thresholdRatio` 保存为 0.6 后，运行时读取为 `{value:0.6, source:"settings"}`）。
- **自动装配/清理**：新增纯策略 `WeaveCompanionPolicy` 与同步器 `WeaveCompanionSync`。APK 资产在 `app/src/main/assets/extra-plugins/dsh-weave-compaction-guard`（manifest、空入口 `lib/index.js`、bundle patch、README、LICENSE）。`PreinstallManager` 装完所有勾选项之后、`PluginManagerActivity` 每次扫描/操作清单前、`DshFlow` 每次仅启动/快速启动/完整安装流程启动 web 前都会对账：Weave 在 `dsh.profile.bundles` 中则复制/更新本地副本、用官方 `dsh plugin --profile web add <本地路径>` 装配，并把 companion 排到 `bundles` 最后（DSH 按 bundles 顺序叠 patch，只有在 flash 预设之后应用才能覆盖其行）；Weave 已移除则官方 `remove`、回退从 profile 清单摘除并删除 app 自有的本地副本。插件管理页把对账放在列表扫描前，所以增删插件后的刷新立即反映新状态；Weave 移除期间 DSH 未重启时可能短暂缺少 `compactionWeaveGate`，下一次启动前对账会清理。
- **失败处理**：profile 清单缺失/损坏、资产复制失败、CLI 非零/超时均只记日志并按原状态继续，不阻断 DSH 启动，不将已装 Weave/flash 标成失败；下一次对账重试。上游若升级 Weave gate 行结构、默认值或 flash 预设 id，必须同步本插件并更新契约测试。
- **验证（2026-12-24，当前源码）**：全量 JVM **35 suites / 239 tests / 0 failures / 0 errors / 0 skipped**，Debug APK **92,445,887 bytes**（SHA-256 见上）。真机 803SH（Android 11 arm64，1080×2280）经官方 CLI 实装 `dsh-compaction-weave@0.8.25` 与 `dsh-flash-presets@0.4.3` 后，通过启动器 `dsh_start` 实际触发自动装配：`files/.dsh/profiles/web/package.json` 出现 `@dsh-external/dsh-weave-compaction-guard` 链接依赖，bundles 最后一项为它；`node ... bin.js --profile web --dump-config` 输出显示 companion 层已 patch Weave gate 与两个 flash 预设行。运行中读取 Weave 设置 RPC：`engineActive=true`、`runtimeInfo={pluginVersion:"0.8.25", engineCount:7, unknownEngineCount:0}`、`runtimeDetails.state="ready"`、`settings.auto={value:true, source:"engine"}`、`settings.thresholdRatio={value:0.8, source:"engine"}`；保存 0.6 后变为 `{0.6, source:"settings"}`，清除后恢复 `{0.8, source:"engine"}` 且无保存配置残留。**离线契约复核**：用下载的真实 Weave 0.8.25 `renameOfficialRows()` + `resolveConfig()` 处理含 flash 原始四值的预设行：无保护时得到 `auto:false / thresholdRatio:0.25 / retainTokens:20000 / compactionRetries:1`；带入本插件实际补丁解析出的 engine 配置后得到 `auto:true / thresholdRatio:0.8 / retainTokens:null / compactionRetries:1`。
- **生命周期实测**：Weave 移除（模拟网页插件市场绕过启动器）后重新由启动器启动：日志 `[WeaveCompanionSync] Weave 未安装，清理残留配套保护插件…`，官方 CLI 移除为 exit 0，依赖与 bundles 均不再含 companion、本地 `files/plugins/dsh-weave-compaction-guard` 已删除，DSH web 正常就绪；此前同一清理路径在保留 flash 预设时实测 `flash-presets` 仍正常加载、DSH 启动完成。只装 Weave 不装 flash 时也自动配对且启动完成（companion 保持待命）。**未在真机单独走完整首次安装器的预装勾选流程与插件管理页手动点按卸载**：这两条入口复用同一 Kotlin 同步器/编译通过，但本轮通过启动器 `dsh_start` 快速启动与官方 CLI 模拟外部增删完成端到端验证。设备测试后已移除 Weave、flash 与 companion，profile 恢复原有内置插件，未改系统设置或版本号。

- **正式发布（v4.27.0，versionCode 322）**：发布提交 `c4095b872a23a2f419caa5c8c473b6501bc0425b`，附注标签 `v4.27.0`；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.27.0) 已正式发布为 Latest（非草稿、非预发布；`publishedAt=2026-12-24T14:56:21Z`）。Release APK 工作流 [51608787120](https://github.com/qawse110/dsh-launcher-android/actions/runs/51608787120) 成功，主分支 CI [51608745494](https://github.com/qawse110/dsh-launcher-android/actions/runs/51608745494) 与 Build APK [51608745534](https://github.com/qawse110/dsh-launcher-android/actions/runs/51608745534) 也均成功。官方资产 `DshLauncher-v4.27.0.apk` 为 **83,846,215 字节**，SHA-256 `b6f7a94ca4c72ab30b84a1ba235b4cbb620e8c80397bb5b854519724518ad0b7`，与 GitHub API asset digest 及独立下载计算一致。`aapt` 核验 `versionCode=322`、`versionName=4.27.0`；`apksigner` 验证 APK Signature Scheme v2 通过，唯一签名证书 DN `CN=DshLauncher, O=dsh`，证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`，与 v4.26.0 使用的轮换后证书一致。此处正式资产为 CI Release 签名包，与上述本地 Debug 验收包的大小、哈希和签名不同。

## v4.26.0 Miuix UI + optional Magpie DSH（versionCode 321）

- **正式发布（v4.26.0，versionCode 321）**：发布提交 `51a9e3988887418edd42e99c32293620d44f9874`，附注标签 `v4.26.0`；[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.26.0) 已正式发布（非草稿、非预发布；`publishedAt=2026-12-23T07:28:21Z`）。Release APK 工作流 [51275431431](https://github.com/qawse110/dsh-launcher-android/actions/runs/51275431431) 成功，主分支 CI 与 Build APK 也均成功。官方资产 `DshLauncher-v4.26.0.apk` 为 **83,670,001 字节**，SHA-256 `e34b25088e2507c11918f4fc370d127a2344048372dcd2e7dda932e5629b65ac`，与 GitHub API asset digest 及独立下载计算一致。`aapt` 核验 `versionCode=321`、`versionName=4.26.0`；`apksigner` 验证 APK Signature Scheme v2 通过，唯一签名证书 DN `CN=DshLauncher, O=dsh`，证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`，与此前轮换证书一致。此处正式资产为 CI Release 签名包，与上述本地 Debug 验收包的大小、哈希和签名不同。

## v4.25.0 Magpie 在线安装与更新（versionCode 320）

本版在 v4.24.0 基础上，将可选的内置环境工具 Magpie 从随 APK 携带固定压缩资产改为在启动器「设置」按需在线安装与更新。Magpie 仍是非 DSH 插件：不随首装安装、不自动启动、不修改模型凭据或注册插件。

- **设置页按需在线使用**：主屏「设置」检查官方更新源并显示未安装、可更新、已最新及进度/脱敏错误；未安装可「在线安装 Magpie」，已安装保留「打开配置网页」，可真实更新到解析出的最新版本，也可显式「检查更新」。检查失败不阻断已有配置页；不自动下载、不强制杀运行中的旧服务，界面提示新版本在下次启动生效。
- **来源与完整性**：不再随包提供 `.gzpack` 或 Magpie 二进制，APK 仅保留 1,063 字节 MIT 许可证；首选 Magpie 官方更新源 `https://usemagpie.ai/api/latest` 的 `magpie-cli-android-arm64` 资产，GitHub 最新 Release 为备用。版本、大小、SHA-256 动态解析；OkHttp 每跳拦截只允许 HTTPS 443 的官方及 GitHub 下载域，流式校验声明大小与摘要，下载到 `.magpie.download`；更新保留 `.magpie.previous`，校验成功并设可执行后才换入，失败恢复旧版并清理临时文件；已最新时不重复读取二进制流。
- **自动测试与真机验收**：全量 JVM 测试 **167/167**（0失败/错误/跳过），`BUILD SUCCESSFUL in 46s`；最终本地 Debug APK **82,475,079 字节**，SHA-256 `92345174794493ffd30d8ee87892a668e18164230d33e072a143bfe437dd2bf8`，APK内无随包 Magpie 二进制。真机从 v0.1.7042 在线真实更新至 v0.1.7063（107,938,088 字节，SHA-256 `4c7f5e6e7f033ae8389c7eac8776eb320a6f6ebdb5231e322b2543a834adf160`），重启配置服务的新进程运行新版且仅监听回环；移除测试二进制后真实在线新装得到同一校验值，未自动启动；显式检查更新不重写且无临时/备份残留。
- **边界**：本轮真机成功路径使用官方更新源/站点；该手机网络直连 GitHub 资产曾超时，GitHub 备用路径未在手机实际成功验证。未登录 Magpie、未输入模型密钥或测试真实网关转发；v0.1.7063 运行时 key 落盘/退出清理未重新扫描，旧版历史实测不冒充新版结果。
- **签名迁移**：本版是轮换发布签名证书后的首个计划发布版本，必须使用 GitHub Secrets 注入的新证书签名；旧发布证书已确认泄露并废弃。此前版本不能作为可信升级来源，请卸载旧版后安装新证书的本版 APK。安全整改中 GitHub Support 工单/平台旧缓存及 fork 回收仍待完成，详见 [SECURITY.md](SECURITY.md)。
- **正式发布**：提交 `2de73795321d30771a930c3769b918521fbd074a`，附注标签 `v4.25.0`，[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.25.0) 已正式发布（非草稿、非预发布；`publishedAt=2026-12-22T12:10:15Z`）。Release APK 工作流运行 [51050595374](https://github.com/qawse110/dsh-launcher-android/actions/runs/51050595374) 成功；官方资产 `DshLauncher-v4.25.0.apk` 为 **76,853,291 字节**，SHA-256 `4881668c1ea72e7183fa25d391dd4166d1da339d477e696ce614226e2f7a3edb`，与 GitHub API asset digest 及独立下载计算一致。`aapt`/`apksigner` 核验 `versionCode=320`、`versionName=4.25.0`；APK Signature Scheme v2 验证通过，单一签名者 RSA 4096、证书 DN `CN=DshLauncher, O=dsh`、证书 SHA-256 `ed29b3cf57b842c23dc259166f133e4d50e81471af61acdeb544167f818c3cf3`，与轮换后的新证书一致，不使用已泄露的旧证书。发布资产内1038条目，`assets/optional-tools/` 仅含 `magpie-LICENSE.txt` 1,063 字节（SHA-256 `79d2c8444715d4bc453ec4f8a0aaf2051a4c1ee5ac08f5bd2e5848aef87c7572`，与仓库逐字节一致），没有 Magpie CLI、`.gzpack` 或预装二进制。

> **历史安全提示**：下方 v4.24.0 及更早由已泄露旧证书签名的资产不可作为可信升级来源，见 [SECURITY.md](SECURITY.md)。

## v4.24.0 顾问插件移动界面补丁（versionCode 319）

本版在 v4.23.0 基础上为内置顾问插件 `dsh-advisor@1.2.0` 增加独立、可禁用且不修改上游源码的窄屏样式补丁，并让其随启动器第5个内置插件一起装配。

- **仅窄屏修复上游布局**：[dsh-advisor-mobile-patch](app/src/main/assets/extra-plugins/dsh-advisor-mobile-patch/README.md)（`@dsh-external/dsh-advisor-mobile-patch@0.1.0`，MIT）在顾问设置DOM实际渲染且视口≤620px时挂载作用域样式；让设置行与模式控制组换行、取消内联固定/最小宽度，并将SELECT/INPUT及提示词操作按钮提高到44px、开关扩大为52×32px。信息图标仍为20×20px，未修改上游JavaScript、模型、会话或凭据。
- **真机与隔离双验收**：真实 Android WebView 360×686/DPR3中根高4013.88→1829.88px、三行说明列0→311px、根横向溢出6px消除、控件30–32→44px；真实ADB触摸新建预设进入草稿并恢复默认未保存。经手机插件管理UI禁用后干净重启恢复上游基线，重新启用后自动恢复修补布局。详细实测见[补丁插件说明](app/src/main/assets/extra-plugins/dsh-advisor-mobile-patch/README.md)。
- **构建与验证**：Node补丁自测7/7；Gradle `testDebugUnitTest assembleDebug assembleRelease` 144/144通过，`BUILD SUCCESSFUL in 2m 29s`；Release候选签名验证通过（certificate DN `CN=DshLauncher, O=dsh`）；内置补丁7文件共21,753 bytes在APK中与仓库逐字节一致。模型菜单pane、真实工具调用行、对话状态胶囊需真实模型/会话，未验证。
- **本地候选产物**：Debug 82,440,704字节，SHA-256 `ebc92a5c0db143f9df33e2e558fde68b7bbcaa9c04535c2bfb15e4ce39f4e4c5`；Release 76,819,093字节，SHA-256 `0a211f57e447d1ac23453210c0021d056d9fd4efabb820a76dc15a2885848099`。正式发布资产由 `v4.24.0` 标签触发的 Release APK 工作流构建；发布信息见下方回填。

- **正式发布**：提交 `06e2d793fab952e560b044b88f28b37fb6d2b486`，附注标签 `v4.24.0`，[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.24.0) 已正式发布（非草稿、非预发布、Latest；`publishedAt=2026-12-22T02:47:19Z`）。发布资产 `DshLauncher-v4.24.0.apk` 为 **76,819,093字节**，SHA-256 `93dd78176650bb25767d9a24266d150f651459eecea3f4e741316d70b98d3d49`，与GitHub API asset digest `sha256:93dd78176650bb25767d9a24266d150f651459eecea3f4e741316d70b98d3d49`及独立下载计算一致。官方资产经 `aapt`/`apksigner` 核验为 `versionCode=319`、`versionName=4.24.0`，APK Signature Scheme v2验证通过，证书DN `CN=DshLauncher, O=dsh`、SHA-256 `99974d321ffa5f47c427a6d412e1e47a914fbd2f08133d3dc896ea192fa0fcb0`；嵌入补丁7文件共21,753字节全部与仓库逐字节一致。Release APK工作流 [run 50956564967](https://github.com/qawse110/dsh-launcher-android/actions/runs/50956564967) 成功，同提交CI与Build APK检查也成功。

## v4.23.0 移动端适配升级与 Android 兼容修复（versionCode 318）

本版在 v4.22.0 基础上补齐 Android 端的会话持久化、已有 Chromium 接入与新版移动端界面，并修复升级时暴露的装配和返回键问题。

- **移动端适配升级**：内置移动端插件由旧 `@dsh-external/dsh-mobile-nav@0.1.9` 升级为官方 npm `dsh-web-mobile@3.4.1`（MIT；3.4 线首个稳定版，适配 DSH 0.3.0-rc.4）。安装器通过官方 `dsh plugin remove` 原位注销旧链接并删除旧目录，再以官方 `dsh plugin add` 装配新包；其它自定义扩展保留。新包的运行期文件逐文件校验后装入内置归档。
- **Android `flock` 修复**：[stub-dsh.mjs](app/src/main/assets/stub-dsh.mjs) 内嵌 NDK 编译的 arm64 Node-API 绑定，在检测到上游 `@deepseek-ai/node-addon-system/lib/flock.js` 时写入相邻的原生模块并替换为同契约包装器，保留真实非阻塞 `flock(fd, LOCK_EX | LOCK_NB)` 语义，供会话 jsonl/sqlite 持久化共用。上游 `flock.c`、许可证、构建说明与产物位于 [third_party/node-addon-system](third_party/node-addon-system/README.md)；不改 DSH npm 包。
- **已有 Chromium 自动接入**：[TermuxEnv.kt](app/src/main/java/com/dsh/launcher/core/TermuxEnv.kt) 仅在应用私有 Termux 前缀的 `lib/chromium/chrome` 存在时，向 DSH 进程注入 `EGO_LINUX_CHROME` 绝对路径；不存在时不注入。**本版 APK 不包含也不自动下载 Chromium**：测试机上的 Chromium 159.0.8154.112 与 libc++ 30 是另行安装的运行环境，本版只解决已有浏览器的自动识别与接入，不是新用户一键安装浏览器功能。
- **返回层级修复**：[WebViewActivity.kt](app/src/main/java/com/dsh/launcher/ui/WebViewActivity.kt) 先对可见抽屉、sheet、菜单或弹窗派发 Escape，并只在该次最上层目标实际关闭后消费返回；设置叠在抽屉上时只关设置，底层抽屉保留。上游插件 panel 的 `pushState` 在 Android WebView 中可能 `canGoBack=false`，因此检测 `history.state.mobilePanelExit` 后由页面 `history.back()` 回退，并确认 marker 清除或子页返回控件变化；插件列表、「更多」子页与抽屉可逐层返回，无浮层/历史时才回启动器。对不响应 Escape 的右侧面板标记不吞键，按兜底路径离开 WebView。
- **同版本覆盖装配**：[AssetSync.kt](app/src/main/java/com/dsh/launcher/core/AssetSync.kt) 同时校验 APK 源资产与目标内容指纹，修复同一 versionCode 重建安装后仅比对旧目标指纹、误跳过新内置归档的问题；旧格式 marker 自动触发重拷。

### v4.23.0 验证
- **JVM 与构建**：`testDebugUnitTest assembleDebug assembleRelease` 在 v4.23.0/318 上 **BUILD SUCCESSFUL in 1m 5s**，**143/143 通过**（0 skipped、0 failures、0 errors）；`git diff --check` 退出 0；内嵌原生 `flock-arm64.node` 11,672 字节，SHA-256 `815783b38a2590988667e4c68764b0b5d52c1ff97886a37e235fda6cbdfb652f`。
- **真实设备**（SHARP 803SH / Android 11 / arm64）：升级后经官方插件命令完成保留数据迁移，`files/plugins/dsh-web-mobile/package.json` 为 3.4.1，profile 仅引用新的内置移动端依赖；设备归档/安装器哈希与 APK 内资产一致。真实模型会话回归验证 Android 端可产生会话持久化文件并继续工具调用，`flock` 探针验证同进程/跨进程互斥与释放后重锁。
- **移动端真机**：360×686 CSS 视口（DPR 3）下主页、左抽屉、设置底部 sheet 与插件面板可正常显示与操作。真实系统返回键验证：欢迎弹窗→仅关弹窗；抽屉→仅关抽屉；设置叠抽屉→设置、抽屉、启动器逐层；插件列表→真实返回留在 WebView 回主页，第二次才回启动器；插件列表→「更多」子页→第三次真实返回才回启动器。
- **本地候选产物**（调试证书签名，不是 GitHub 正式资产）：Debug 82,429,888 字节，SHA-256 `50893512a25a09a4b84424716945cf53f8a82e2339514e836a990c8b4f8854d9`；Release 76,808,777 字节，SHA-256 `a8731877610f6f918ad9b5c39d92517fe48a4a8fde4038e0ff623e50546af485`。正式签名资产由 `v4.23.0` 标签触发的 Release APK 工作流生成；发布信息见本版末尾。
- **正式发布**：提交 `300bcf2963a42b0548617d7597c8d268858e6b2d`，附注标签 `v4.23.0`，[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.23.0) 已正式发布（非草稿、非预发布）。发布资产 `DshLauncher-v4.23.0.apk` 为 76,808,677 字节，SHA-256 `a87fe5ebd62e32c7ec7b7ef3afee03128300ec080fb3a38ac68b84002eb1ab4b`，与 GitHub API asset digest 及本地下载复算一致；与本地调试证书候选的体积和哈希不同。`aapt2` 核对包名 `com.dsh.launcher`、versionCode 318、versionName 4.23.0；`apksigner` 验证通过（APK Signature Scheme v2=true），证书 `CN=DshLauncher, O=dsh`，SHA-256 指纹 `99974d321ffa5f47c427a6d412e1e47a914fbd2f08133d3dc896ea192fa0fcb0`。CI、Build APK、Release APK 三项工作流均成功。
- **未逐项验证的边界**：右侧文件面板真实打开/关闭未正向验证（仅验证不响应 Escape 的标记不吞返回）；输入法键盘弹出后的视口/遮挡未实测；上游 #302 复制按钮与 #306 任务详情弹窗比例未在真实会话操作复测；Chromium 自动识别只对已安装的测试机环境验证，未包含浏览器下载/安装流程。

## v4.22.0 悬浮窗重构与体验升级（versionCode 317）

本版在 v4.21.1 启动修复之上继续，保留状态条 pill、Codex 桌宠 pet、旧偏好键、已保存位置与普通/无障碍提醒让位规则。

- **偏好收口**：[BridgePrefs.kt](app/src/main/java/com/dsh/launcher/overlay/BridgePrefs.kt) 扩展为悬浮窗设置的具名读写门面，管理器、设置页、桥接提醒与保活服务不再各自拼偏好键；新增 `overlay_edge_snap`（默认开）与 `overlay_position_reset_seq`，旧键名和旧数据保持兼容。
- **纯逻辑独立**：新增 [OverlayGeometry.kt](app/src/main/java/com/dsh/launcher/overlay/OverlayGeometry.kt)（默认位置、全窗夹紧、左右贴边、拖拽抛掷速度估算、桌宠气泡落位）与 [OverlayText.kt](app/src/main/java/com/dsh/launcher/overlay/OverlayText.kt)（来源/标题/正文拼装与截断）；新增 JVM 回归 `OverlayGeometryTest` 29 项、`OverlayTextTest` 11 项，共 **40 项**。
- **窗口生命周期**：新增 [OverlayWindowHost.kt](app/src/main/java/com/dsh/launcher/overlay/OverlayWindowHost.kt) 统一 WindowManager 的挂载、移动、移除；`BridgeOverlayManager.release()` 改为幂等清理主窗/气泡/垃圾桶及动画回调并释放 TTS，重复调用或窗口已被系统移除不会抛异常。管理器行数并未下降（1243 → 1300），净增来自吸附/重置/触觉反馈编排；改善来自职责边界和可单测逻辑，而不是简单删代码。
- **拖动与贴边体验**：状态条和桌宠拖动过程始终把整个窗口夹紧在屏幕内；松手未抛掷时，开启吸附则停靠最近左右边缘。桌宠轻放会记录贴边停靠点并沿该高度走过去，快速甩动仍沿用原抛落物理后回到边缘；收到 `ACTION_CANCEL` 恢复拖动前坐标。拖动时降低窗口透明度，垃圾桶进入/离开有轻触觉反馈。
- **设置页升级**：[OverlaySettingsActivity.kt](app/src/main/java/com/dsh/launcher/ui/OverlaySettingsActivity.kt) 新增 [OverlayPreviewView.kt](app/src/main/java/com/dsh/launcher/overlay/OverlayPreviewView.kt) 的外观实时预览：状态条与真实桌宠精灵/气泡并排示意，随样式、大小、桌宠兼容包、显示名称等设置即时刷新；新增「贴边吸附」开关和「重置位置」按钮。重置会清掉已保存坐标并递增序号，运行中的悬浮窗在下一轮状态轮询立即回默认位，不需要重启应用。

### v4.22.0 验证
- **JVM 与构建**：最终在真机发现并修复「桌宠距停靠点 1～4px 提前停住、覆盖精确坐标」后重新全量验证：`testDebugUnitTest assembleDebug assembleRelease` **BUILD SUCCESSFUL in 1m 29s**，**141/141 通过**（原 101 + 悬浮窗新增 40），`skipped=0 failures=0 errors=0`；`git diff --check` 退出 0。
- **真机设备**：SHARP 803SH / Android 11，应用内服务自有 node 监听 3080。测量使用调试签名候选包通过应用内官方环境与设置页操作，最终装回非 DEBUGGABLE Release；不触碰占用过端口的其他应用内容，测试后已停用该其他应用。
- **状态条**：慢拖到右侧松手，偏好保存 `overlay_x=832, overlay_y=943`，窗口停在右侧；一次大幅甩动越界后最终保存 `x=12,y=12`，整窗被夹紧在左上而未丢出屏幕。关闭吸附后拖到中间保存 `x=556,y=744` 且不自动靠边；重新开启吸附默认值为 true。点击重置清除坐标键，运行中的状态条立即回默认左侧（见 `docs/screenshots/v4.22-pill-*.png`、`v4.22-settings-*.png`）。
- **桌宠与预览**：切到真实桌宠后设置页预览展示真实精灵与气泡，关闭显示名称后真实气泡立即缩为「dsh 空闲」、预览同步去名；高速拖动会抛落再回边，最终 `pet_x=13,pet_y=1686` 落地。**慢速轻放路径**专项复测：从左侧 `(15,619)` 慢拖至右侧松手，立即记录 `pet_x=736,pet_y=798,pet_home_x=736,pet_home_y=798`，行走结束及 5 秒后仍精确为 `(736,798)`，未坠落到底。修复前右行首次实测停在 `pet_x=15` 而 `pet_home_x=12`，促使增加结束前整数对齐；修复后重新构建并复测一致（见 `docs/screenshots/v4.22-pet-*.png`）。
- **最终含修复 Release**：77,026,225 字节，SHA-256 `62b43cad1e7c0b677c9ac231529c344568e3a2214bd2c1e5e9ced32df900f6ba`；Debug 82,698,528 字节，SHA-256 `5d9b9229a932e505110df517b78c50da27e5f3944dc87e0112d66e410773d434`。装回后确认版本 4.22.0/317 非 DEBUGGABLE，自有 node PID 32295/32677 监听 127.0.0.1:3080，WebView 正常打开，状态条可见；测试后偏好恢复为 pill、吸附开、显示名称开、坐标键已清，设备日志无本应用 FATAL。
- **验证边界**：40 项新增测试覆盖纯几何与文本，不自动验证 WindowManager、真实手势、触觉反馈或 TTS；拖动中透明度为代码路径，未做逐像素透明度测量。设备测试依赖 adb 输入，轻放行走约一屏距离内数百毫秒完成，数据坐标以首轮立即读取与 5 秒后读数记录。**已发布**：提交 `1d099cca930427c3f5c75eb76c471169ae79de77`，附注标签 `v4.22.0`，[GitHub Release](https://github.com/qawse110/dsh-launcher-android/releases/tag/v4.22.0) 已正式发布。发布资产 `DshLauncher-v4.22.0.apk` 为 77,026,125 字节，SHA-256 `f88afc278d29ff1cf28f3914dc8bc0836213e7713653693b9f7b846445d13b83`，与本地调试证书产物的体积和哈希不同；已用 apksigner 验证 v2 签名，证书 `CN=DshLauncher, O=dsh`，SHA-256 指纹 `99974d321ffa5f47c427a6d412e1e47a914fbd2f08133d3dc896ea192fa0fcb0`。CI、Build APK、Release APK 三项工作流均成功。

## v4.21.1 修复启动竞态与异常中断后的恢复（versionCode 316）

- **根因**：`Supervisor.reviveWebIfDue` 在启动/装配期间仍可按冷却时间直接再拉一个 `dsh web`；dsh 先加载整棵插件树、最后才监听 3080，期间“HTTP 不可达”被 watchdog 误当故障。重复进程后到者因 `EADDRINUSE` 退出并覆盖 `web.log`（其中含本次入口 token）。同时 `DshFlow` 只有裸 `AtomicBoolean` busy，没有 owner 自愈；`MainActivity` 在闸门拒绝时把“未受理”当作本次启动失败。
- **修复**：watchdog 在写冷却时间或增加失败计数之前先检查 `DshFlow.isBusy()` 与 3080 已有监听，启动主流程期间一律让位。`DshFlow` 改用单 owner 的 [FlowGate.kt](app/src/main/java/com/dsh/launcher/core/FlowGate.kt)：线程创建/启动失败自动撤销、owner 异常终止后下次可回收、过期线程不能清掉新主人；`launch()` 返回是否受理，`MainActivity` 只对受理的流程进入启动态，被并发拒绝时恢复界面交给轮询。
- **快速失败与有界等待**：每次真正拉起 web 前把旧 `web.log` 轮转为 `web.log.old`，就绪等待只检查本次新写入段的 `EADDRINUSE`、`Node.js v` 或 `dsh: startup failed`（历史错误不误伤），发现即结束等待并释放闸门；安装、Android 兼容修复、启动脚本分别有 18 分钟、5 分钟、30 秒上限。
- **自动验证**：新增 `FlowGateTest` 3 项、`DshStartupLogTest` 6 项、`SupervisorReviveGuardTest` 3 项，共 12 项；全量 JVM **101/101 通过**（原 89 + 新增 12），`skipped=0 failures=0 errors=0`；`testDebugUnitTest assembleDebug assembleRelease` 用时 **1m 56s**，BUILD SUCCESSFUL。
- **真机压力验证（SHARP 803SH / Android 11）**：v4.21.1 调试包覆盖旧数据、保留 `running=true` 后启动，首轮完整装配 `17:21:37 → 17:22:28` 成功，本次流程仅一个自有进程树，`web.log` 无 `EADDRINUSE`/`startup failed`；应用日志记录 watchdog **49 次**「安装/启动流程进行中，跳过本次拉起」，其冷却时间戳维持流程开始前的 `17:21:14`、失败计数维持 `3`，未被本次启动消耗。自有服务监听 UID `10440`，WebView 实际加载（[截图1](docs/screenshots/v4.21.1-startup-guarded-webui.png)）。
- **中断恢复实测**：启动进入等待阶段后于 `17:24:12` 对本应用 `force-stop` 模拟异常中断，确认无自有进程/监听残留；不重启手机直接于 `17:24:24.956` 再启，新流程自动受理，`17:24:47.247` 输出 `OK 启动完成 (http://127.0.0.1:3080)`，全程约 22 秒、新 `web.log` 致命标记为 0，自有 node 重新监听且 WebView 正常打开（[截图2](docs/screenshots/v4.21.1-recovered-webui.png)）。
- **已知边界**：测试数据从未选择工作区，恢复后的 DSH 页面显示其自身的「无法创建默认工作区，请通过选择工作区选择文件夹」提示；这是 DSH 工作区引导，启动流程已完成并进入 WebUI。应用未在用户设备复现其全部私有日志路径，无模型账号实际任务仍不在本轮验证范围。
- 本版修复随后随 **v4.22.0** 一起发布；发布提交 `1d099cca930427c3f5c75eb76c471169ae79de77`，正式资产由 Release APK 工作流签名。

## v4.21 试验性纳入桌面/开发插件并移除 B 站解读（16 → 19）

- **移除**：`dsh-bili-watch` 不再出现在新安装候选清单；仅改目录，不卸载已安装的 B 站扩展、不删其数据或待处理历史。旧的已持久化选择若仍含该 id，通过原有 normalize/未知 id 防御忽略，不会映射到其他插件。
- **试验性新增 3 个 npm 固定版本**：`dsh-rewind-plugin@0.29.0`（会话回滚，MIT）、`dsh-flash-presets@0.4.3`（精简预设组合，MIT）、`dsh-ego-browser@0.17.3`（Agent 浏览器，GPL-3.0-only）。三项来自运行中的 desktop profile，摘要均以「实验选项」开头并默认不勾选；是否试用由用户决定。
- **顾问开发版来自 GitHub 而非本地路径**：`@yjh051108/dsh-advisor` v1.2.0（Apache-2.0）的公开源为 https://github.com/yjh051108/dsh-advisor 。Android 无法解析桌面 `link:D:/code/dsh-advisor`，因此 `PreinstallCatalog` 对该白名单包生成 `github:yjh051108/dsh-advisor#b517dda3c393bbec93aef8780c53d8298124f0d4`（tag `v1.2.0` 对应提交，与本地源码 HEAD 一致，GitHub 已跟踪构建后的 `lib/`），由同一条官方 `dsh plugin add` 在线获取；不打进 APK、不使用本地 tarball、不自动更新。安装需 GitHub 网络访问，顾问复核还需配置模型。
- **预期能力边界（不承诺 Android 可用）**：回滚的原生存储仅支持 glibc Linux/桌面；Android 上加载器可能降级为原生不可用，会话界面或可加载但工作区文件恢复/检查点预计不可用。精简预设可能注册预设，但随包 `fl_bash` 只有 Windows x64，手机缺该工具，且预设会改变模型/压缩偏好。Agent 浏览器需要可用的桌面 Chrome/Chromium，APK 不携带浏览器，手机端可能无法启动；其 GPL 源码包仅由用户选择后在线获取。以上为纳入时的桌面能力预期；v4.21.0 真机安装/加载补测结果见本节末条，失败仍沿用单项隔离报告，不影响基础安装或其他成功项。
- **校验与版本**：目录共 19 项、全部默认未选；新增固定提交白名单校验（换 commit、换仓库、范围版本或额外字符均拒绝），保留原有 npm 精确规格与未知 id 防护。未改服务状态机、迁移、pending 编解码或内置四插件。版本 v4.21.0（versionCode 315）。README 旧版中列为排除的项以本节为准。

- **真机实测（803SH / Android 11，2026-12-21）**：清空本应用测试数据后，v4.21.0 调试包正常进入首装选择页；逐屏合并界面语义树得到 19 条唯一来源（npm 18 条 + GitHub 固定提交 1 条），无 B 站项，所有复选框默认未选。点选「顾问复核（开发版）」后边框、勾选框、底部汇总与无障碍来源文本同步更新。实际点击安装并启动：基础环境约 2 分钟安装完成，pnpm 用 37 秒从 GitHub 固定提交下载并登记 `@yjh051108/dsh-advisor`，流程日志 `1 ok, 0 failed / 1 selected`，web profile 依赖和 `node_modules` 实际版本 1.2.0 均落盘，`last_results=@yjh051108/dsh-advisor=installed`。该轮测试机固定端口曾被另一应用（uid 10463 的 node）监听，当时的运行态边界见下条补测。首装截图见 `docs/screenshots/v4.21-preinstall-*.png`。

- **释放端口后的运行态补测（803SH / Android 11，2026-12-21 16:02）**：按用户要求仅 `force-stop com.dsh.nextapp1`，其 `u0_a63` 进程与 3080 监听消失；启动 v4.21.0 后 `flow.log` 记录本应用自己的 `node`（uid 10440）启动成功并监听 `127.0.0.1:3080`，WebView 实际加载 DSH 首页，预装结果弹窗显示「顾问复核（开发版）· 在线安装完成」，插件页「已安装插件」中 `@yjh051108/dsh-advisor` 的启用开关为开。随后用应用内 Node 24.24.0 / pnpm 11.7.0 的官方 `dsh plugin --profile web add` 逐项实测：`dsh-rewind-plugin@0.29.0` 6.7 秒、`dsh-flash-presets@0.4.3` 9.6 秒、`dsh-ego-browser@0.17.3` 8.7 秒，退出码均为 0，版本与 profile 依赖已落盘。重启应用后本应用服务再次就绪（约 18 秒），DSH 插件页实拍到上述四项均出现在「已安装插件」且启用开关为开；`web.log` 记录 `flash-presets` 的 core、promptCache、planMode、alias 等已挂载，同时明确记录随包 `fl-bash` 在 `android-arm64` 被跳过。**功能边界**：未登录模型账号/未配置 API Key，因此未执行模型复核、对话回退或浏览器自动化任务；Android 缺回滚的原生文件存储，工作区文件恢复仍不可用；`fl-bash` 已实测未加载，预设组合本身可加载；Agent 浏览器未验证实际启动。**额外观察**：浏览插件页期间 `web.log` 于 16:00:01 被一次 `EADDRINUSE 127.0.0.1:3080` 的失败启动覆盖，但原来由启动器拉起的 `node` 树与监听仍在、WebView 正常可用；`flow.log` 该次仅有一次启动记录，触发来源未定位。截图见 `docs/screenshots/v4.21-own-web-*.png` 与 `docs/screenshots/v4.21-install-result.png`。

## v4.20 继续扩充首装可选预装插件（13 → 16）

- **再增 3 项**：`ds-harness-remote@0.6.11`（远程访问：**高级选项**，经端到端加密 P2P 从其他设备访问本机会话与工作区）、`@xmanrui/dsh-im@5.14.0`（IM 消息渠道：**进阶选项**，连接微信、飞书、钉钉、QQ、Telegram 等，需配置账号）、`dsh-mobile-plugin@0.5.209`（移动桥接：**进阶选项**，为官方 DSH 移动 App 提供连接桥接，与本启动器本地 WebView 定位有重叠、按需选择）。三项仍是当前运行中的 desktop DSH 0.3.0-rc.4 profile 已启用项，npm 固定版本已发布、许可证 MIT；APK 只带清单，不内置插件本体。原有 13 项、默认全不勾选、四离线内置与安装/重试行为不变。
- **依赖与失败边界**：三项核心包为 JS/Web，但声明了可选原生增强/媒体依赖（如远程的 WebRTC、IM 的媒体解码、移动桥接的桌面壳/Tailcat）；这些不是基础聊天与连接能力的强制项，Android 上是否跳过由所选版本的 pnpm 决定。未在本轮逐项完成 Termux 在线安装实测；若某项依赖失败，沿用既有隔离失败报告，不影响基础安装与其他成功项。需外部账号、移动端或中继设置的插件仅在对应摘要与文档提示，不自动启用。
- **仍未纳入**：`dsh-rewind-plugin`（不可替代原生 .node）、`dsh-flash-presets`（捆绑 Windows fl-bash）、`dsh-mole`（仅桌面 OS）、`dsh-ego-browser`（依赖桌面浏览器）、`@yjh051108/dsh-advisor`（本机 link 开发包）、`ds-bot` / `multisim-mcp-dsh-plugin`（当前未启用且非适配候选）。版本 v4.20.0（versionCode 314），测试断言总数 16、精确规格及高级/进阶提示。v4.21 起其中 rewind、flash-presets、ego-browser 与顾问 GitHub 开发版已按用户要求改为试验性可选项，详见上节。

## v4.19 扩充首装可选预装插件（10 → 13）

- **新增 3 项可选插件**：`dsh-better-sidebar@0.35.1`（增强侧栏：工作台与窄屏抽屉）、`dsh-bili-watch@0.4.24`（B 站视频解读：字幕/评论/弹幕，转写抽帧需另装依赖）、`dsh-perm-gate@5.10.85`（权限审批门控：**高级选项**，改变工具审批方式，增加自动审查与人工确认档位）。三项均来自正在运行的 DSH 0.3.0-rc.4 desktop profile 实际启用列表，npm 对应固定版本已发布、许可证 MIT，直接分发包不含原生二进制或额外强制依赖；APK 仍不内置这些插件本体，由用户勾选后在线安装。默认全部未选，原有 10 项及四个离线内置组件不变。
- **筛选边界与提示**：权限审批门控因会改变工具授权流程，仅在候选项摘要明确标注「高级选项」，默认不勾选，普通用户可不安装；已启用该策略的桌面 profile 会保留相应审批档位。`dsh-rewind-plugin`（原生 .node）、`dsh-flash-presets`（捆绑 Windows fl-bash）、`dsh-mole`（仅桌面 OS）、`dsh-ego-browser`（依赖桌面浏览器）、`ds-harness-remote`（可选原生 WebRTC 且涉及远程中继）、`@xmanrui/dsh-im`（外部账号与可选原生媒体依赖）及 `dsh-mobile-plugin`（官方移动 App 的桌面桥接，与本启动器定位重叠）在 v4.19 暂未列入；这三项已在 v4.20 重新评估为带「高级选项/进阶选项」提示的可选预装项，其余仍不纳入。高级用户始终可在 DSH 或插件管理中自行安装。
- **数据与兼容**：仍使用原有 pending/结果/重试链路和固定规格校验，没有新增权限、服务状态机或安装参数；版本号升到 v4.19.0（versionCode 313），测试补充新增项标题、精确规格、总数与排除清单断言。

## v4.18 连续使用与 WebView 韧性

- **控制台连续性**：最近 50 条已执行命令（去重、忽略空白）与尚未发送的草稿只保存在应用私有 prefs，退出或后台回收后重新进入仍可 ↑/↓ 找回、继续编辑；高级工具新增二次确认的「清空命令历史」，清空不影响当前输出、草稿与设置。只保存命令历史与草稿，不落盘完整输出正文。
- **附件/图片选择**：实现 WebChromeClient.onShowFileChooser，将网页 file input 接入系统文件选择器，支持单选/多选、取消与无选择器时的失败回收；Activity 销毁时主动取消未完成回调，避免输入框永久等待。
- **WebView 恢复**：接管 onRenderProcessGone，在低内存或渲染进程异常时重建当前页面而不是让启动器崩溃；错误卡「重新连接」改为重新从 token 入口换取 cookie，服务重启后不再因旧会话卡在 401。
- **端口归属保护与认证兜底**：启动前在系统允许读取 TCP 归属表的设备上检查固定端口 3080；若监听者属于其他 uid，给出「被另一个应用占用」的可操作提示并停止本次启动。Android 新版本限制读取 `/proc/net/tcp` 时维持原有幂等判断，但 WebView 会识别 dsh 的 401 认证提示纯文本页，切换到启动器统一的可重试错误卡，不再把英文报错当作正常页面展示。
- **风险与边界**：未改变任何服务状态机、插件装配、数据迁移或预装语义；命令历史可能含敏感参数，仅存私有目录并提供清空；文件选择只转交系统 SAF 返回的 Uri，不申请新存储权限。

## v4.17 子页面 UI/UX 重构

- **统一子页面设计语言**：Ui.kt 新增 48dp 图标按钮、页头、状态徽标、分区标题；新增复制、清屏、重启、更多等单色矢量图标，与主界面一致的卡片/间距/层级。
- **命令控制台**：输出为主区域，顶栏复制全部/清屏；新输出只在视图原本位于底部时跟随（纯模型单测）；启动/重启/停止/状态改为紧凑胶囊，停止与重启先确认；Node、终端、插件、更新/预发布更新收进默认折叠的「高级工具」；固定底部输入条支持键盘发送键直接运行，保留历史 ↑/↓。清屏只清显示缓冲，不删除日志文件。
- **插件与扩展**：返回+刷新页头、服务徽标；健康总览用「全部正常/待处理」+ 指标 + 主次按钮；内置/预设/在线扩展卡片用可读中文标题、状态徽标、技术 ID 与版本文本，未知扩展保留原包名；运行日志默认折叠、操作自动展开并支持复制；GitHub 在线安装为独立说明输入卡，仍走官方 dsh plugin add，未修改检测/修复/装配/卸载逻辑。
- **悬浮窗与桌宠**：拆为「外观与提醒」「语音播报」「服务与保活」三个纯视图页签，切换不写设置、不丢保存值；开关整行可点、说明提升到 12sp 次级对比度；引擎改为直接可见的选项芯片，Edge 音色/试听与失败回退保留。权限提示用可空视图引用，切换页签/后台返回安全刷新。
- **终端**：顶栏收为返回 + 标题/会话状态 + 粘贴 + 更多；字体、重启 shell、退出移入更多菜单，重启与退出前确认；底栏按键与提示字号增大，保留快捷键、Ctrl/音量键及原终端会话实现。

## v4.16 首装可选在线预装插件

- **选择时机与默认**：全新安装（尚无可用 dsh CLI）先打开「选择预装插件」，10 个候选默认全部未选；确认「跳过预装并安装」不改变原安装，四个平台内置组件仍随包离线装配。已安装设备的升级/快速启动不再弹该页。
- **候选来源**：清单取自已核查的正在运行的桌面 DSH **0.3.0-rc.4** desktop profile 实际启用插件（与 Android 核心同版本，Node 24.24 满足引擎要求），版本精确固定、不在运行时追最新。仅收纯 JS/Web、适合手机的 10 项：@liustack/modsearch 5.10.17、dsh-context 0.97.0、@weibaohui/dsh-continue 0.3.13、@michengai/dsh-archive-manager 1.10.3、@michengai/dsh-btw 1.4.10、@michengai/dsh-skills-manager 1.5.15、@goodandready/dsh-goal 0.2.52、@linxin666/dsh-client-ui-git-graph 0.4.14、dshmarket 1.88.5、dsh-compaction-weave 0.8.25。桌面浏览器/Windows/本地 link 开发包/带原生 .node 或高影响审批策略的插件不列入首装推荐；APK 不含这些包，只含固定目录与选择界面。
- **在线安装与隔离失败**：基础 dsh 安装、内置四插件装配成功后，才按用户确认的 pending 逐项调用内置 Node + 官方 `dsh plugin --profile web add 精确规格`，使用带 pnpm 的 Termux 环境；每项确认 CLI 成功且 web profile 依赖中实际出现该包才记为已安装。已存在同名依赖不覆盖；单项网络/超时/版本失败只报告该项，不使成功的基础安装回滚。Android stub 修复在在线安装之后执行。
- **结果与恢复**：结果 Toast + 返回启动器后的模态报告；成功项不再处理，失败项可「重试失败项」（重新走完整装配）或「稍后」。pending 原子持久化，首次安装中途被杀后可恢复并跳过已存在项。完整 CLI 输出在流程/命令控制台日志。清单与首装状态逻辑为纯 Kotlin，单测覆盖目录校验、编解码去重与保留失败项。

## v4.15 UI/UX 重构

- **状态优先的主界面**：紧凑品牌页头（右侧在线/启动中/离线徽标）+ 统一状态卡；五态文案和主动作收敛到纯 Kotlin LauncherUiModel，新增 6 项 JVM 单测锁住语义。主 CTA 52dp 高、带线性图标；实时日志仅在启动/安装或错误时作为内嵌面板出现，就绪后隐藏。
- **统一设计系统**：Ui.kt 新增 brandMark、actionTile、statusChip；res/drawable/ic_ux_* 提供单色矢量图标。六个等权蓝按钮和独立 DSH 更新大卡合并成 2×3 工具磁贴（控制台/终端/插件/悬浮窗/指南/更新），次要说明与边框对比度提升。DSH 核心磁贴复用原检查更新逻辑，发现新版本后点击即更新。
- **破坏性动作与授权降噪**：停止服务改为条件显示的低强调红色描边按钮并需应用内确认；取消首次启动时自动连锁打开悬浮窗/电池优化系统页，只在主界面以可读的 48dp 状态胶囊提示并按需点击。电池状态由 PowerManager.isIgnoringBatteryOptimizations 实时读取。
- **WebView**：新增品牌化加载遮罩与顶部细进度条；离线错误卡改为统一图标、说明与「重新连接 / 返回启动器」双动作；主框架 HTTP ≥500 也进入错误卡，401 认证挑战不误判。系统返回键通过 EXTRA_RETURN_FROM_WEB 显式回启动器只刷新状态，不会又自动弹回 WebView。

## v4.14 四插件精简

- **默认内置从 6 个减为 4 个**：只保留 `dsh-mobile-nav`、`dsh-net-proxy`、`dsh-status-bridge`、`dsh-android-links`；移除 `dsh-vision`、`dsh-super-injector`。`prebuilt.tgz` 只含 mobile-nav、net-proxy 与 router-preset 运行期文件（约 0.6 MB）。
- **安全原位退役**：两项加入 `RETIRED_BUILTINS`，先由官方 `dsh plugin remove` 注销本应用自有 `link:` 依赖，成功后删除目录；失败则保留供重试。不再无条件预删退役目录，用户自装同名插件和历史 profile patch 不受影响。
- **移除失效通道**：`routing-suite.mjs`、插件管理页的特殊适配入口及升级设备上旧版本复制的脚本副本会被清理；`router-preset` 预设安装继续保留，不删除用户扩展包或路由数据目录。

## v4.13 插件精简

- **默认内置从 8 个减为 6 个**：保留 `dsh-mobile-nav`、`dsh-super-injector`、`dsh-net-proxy`、`dsh-vision`、`dsh-status-bridge`、`dsh-android-links`；移除 CodeBuddy 与 Provider Headers。`dsh-super-injector` 仍作为 routing-suite 特殊通道的预构建依赖保留。
- **升级迁移**：安装器先以官方 `dsh plugin remove` 注销旧的自有 `link:` 依赖，确认 profile 不再引用后才删除目录；取消失败时保留目录供重试，不破坏现有运行。只清理在役/退役内置 id 的历史 insert，不碰用户插件。
- **兼容层减负**：移除只为 Provider Headers 服务的 `llm-pi-ai sendAttribution` 改写；新装环境不再改这段上游代码。归档只保留 4 个 prebuilt 插件运行时与路由预设。

## v4.12 体验与启动优化

- **插件包瘦身**：`prebuilt.tgz` 由 29 MB 的整棵源码树清理为不足 1 MB，只保留随包第三方插件的运行期 JS、清单、必要资源及路由预设；覆盖升级会先清掉 `files/plugins/<内置插件>` 的旧源码、测试和 sourcemap，不影响用户自装插件与 `node_modules` 桥接。
- **启动**：端口探测改用 TCP connect，不再把已退出进程的 `TIME_WAIT` 当作占用（原逻辑每次白白等待 5 秒再清理并重启）。覆盖 APK 后冷启动由 `runtime-bundle-applied`（APK 版本 + DSH 版本 + 适配层 revision）判定，自动完整重装配一次；成功启动才落 marker，用户回滚后不会被反复强升。
- **界面**：移除过时的手动重装配横幅与重复资产复制；标题更简洁、保留更多首屏空间；启动/安装期间显示「已用时 Ns」计时，日志窗限制为 5 行并过滤每 5 秒重复的等待行（完整日志仍在 `files/logs/`）；状态芯片可横向滑动；次级入口改为更易懂的「悬浮窗与桌宠」「插件与扩展」。
- **资源**：进入 WebUI/后台后停止主界面状态轮询，Activity 可见时才恢复，减少与 WebView 争抢主线程。

## 已知限制

- 系统 WebView 版本较旧（本机 Chromium 94）：上游若引入更新的 Web API，可能需要补充 polyfill（`stub-dsh.mjs` index shim 段）。
- `sharp` 为 stub：依赖图片处理的能力不可用，不影响核心会话功能。
- 本机 `release.keystore` 属于敏感路径，本次真机验收使用 debug 签名构建覆盖安装；用正式发布密钥签名及从正式旧版 APK 原位升级需由 CI 或持有密钥者复核。
- 设备内存有限：**不要在设备上执行 `pnpm build` / 类型检查**（会 OOM）；内置插件以预构建运行时 bundle 打包进 APK，装配用官方 `dsh plugin`，不在设备端编译。
- 重新安装 APK 会终止旧 web 进程；下次打开自动走一次完整装配（幂等，复用 pnpm/npm 缓存），启动成功后恢复快速路径。
- `dsh web` 只监听 loopback（本机 + adb forward 可访问）；`dsh-status-bridge` `/status` 同绑 loopback。
- 状态桥接普通通道无开机自启：重启后由无障碍通道自动恢复，或打开一次 app 拉起；部分 ROM 对无障碍冷启懒绑定（关一次再开即可）。
- 悬浮窗 watchdog 为 30s 自续式精确闹钟；Doze 深度休眠下可能被合并到 ≥9 分钟一次。
- **PowerGovernor** 自适应后台：按「屏幕 × 任务态 × 后台时长」分档轮询（亮屏 1s / 灭屏任务 3s+唤醒锁 / 灭屏空闲 10~30s），看门狗仅在任务运行或刚灭屏 5 分钟内允许唤醒。

## 文档索引

| 文档 | 内容 |
|---|---|
| [`docs/plugin-conversion-audit.md`](docs/plugin-conversion-audit.md) | 脚本式 dsh 修改审计：12 处补丁逐项判定 + 升级守护清单 |
| [`docs/architecture-optimization-plan.md`](docs/architecture-optimization-plan.md) | 架构优化路线图（P0/P1/P2 + 执行状态） |
| [`docs/review-findings-scripts.md`](docs/review-findings-scripts.md) | 脚本层全量 review 记录 |
| [`docs/review-findings-r1.md`](docs/review-findings-r1.md) | overlay/service/ui 横切 review 记录 |
| [`docs/plugin-conversion-recon.md`](docs/plugin-conversion-recon.md) | directory-picker 插件化侦察（ctx.directoryPicker 服务缝） |

## 发布

预编译签名 APK 发布在 [Releases](https://github.com/qawse110/dsh-launcher-android/releases) 页。
发布流程：推 `v*` tag → GitHub Actions 构建签名 APK 并创建 Release（`release.yml`）。
