# 顾问移动端界面补丁（`@dsh-external/dsh-advisor-mobile-patch`）

DSH 顾问插件 `@yjh051108/dsh-advisor@1.2.0` 在手机竖屏下的设置页布局补丁。
本包是本仓库的独立内置插件，不修改或捆绑上游源码；只通过页面样式修复布局，
不接触模型、会话、工作区、凭据、网络或上游 JavaScript 逻辑。

- 目标上游：`1.2.0`，提交 `b517dda3c393bbec93aef8780c53d8298124f0d4`（2026-12-16）。
- 生效条件：上游顾问设置 DOM 已渲染，且 CSS 视口宽度 `<= 620px`；桌面上样式规则不匹配。
- 样式 ID：`dsh-advisor-mobile-patch`。启用插件时由 `ctx.effect` 挂载，卸载/禁用它后移除。
- 上游未安装或已移除时，本插件只挂载一个小型 `<style>`，不会创建顾问界面或发出请求。

## 修复内容

真机 360×686、上游 1.2.0 开启后的基线：

- 上游只有 `.dsh-ma-setting-mode`（介入方式）允许换行，却把其它行的 `.dsh-ma-mode-control` 也设为 `width:100%`。
  默认顾问模型、默认思考强度、默认提示词预设三行把左侧说明列压成 **0px**，文字只剩单字竖排，行高膨胀至 840/1078/690px。
- 三个控制组右缘 345px 超出顾问根容器 339px，根 `scrollWidth` 329 大于 `clientWidth` 323。
- 默认模型 select 内联 268px、默认提示词 select 内联 230px，上游移动规则无 `!important`，覆盖不到内联宽度。
- 提示词名称输入固定 240px；手机上的 select/input 高 32px、操作按钮高 30px，触控偏小。

补丁规则（全部以 `.dsh-ma-root` 为前缀，全部位于唯一的 `@media (max-width: 620px)` 中）：

1. 所有顾问设置行可换行且顶部对齐，文案列 `flex:1 1 200px; min-width:0`。开关行仍与文案同行。
2. 模式控制组独占下一行，宽度自适应且不越过行内边距；`select` 及其包装器占满可用宽度并取消固定最小宽度。
3. 行内 select 与提示词工具栏 select 的固定/内联宽度改为 100%，提示词名称输入整行显示。
4. `.dsh-ma-btn` 最小高度 44px，select/input 高 44px；开关在窄屏实际放大为 52×32px、滑块 24px（上游 36×20px），不是仅靠透明伪元素扩大命中区。

提示词编辑区在基线的纵向排布、折叠分组和底部保存/新建按钮本身可达；补丁只做上述窄屏整行化与触控尺寸增强。已在真机用实际 `adb shell input tap` 触摸「新建预设…」，由只读内置默认进入新草稿，并恢复内置默认、未保存预设。
顾问模型菜单 pane、工具调用行、对话状态胶囊需要真实模型或会话才会出现，本次未进行真实模型回归，不声称已修复这些界面。

## 装配与停用

启动器的 `install-dsh.mjs` 将本目录列入 `BUILTIN_PLUGINS`，首次装配/重新装配时同步到应用私有 `files/plugins/` 并以 `link:` 加入 web profile。
内置插件面板标题为「顾问移动端补丁」。补丁不写入顾问配置；启用后自动影响已安装的顾问界面。

手动开发链接（需正在运行的 DSH CLI）：`dsh plugin --profile web add link:<该目录绝对路径>`。
在插件面板禁用/移除本补丁并重启/刷新后，样式节点消失，顾问页面回到上游 1.2.0 原貌；上游插件和设置不受影响。

## 已验证范围

- 隔离主机 DSH `0.3.0-rc.4` + 上游顾问 `1.2.0` 固定提交，经官方 `dsh plugin --profile web add link:` 装入本包，Headless Edge 360×686 CSS px、DPR 3。
- 补丁后：六个设置行文案宽 247/311/311/311/311/311px（均≥180），根宽323px、`scrollWidth=clientWidth=323`，右缘均≤根右缘339px；根高4032.5→1848.5px。
- SELECT/INPUT 高44px；提示词操作按钮高44px；开关52×32px。CDP `Input.dispatchTouchEvent` 实际触摸「新建预设…」从内置默认只读态进入新草稿（名称“新提示词预设”），随后恢复内置默认且未保存新预设。
- 官方 `dsh plugin remove` 重启并换新浏览器配置后，样式节点不存在，三行文案宽恢复0px、根高4032.5px、控件恢复30–32px；上游顾问本身保留。
- **Android 真机 SHARP 803SH／Android 11／arm64，实际 WebView 360×686、DPR 3，最终 debug v4.23.0/318：** 安装器完整重装配日志 `builtin plugins assembled: 5 ok, 0 failed / 5 total`，真实 WebView 挂载 `style#dsh-advisor-mobile-patch`（plugin version 0.1.0，样式文本 2959 字符）。补丁后实测根 x=16、宽323px、右缘339px，`scrollWidth=clientWidth=323`，根高 **1829.88px**（手机未打补丁基线4013.88px）；六行文案宽 **247/311/311/311/311/311px**、行高 **111/112/129/120/111/129px**，三个问题控制组 x=22–333px、`flex-wrap:wrap`；两处行内SELECT与提示词工具栏SELECT/INPUT均高 **44px**，提示词操作按钮高 **44px**，开关 **52×32px**。实际 ADB 触摸「新建预设…」进入草稿态（`__new__`、名称“新提示词预设”、显示保存按钮），随后程序化恢复内置默认且未保存。
- **真机补丁禁用/重启用对照：** 通过手机插件管理 UI 实际触摸关闭本补丁后，样式节点立即移除；干净重启 WebView 仍无样式节点，实测根高4013.88px、`scrollWidth=329 > clientWidth=323`、文案宽263/311/0/0/311/0px、控件32/32/30px、开关36×20px，完全恢复上游基线。再次实际触摸启用后加载器自动挂载样式，回到根高1829.88px、文案宽247/311×5、控件44px及开关52×32px，上游顾问插件保持启用。测试用顾问配置开关已实际触摸关闭。
- 模型菜单/工具行/状态胶囊及真实模型调用未验证；上述真机结果为配置页/提示词编辑区布局与触摸可达性，不夸大为所有顾问界面。

## 兼容性

规则依赖上游 1.2.0 的 `.dsh-ma-*` 公共样式类名和 DOM 层级。升级顾问后若上游自行修复了这些问题，可停用本补丁；若界面结构变化，应先重新采集真机基线再调整补丁。
无需构建步骤：`lib/client.js` 是原生浏览器模块加载器格式，`lib/index.js` 是空操作服务端入口。

## 自测

```bash
node --check app/src/main/assets/extra-plugins/dsh-advisor-mobile-patch/lib/client.js
node --check app/src/main/assets/extra-plugins/dsh-advisor-mobile-patch/lib/index.js
node --test app/src/main/assets/extra-plugins/dsh-advisor-mobile-patch/test/patch.test.mjs
```
