# @dsh-external/dsh-android-control

实验性、默认关闭的手机操控插件，随启动器内置（不访问 npm）。由原生 Android 控制桥与 DSH Worker 组成；AI 只拿到专用 `phone_run_code` 工具，不接触桥端口/token 或原生服务对象。

## 启用

1. 启动器主界面进入「手机操控」，先阅读风险提示。
2. 打开总开关，启动前台服务；「无障碍」按钮进入系统设置手动开启本启动器的独立控制无障碍服务（与保活服务分离）。
3. 可选启用 Root：点「检测 Root」后，每条特权命令仍在执行时弹原生确认。Shizuku/SUI 需安装并授权对应客户端，未安装时保持不可用。
4. DSH 重启/重新装配内置插件后，模型工具表出现 `phone_run_code`。关闭开关会停止桥并释放原生引用。

## 工具接口

`phone_run_code({code})` 在隔离子 Worker 中运行 JavaScript，`phone` 为跨调用对象，`inspect` 输出结果。每轮代码结束持久变量保留（如 `n += 1`），`process`、`require` 不暴露。

| 方法 | 说明 | 所需后端 |
|---|---|---|
| `phone.getCapabilities()` | 后端、屏幕、当前授权列表 | 任一已就绪后端 |
| `phone.getState({maxElements,maxDepth})` | 当前活动应用的无障碍树（密码字段脱敏、禁止本启动器/系统权限页） | 无障碍；Root/Shizuku 仅前台应用信息，`tree:null` |
| `phone.getScreenshot()` | 截屏写到启动器私有 `files/control-shots/<hash>/shot-*.png`，只保留每会话最近 3 张；返回路径/元数据，需另调 `read_image` | 无障碍截图；Root/Shizuku 必要时补充 |
| `phone.listApps({includeSystem})` / `phone.getApp(package)` | 已安装应用；请求打开时创建本次应用会话授权（原生确认） | Root/Shizuku；ADB 预留 |
| `phone.paste(text)` / `phone.clipboard()` | 向活动应用粘贴（不经过原生剪贴板）/读取剪贴板摘要 | 无障碍 |
| `phone.click({ref})` / `phone.click({x,y})` / `phone.longPress` / `phone.drag` / `phone.scroll` / `phone.pressKey(key)` | 手势、全局按键；坐标基于最近截图/界面尺寸 | 无障碍；特权点击/按键需已授权应用 |
| `phone.typeText(text)` / `phone.fill(ref,text)` / `phone.clear(ref)` / `phone.setValue(ref,text)` | 输入/替换文本；密码字段拒绝读取/设置 | 无障碍 |
| `phone.shell(command)` | 任意 Root 或 Shizuku 特权 shell；**每次调用**原生弹窗逐条确认，不可缓存；拒绝/超时返回拒绝，不执行 | Root 或 Shizuku |

`phone.listApps/getApp` 首次涉及目标应用时须手机端原生确认，可按应用撤销；代理窗口（输入法等）不要求单独授权。无障碍普通 UI 操作首次需逐应用会话允许。ADB 后端仅保留接口，首版未实现。

## 安全边界

- Root 仅由原生以 `/system/bin/su` 执行；Shizuku/SUI 由原生 binder 调用，凭据不进入 JS/模型。桥只监听 `127.0.0.1` 随机端口，插件与原生用私有文件中的短期 token 认证；Worker 没有原生 token/对象。
- 禁止操控本启动器包自身、无障碍/权限/确认页面；不自动解锁、不绕过密码或锁屏。特权全局 UI 动作可能无法程序化识别所有系统敏感页，仍受用户授权与系统限制。
- 不向模型/日志返回 token、键入内容、密码字段值或原始屏幕文本；日志仅保留方法/错误摘要。
- 无障碍/Shizuku/SUI/Root 均属高权限能力。仅在你信任所运行模型与工作区时启用；不用时关闭总开关并撤销无障碍/root 授权。

## 限制（v4.31.0 当前源码，未发布）

- 已通过 JVM 测试（命令参数化/转义、插件清单、JS Worker 约束与持久 REPL）以及宿主 Node 模拟桥端到端（注册 `phone_run_code`、RPC、截图落盘、错误恢复）。全量门禁 51 类/316 tests 全绿。
- 隔离测试包仅完成独立安装、启动与共存确认；**未在真机上完成实际无障碍点击/截图/输入、Root 授权执行、Shizuku/SUI 或原生审批交互的手测**。测试机有 APatch root，但 Shizuku 未安装；正式签名 v4.30 非 debuggable，未覆盖安装以保护用户数据。当前可读接口/错误路径可能需真机修正，不应视为完成真机验证的生产功能。
- 官方电脑操控可返回内嵌 ImageBlock；此插件截图返回私有路径，需模型另调 `read_image`。不会将官方 `cua`/`cua_run_code` 提供方协议强行复用。
