# dsh-weave-compaction-guard

随 APK 分发的本地 DSH 插件，由启动器在安装 `dsh-compaction-weave` 时自动配对。

## 作用

当 `dsh-compaction-weave`（0.8.25）与 `dsh-flash-presets`（0.4.3）同时启用时：

- `dsh-flash-presets` 两个预设行内的 `thresholdRatio`、`retainTokens`、`compactionRetries`、`auto` 不再生效；
- 四项由 Weave 的默认值控制：`thresholdRatio=0.8`、`retainTokens=null`、`compactionRetries=1`、`auto=true`；
- Weave 自身保存的设置仍优先于上述默认值；
- 给两个 flash 预设行补充等待 `compactionWeaveGate` 的注入，避免 flash 行先解析而绕过 Weave 接管。

## 机制与兼容性

只看 `cordis.patch.yml`：覆盖 `compaction-weave-gate` 的 `config.engine` 四项默认值，并给
`preset-flash-lean-ptc-v3-5` / `preset-flash-lean-ptc-v3-5-balance` 两个顶层行添加
`inject: [compactionWeaveGate]`。运行入口为空。

绑定上游固定版本；上游升级时须重新核对 Weave gate 行 id、`engine` 合并语义、默认值，
以及 flash 预设行 id 和注入字段。只覆盖四项压缩引擎偏好；flash 预设的其它配置
（例如 `tool-result-pruner`、提示词、工具集合）不受影响。flash 自己面板中关于压缩参数的展示
可能仍是其表达式计算出的数字，但实际 Weave 引擎按受保护的值运行。

## 生命周期

由启动器维护，不提供单独安装/卸载入口：Weave 在则自动装配，并保持在 `dsh.profile.bundles` 最后；
Weave 被移除则自动清理。不要只手工删掉本包而保留正在运行的 DSH profile 依赖。
