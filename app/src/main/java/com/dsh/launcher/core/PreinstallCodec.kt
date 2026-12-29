package com.dsh.launcher.core

enum class PreinstallStatus(val wire: String) {
    INSTALLED("installed"),
    ALREADY_PRESENT("already"),
    FAILED("failed"),
}

data class PreinstallResult(val packageName: String, val status: PreinstallStatus)

/**
 * SharedPreferences 中使用的小型稳定编码；不依赖 Android/JSON，可直接 JVM 单测。
 * id 仅包含 [A-Za-z0-9@/._-]，不包含分隔符逗号、等号、分号。
 */
object PreinstallCodec {
    private const val RESULT_SEP = ";"

    /** 首装可选内容仅为固定 DSH 插件目录；Magpie 已移至启动器设置按需安装，旧 pending 中的环境工具 id 一律丢弃。 */
    internal fun normalizeIds(ids: Iterable<String>): List<String> =
        PreinstallCatalog.normalize(ids)

    fun encodeIds(ids: Iterable<String>): String =
        normalizeIds(ids).joinToString(",")

    fun decodeIds(raw: String?): List<String> =
        normalizeIds((raw ?: "").split(',').filter { it.isNotBlank() })

    fun encodeResults(results: Iterable<PreinstallResult>): String {
        val allowed = PreinstallStatus.entries.associateBy { it.wire }
        val seen = HashSet<String>()
        val parts = ArrayList<String>()
        for (r in results) {
            val status = allowed[r.status.wire] ?: continue
            if (PreinstallCatalog.find(r.packageName) == null || !seen.add(r.packageName)) continue
            parts.add(r.packageName + "=" + status.wire)
        }
        return parts.joinToString(RESULT_SEP)
    }

    /** 一轮结束只保留失败项为 pending，成功/已存在的项不得再自动重试。 */
    fun failedIds(results: Iterable<PreinstallResult>): List<String> =
        normalizeIds(results.filter { it.status == PreinstallStatus.FAILED }.map { it.packageName })

    /** 后续在插件页手动安装成功时，把最近报告对账为 INSTALLED；未知目录项不变，输出仍按目录顺序。 */
    fun withInstalled(results: Iterable<PreinstallResult>, packageName: String): List<PreinstallResult> {
        if (PreinstallCatalog.find(packageName) == null) return decodeResults(encodeResults(results))
        val byName = LinkedHashMap<String, PreinstallResult>()
        for (r in results) if (PreinstallCatalog.find(r.packageName) != null) byName[r.packageName] = r
        byName[packageName] = PreinstallResult(packageName, PreinstallStatus.INSTALLED)
        return normalizeIds(byName.keys).mapNotNull { byName[it] }
    }

    fun decodeResults(raw: String?): List<PreinstallResult> {
        if (raw.isNullOrBlank()) return emptyList()
        val statuses = PreinstallStatus.entries.associateBy { it.wire }
        val byName = LinkedHashMap<String, PreinstallResult>()
        for (part in raw.split(RESULT_SEP)) {
            val eq = part.lastIndexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq)
            val status = statuses[part.substring(eq + 1)] ?: continue
            if (PreinstallCatalog.find(name) == null || byName.containsKey(name)) continue
            byName[name] = PreinstallResult(name, status)
        }
        // 报告按目录顺序展示，避免持久化顺序影响界面。
        return normalizeIds(byName.keys).mapNotNull { byName[it] }
    }
}
