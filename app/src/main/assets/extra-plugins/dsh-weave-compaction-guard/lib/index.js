// 此插件没有服务端运行逻辑：压缩偏好隔离由 cordis.patch.yml 在加载期完成。
// 入口仅用于让 Weave 的配套保护以独立 dsh 插件的一行被装配和展示。
export const name = 'dsh-weave-compaction-guard'
export const inject = []
export function apply() {}
