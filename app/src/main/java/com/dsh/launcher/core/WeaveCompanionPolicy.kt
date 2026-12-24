package com.dsh.launcher.core

/**
 * Weave 配套保护插件的纯策略：不触碰文件系统，便于 JVM 单测。
 *
 * 配对规则：
 * - dsh-compaction-weave 在 profile 的 bundles 中 → 必须装配保护插件，且它必须位于 bundles 最后
 *   （DSH 按 bundles 顺序叠加 patch，只有最后的 patch 层才能覆盖 flash-presets 稍后插入的预设行）；
 * - Weave 不在 bundles → 若保护插件残留则移除，避免缺失 compactionWeaveGate 时 flash 预设行悬空。
 */
object WeaveCompanionPolicy {
    const val WEAVE_PACKAGE = "dsh-compaction-weave"
    const val FLASH_PACKAGE = "dsh-flash-presets"
    const val COMPANION_PACKAGE = "@dsh-external/dsh-weave-compaction-guard"
    const val COMPANION_DIR = "dsh-weave-compaction-guard"
    const val COMPANION_ASSET_PATH = "extra-plugins/dsh-weave-compaction-guard"

    data class Snapshot(val dependencies: List<String>, val bundles: List<String>)

    data class Decision(
        val weavePresent: Boolean,
        val flashPresent: Boolean,
        val companionInDependencies: Boolean,
        val companionInBundles: Boolean,
        val installCompanion: Boolean,
        val removeCompanion: Boolean,
        val reorderCompanion: Boolean,
    ) {
        val healthy: Boolean get() = when {
            weavePresent -> companionInDependencies && companionInBundles && !reorderCompanion
            else -> !companionInDependencies && !companionInBundles
        }
    }

    fun decide(snapshot: Snapshot): Decision {
        val weave = snapshot.bundles.contains(WEAVE_PACKAGE)
        val flash = snapshot.bundles.contains(FLASH_PACKAGE)
        val dep = snapshot.dependencies.contains(COMPANION_PACKAGE)
        val bundled = snapshot.bundles.contains(COMPANION_PACKAGE)
        val alreadyLast = snapshot.bundles.lastOrNull() == COMPANION_PACKAGE &&
            snapshot.bundles.count { it == COMPANION_PACKAGE } == 1
        val install = weave && (!dep || !bundled)
        val remove = !weave && (dep || bundled)
        val reorder = weave && bundled && !alreadyLast
        return Decision(
            weavePresent = weave,
            flashPresent = flash,
            companionInDependencies = dep,
            companionInBundles = bundled,
            installCompanion = install,
            removeCompanion = remove,
            reorderCompanion = reorder,
        )
    }

    /** 去掉所有旧位置后把 companion 放到最后；仅在已确认它存在于 bundles 时调用。 */
    fun canonicalBundles(bundles: List<String>): List<String> =
        bundles.filterNot { it == COMPANION_PACKAGE } + COMPANION_PACKAGE

    /** 强制摘除 companion（Weave 已移除时用于异常回退）。 */
    fun bundlesWithoutCompanion(bundles: List<String>): List<String> =
        bundles.filterNot { it == COMPANION_PACKAGE }
}
