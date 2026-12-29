package com.dsh.launcher.core

import android.content.Context

/**
 * 首装可选 DSH 插件的待处理项与结果。独立 prefs，避免与安装通道/控制台开关混在一起；Magpie 不再经过首装流程。
 * 所有写入用 commit()，确保进程在下一步安装前被杀也不会丢确认状态。
 */
object PreinstallStore {
    private const val PREFS = "preinstall_plugins_v1"
    private const val KEY_PENDING = "pending_ids"
    private const val KEY_RESULTS = "last_results"
    private const val KEY_NOTICE = "notice_pending"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pending(ctx: Context): List<String> =
        PreinstallCodec.decodeIds(prefs(ctx).getString(KEY_PENDING, null))

    /** 用户确认/进程恢复用：只接受固定目录内 id；空列表表示明确跳过。 */
    fun setPending(ctx: Context, ids: Iterable<String>) {
        prefs(ctx).edit().putString(KEY_PENDING, PreinstallCodec.encodeIds(ids)).commit()
    }

    /** 失败重试：把上次失败项放回待处理，复用完整装配入口。 */
    fun retryFailed(ctx: Context, failed: Iterable<String>) {
        setPending(ctx, failed)
    }

    /** 插件页后续手动安装成功：移出待重试项并更新最近报告为已安装；不改 notice_pending，不触发下次自动安装。 */
    fun markInstalled(ctx: Context, packageName: String) {
        if (PreinstallCatalog.find(packageName) == null) return
        val p = prefs(ctx)
        val pending = pending(ctx).filterNot { it == packageName }
        val results = PreinstallCodec.withInstalled(peekReport(ctx), packageName)
        p.edit().putString(KEY_PENDING, PreinstallCodec.encodeIds(pending))
            .putString(KEY_RESULTS, PreinstallCodec.encodeResults(results)).commit()
    }

    /** 「稍后」= 明确放弃本轮失败项，不再在后续更新中意外自动重试。 */
    fun dismissFailed(ctx: Context) {
        prefs(ctx).edit().putString(KEY_PENDING, "").commit()
    }

    /**
     * 一轮处理结束：成功项移出 pending，失败项保留供显式重试；保留完整本轮结果并标报告待看。
     * 即使全部成功也写报告，MainActivity 用来给出已预装 N 项的即时反馈。
     */
    fun recordRun(ctx: Context, results: List<PreinstallResult>) {
        val failed = PreinstallCodec.failedIds(results)
        prefs(ctx).edit()
            .putString(KEY_PENDING, PreinstallCodec.encodeIds(failed))
            .putString(KEY_RESULTS, PreinstallCodec.encodeResults(results))
            .putBoolean(KEY_NOTICE, results.isNotEmpty())
            .commit()
    }

    /** 只读最近报告，用于 onDone 即时 Toast；不消费报告。 */
    fun peekReport(ctx: Context): List<PreinstallResult> =
        PreinstallCodec.decodeResults(prefs(ctx).getString(KEY_RESULTS, null))

    /** 原子消费待展示报告：只有确实存在 notice 时返回，避免每次 onResume 重复弹窗。 */
    fun consumeNotice(ctx: Context): List<PreinstallResult>? {
        val p = prefs(ctx)
        if (!p.getBoolean(KEY_NOTICE, false)) return null
        val report = PreinstallCodec.decodeResults(p.getString(KEY_RESULTS, null))
        p.edit().putBoolean(KEY_NOTICE, false).commit()
        return report.takeIf { it.isNotEmpty() }
    }

    fun hasNotice(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_NOTICE, false)
}
